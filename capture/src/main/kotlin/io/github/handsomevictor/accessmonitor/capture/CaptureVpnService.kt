package io.github.handsomevictor.accessmonitor.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.format.DateFormat
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Socket
import java.util.Date
import java.util.concurrent.atomic.AtomicReference

/**
 * 抓包的 VPN 服务: App 里唯一的前台服务，只在一次抓包进行期间存在。
 *
 * **只由用户手动开始。** 入口是 [CaptureController.start]（界面上的按钮）。服务不导出；
 * 被系统结束以后不会重新拉起来（`START_NOT_STICKY`）；也不能被设成"始终开启的 VPN"（清单里关掉了）。
 *
 * **开始。** [onStartCommand] 里再做一遍 [StartGate] 的判断（服务也可能不经过 [CaptureController] 被启动），
 * 过了马上进前台、挂上通知，然后在后台线程上: 在库里开一次会话 → 建 VPN → 起转发（[CaptureEngine]）。
 *
 * **VPN 怎么配。**
 * - 默认路由全部进 VPN。本应用自己留在 VPN 里: 只抓选中的应用时也把自己的包名加进允许名单，
 *   "全部应用、除了指定的"时不把自己放进排除名单。
 *   通往 VPN 网卡的路由是按 UID 范围写的，代理的套接字属于本应用；本应用不在范围里的话，
 *   代理回给应用的包回不到 VPN 网卡。代价是本应用自己往外的每个套接字都要先 `protect()`。
 * - 抓哪些应用由 [TunnelApps] 写进配置。被排除的应用不在 VPN 里: 它们的流量照原样走底下那张网，
 *   不进 VPN 网卡，转发和记录都碰不到。
 * - DNS 服务器配的是一个虚拟的地址（VPN 网卡自己的网段里的另一个地址），不是底下那张网自己的服务器。
 *   VPN 的 DNS 服务器建好以后改不了，配真实的地址的话，底下的网一换（Wi-Fi 换成移动网络），查询还是发往原来那个
 *   服务器，从新的网到不了。发给虚拟地址的查询由转发在往外接的那一刻换成现在底下那张网的服务器（[VirtualDns]、
 *   [UnderlyingDns]），用的还是用户原来的服务器。不配 DNS 服务器的话域名查询不进 VPN，看不到。
 * - IPv6: 只有底下那张网有 IPv6 的默认路由时才把 IPv6 也接进来。接进来而底下没有的话，
 *   应用连 IPv6 地址会"先连上"（连的是本机代理）再被复位，比一开始就连不上更糟。没接进来时系统直接不让 VPN 里的应用走 IPv6。
 * - 不把这张网标成按流量计费的（跟着底下那张网走），应用的行为不因为抓包而变。
 *
 * **结束。** 四种: 用户点通知上的"停止"或者界面上的停止；到时间（[TunLoop] 发现）；系统收回 VPN（[onRevoke]）；出错。
 * 收尾在后台线程上按这个顺序做: 停下读网卡的线程 → 关网卡（VPN 断开，手机的网络马上恢复原样）→ 关代理和 UDP 转发
 * → 把最后一批记录写进库 → 给会话写上结束时间 → 退出前台、结束服务。
 *
 * **到时间自动停止** 不用闹钟也不用 wakelock，做法见 [TunLoop]。这里负责其中一件: 屏幕亮的时候叫它看一眼时间。
 * 那个广播只在有时限的抓包进行期间登记。
 */
class CaptureVpnService : VpnService() {

    private enum class Phase { IDLE, STARTING, RUNNING, STOPPING }

    /** 一次抓包要怎么做。[durationMs] 不限时是 null。 */
    internal class Plan(val scope: CaptureScope, val durationMs: Long?)

    /** 正在跑的一次抓包。 */
    private class Active(
        val sessionId: Long,
        val tunnel: ParcelFileDescriptor,
        val engine: CaptureEngine,
        val writer: FlowWriter,
        val sessions: CaptureSessions,
        val underlying: UnderlyingDns,
    )

    private val controller: CaptureController get() = CaptureController.instance

    // 收尾的协程要活过 onDestroy（服务被系统结束时也要把记录写完），所以这个范围不跟着服务取消。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // 开始和收尾一个一个来。
    private val lifecycle = Mutex()
    private val phase = AtomicReference(Phase.IDLE)

    @Volatile
    private var active: Active? = null

    // 第一个要求停止的原因。开始的那一步还没做完时来的停止要求先记在这里，开始做完以后照办。
    private val stopRequested = AtomicReference<StopReason?>(null)

    // 最近一次收到的启动指令的编号。结束服务时带上它: 这之后又来了新的指令的话，服务不会被这一次结束掉。
    @Volatile
    private var lastStartId = 0

    private val main = Handler(Looper.getMainLooper())
    private var screenReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        controller.attach(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> if (!requestStop(StopReason.USER)) stopSelf(startId)
            // 系统自己来启动（不带本应用的指令）: 没有在抓就马上结束，不留着。
            else -> if (phase.get() == Phase.IDLE) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        // 已经在开始、在抓或者在收尾: 这一次不理，原来的照旧。
        if (!phase.compareAndSet(Phase.IDLE, Phase.STARTING)) return
        stopRequested.set(null)
        val plan = planFrom(intent, debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val host = applicationContext as? CaptureHost
        if (plan == null || host == null) {
            refuse(CaptureState.Stopped(StopReason.START_FAILED, null))
            return
        }
        val decision = StartGate.check(
            busy = false,
            hasNetworkPermission = { CaptureController.hasNetworkPermission(this) },
            otherVpnActive = { CaptureController.otherVpnActive(this) },
            consentGiven = { prepare(this) == null },
        )
        when (decision) {
            is StartDecision.Refused -> return refuse(CaptureState.Refused(decision.reason))
            StartDecision.NeedsConsent -> return refuse(CaptureState.NeedsConsent)
            StartDecision.Go -> Unit
        }
        controller.update(CaptureState.Starting(plan.scope))
        val startedAt = System.currentTimeMillis()
        val endsAt = plan.durationMs?.let { startedAt + it }
        try {
            ensureChannel()
            startForeground(NOTIFICATION_ID, notification(host, endsAt), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } catch (_: IllegalStateException) {
            // 系统不让这时候进前台。
            return refuse(CaptureState.Stopped(StopReason.START_FAILED, null))
        } catch (_: SecurityException) {
            // 系统不认这种前台服务类型（用户的同意刚好被收回）。
            return refuse(CaptureState.Stopped(StopReason.START_FAILED, null))
        }
        scope.launch { begin(plan, host, startedAt, endsAt) }
    }

    /** 没开始成: 报告状态，结束服务。只在主线程上、还没进前台的时候用。 */
    private fun refuse(state: CaptureState) {
        phase.set(Phase.IDLE)
        controller.update(state)
        stopSelf(lastStartId)
    }

    private suspend fun begin(plan: Plan, host: CaptureHost, startedAt: Long, endsAt: Long?) {
        lifecycle.withLock {
            var sessionId: Long? = null
            var tunnel: ParcelFileDescriptor? = null
            // 没开始成时要报告的状态。中途抛出任何东西而没有改它，就是"没开始成"。
            var failure: CaptureState? = null
            var running = false
            try {
                val setup = tunnelSetup(plan)
                if (setup.refusal != null) {
                    failure = CaptureState.Refused(setup.refusal)
                } else {
                    val sessions = host.captureSessions
                    val id = sessions.begin(plan.scope)
                    sessionId = id
                    // 返回 null: 系统没有把 VPN 建起来（同意被收回了，或者这时候不允许）。
                    val established = setup.builder?.establish()
                    if (established != null) {
                        tunnel = established
                        run(plan, sessions, id, established, setup, startedAt, endsAt)
                        running = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 建 VPN、开代理的端口、写库里的任何一步出错: 下面按"没开始成"收拾。
            } finally {
                // 放在 finally 里: 不管是怎么出来的，没开始成就一定收拾干净、把状态放出去，
                // 不会留下一个挂着通知、永远停在"正在开始"的服务。
                if (!running) {
                    closeQuietly(tunnel)
                    // 没开始成的这一次什么都没记到: 从库里去掉，不留一条空的记录。
                    sessionId?.let { discardQuietly(host.captureSessions, it) }
                    finished(failure ?: CaptureState.Stopped(StopReason.START_FAILED, null))
                }
            }
            // 开始的这一步做完之前就有人要求停止了: 现在照办。
            if (stopRequested.get() != null) scope.launch { stopNow() }
        }
    }

    private fun run(
        plan: Plan,
        sessions: CaptureSessions,
        sessionId: Long,
        tunnel: ParcelFileDescriptor,
        setup: TunnelSetup,
        startedAt: Long,
        endsAt: Long?,
    ) {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        var writer: FlowWriter? = null
        val service: VpnService = this
        // 一开始用建 VPN 之前看到的那张网的服务器；下面登记以后跟着底下的网变。
        val underlying = UnderlyingDns(setup.dns)
        val engine = CaptureEngine(
            tun = tunnel.fileDescriptor,
            tunV4 = TUNNEL_V4.copyOf(),
            tunV6 = if (setup.ipv6) TUNNEL_V6.copyOf() else null,
            redirect = DnsRedirect(VirtualDns(VIRTUAL_DNS_V4, if (setup.ipv6) VIRTUAL_DNS_V6 else null), underlying),
            protector = object : SocketProtector {
                override fun protect(socket: Socket): Boolean = service.protect(socket)
                override fun protect(socket: DatagramSocket): Boolean = service.protect(socket)
            },
            ownerLookup = { protocol, local, remote -> connectivity?.getConnectionOwnerUid(protocol, local, remote) ?: FlowRecorder.UNKNOWN_UID },
            packagesOf = { uid -> packageManager.getPackagesForUid(uid)?.toList().orEmpty() },
            deadline = CaptureDeadline(SystemClock.elapsedRealtime(), plan.durationMs),
            wallClock = System::currentTimeMillis,
            clock = SystemClock::elapsedRealtime,
            events = object : CaptureEngine.Events {
                override fun onDeadline() {
                    requestStop(StopReason.TIME_UP)
                }

                override fun onFlushDue() {
                    writer?.request()
                }

                override fun onTunnelBroken() {
                    requestStop(StopReason.TUNNEL_ERROR)
                }
            },
        )
        val flowWriter = FlowWriter(
            recorder = engine.recorder,
            sessions = sessions,
            sessionId = sessionId,
            scope = scope,
            onWritten = { at -> controller.written(sessionId, at) },
        ) { reason -> requestStop(reason) }
        writer = flowWriter
        try {
            engine.start()
            // 登记不上也照常抓: 那样只是底下的网换了以后域名查询不跟着换。
            if (connectivity != null) underlying.watch(connectivity, main)
            if (plan.durationMs != null) watchScreen(engine)
        } catch (e: Exception) {
            // 起到一半没起来: 把已经起来的线程停掉再报错。
            unwatchScreen()
            underlying.unwatch()
            engine.stopReading()
            engine.stopForwarding()
            throw e
        }
        // 到这里才算在抓。转发的线程这之前要求的停止（比如一上来就到时间）等在锁外面，这之后才轮到。
        active = Active(sessionId, tunnel, engine, flowWriter, sessions, underlying)
        phase.set(Phase.RUNNING)
        controller.update(CaptureState.Running(sessionId, startedAt, endsAt, plan.scope))
    }

    /**
     * 让这次抓包收尾。任何线程都可以调，马上返回；收尾在后台做。
     * 没有在抓（也没有在开始）时返回 false。几处同时要求停止时，先到的那个原因算数。
     */
    internal fun requestStop(reason: StopReason): Boolean {
        if (phase.get() == Phase.IDLE) return false
        stopRequested.compareAndSet(null, reason)
        scope.launch { stopNow() }
        return true
    }

    /**
     * 把攒着的记录马上写进库，写完才返回。没有新东西可写时也正常返回。没有在抓时返回 false。
     *
     * 和平时的写库走同一条路（[FlowWriter]），只是不等那几秒。调用的线程只是等，不做写库的事。
     */
    internal suspend fun writeNow(): Boolean {
        val current = active ?: return false
        current.writer.writeNow()
        return true
    }

    private suspend fun stopNow() {
        lifecycle.withLock {
            // 拿到锁时: 要么有一次在跑；要么开始的那一步还没轮到（它做完以后会再来一次）；要么没开始成（那边已经收拾过了）。
            val current = active ?: return
            val reason = stopRequested.get() ?: return
            active = null
            phase.set(Phase.STOPPING)
            controller.update(CaptureState.Stopping(reason, current.sessionId))
            unwatchScreen()
            current.underlying.unwatch()
            current.engine.stopReading()
            // 关网卡，VPN 随之断开。先做这一步，手机的网络马上恢复原样，不用等后面的写库。
            closeQuietly(current.tunnel)
            current.engine.stopForwarding()
            try {
                current.writer.finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 最后一批写不进去: 会话照样要收尾。
            }
            endQuietly(current.sessions, current.sessionId)
            finished(CaptureState.Stopped(reason, current.sessionId))
        }
    }

    /**
     * 一次抓包完全结束了（或者没开始成）: 退出前台、结束服务，然后才把状态放出去。
     *
     * 顺序有讲究: "退出前台"先排进主线程的队列，再让新的开始成为可能。这样紧跟着来的下一次开始
     * 在主线程上一定排在它后面，不会刚进前台就被这一次的"退出前台"撤掉。
     */
    private fun finished(state: CaptureState) {
        main.post {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastStartId)
        }
        stopRequested.set(null)
        phase.set(Phase.IDLE)
        controller.update(state)
    }

    private suspend fun discardQuietly(sessions: CaptureSessions, sessionId: Long) {
        try {
            val _ = sessions.discard(sessionId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 删不掉: 至少给它写上结束时间，不让它一直像是还在进行。
            endQuietly(sessions, sessionId)
        }
    }

    private suspend fun endQuietly(sessions: CaptureSessions, sessionId: Long) {
        try {
            sessions.end(sessionId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 写不上结束时间: 下次启动时会按最后一条记录的时间补上。
        }
    }

    /** 系统把 VPN 收回了（用户在系统设置里断开，或者另一个 VPN 连上了）。 */
    override fun onRevoke() {
        if (!requestStop(StopReason.REVOKED)) stopSelf(lastStartId)
    }

    override fun onDestroy() {
        // 正常结束时这里已经没有在抓的了。系统直接结束服务时，把收尾补上。
        requestStop(StopReason.SERVICE_DESTROYED)
        unwatchScreen()
        controller.detach(this)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- VPN 的配置

    /** [dns]: 建 VPN 之前看到的底下那张网的域名服务器。没开始成（[refusal] 不是 null）时是 null。 */
    private class TunnelSetup(val builder: Builder?, val ipv6: Boolean, val refusal: StartRefusal?, val dns: DnsUpstream? = null)

    private fun tunnelSetup(plan: Plan): TunnelSetup {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        // 这时 VPN 还没建，"现在默认用的那张网"就是底下那张网。
        val network = connectivity?.activeNetwork
        val link = if (connectivity == null || network == null) null else connectivity.getLinkProperties(network)
        if (network == null || link == null) return TunnelSetup(null, false, StartRefusal.NO_NETWORK)
        val ipv6 = link.routes.any { it.isDefaultRoute && it.destination.address is Inet6Address }
        // 现在这张网没有可以用的域名服务器时不开始: 抓了应用也解析不了域名。
        val dnsServers = link.dnsServers.filter { it is Inet4Address || ipv6 }
        if (dnsServers.isEmpty()) return TunnelSetup(null, ipv6, StartRefusal.NO_NETWORK)

        val builder = Builder()
            .setSession(applicationInfo.loadLabel(packageManager).toString())
            .setMtu(MTU)
            .setBlocking(true)
            .setMetered(false)
            .addAddress(InetAddress.getByAddress(TUNNEL_V4), TUNNEL_V4_PREFIX)
            .addRoute(InetAddress.getByAddress(ByteArray(TUNNEL_V4.size)), 0)
        if (ipv6) {
            builder.addAddress(InetAddress.getByAddress(TUNNEL_V6), TUNNEL_V6_PREFIX)
                .addRoute(InetAddress.getByAddress(ByteArray(TUNNEL_V6.size)), 0)
        }
        // 配给 VPN 的是虚拟的域名服务器地址（见类说明），不是上面那几个真实的。
        builder.addDnsServer(InetAddress.getByAddress(VIRTUAL_DNS_V4))
        if (ipv6) builder.addDnsServer(InetAddress.getByAddress(VIRTUAL_DNS_V6))

        // 哪些应用进 VPN、哪些不进（见 TunnelApps）。
        val refusal = TunnelApps.apply(
            plan.scope,
            packageName,
            object : TunnelApps.Sink {
                override fun allow(packageName: String) {
                    builder.addAllowedApplication(packageName)
                }

                override fun disallow(packageName: String) {
                    builder.addDisallowedApplication(packageName)
                }
            },
        )
        if (refusal != null) return TunnelSetup(null, ipv6, refusal)
        return TunnelSetup(builder, ipv6, null, UnderlyingDns.upstreamOf(network, link))
    }

    // ---------------------------------------------------------------- 屏幕亮的时候看一眼时间

    private fun watchScreen(engine: CaptureEngine) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                engine.nudge()
            }
        }
        synchronized(this) { screenReceiver = receiver }
        registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON), RECEIVER_NOT_EXPORTED)
    }

    private fun unwatchScreen() {
        val receiver = synchronized(this) {
            val current = screenReceiver
            screenReceiver = null
            current
        } ?: return
        try {
            unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // 已经注销过了。
        }
    }

    // ---------------------------------------------------------------- 通知

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        // 不出声、不弹出: 它只是告诉用户"抓包还开着"。
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.capture_channel_name), NotificationManager.IMPORTANCE_LOW)
        channel.description = getString(R.string.capture_channel_description)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    private fun notification(host: CaptureHost, endsAt: Long?): Notification {
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, CaptureVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(host.captureNotificationIcon)
            .setContentTitle(getString(R.string.capture_notification_title))
            .setContentText(notificationText(this, endsAt))
            .setContentIntent(host.captureContentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            // 内容里没有任何私人的东西，锁屏上照常显示。
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            // 马上显示，不让系统攒几秒: 用户一开始抓包就该看到它。
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null as Icon?, getString(R.string.capture_notification_stop), stop).build())
            .build()
    }

    private fun closeQuietly(tunnel: ParcelFileDescriptor?) {
        try {
            tunnel?.close()
        } catch (_: IOException) {
            // 关不掉也没有别的可做。
        }
    }

    companion object {
        internal const val ACTION_START = "io.github.handsomevictor.accessmonitor.capture.START"
        internal const val ACTION_STOP = "io.github.handsomevictor.accessmonitor.capture.STOP"
        internal const val EXTRA_SCOPE = "scope"
        internal const val EXTRA_DURATION_MINUTES = "minutes"
        internal const val EXTRA_TEST_DURATION_MS = "testDurationMs"

        /** 通知类别的编号。和"值得知道的变化"那个类别分开，用户可以分别关。 */
        const val CHANNEL_ID = "capture"

        /** 通知的编号。和别的通知不重。 */
        internal const val NOTIFICATION_ID = 2

        // VPN 网卡自己的地址: 10.215.173.1/30 和 fd00:215:173::1/126。随便挑的私有地址，不容易和家里、公司的网段撞上。
        // 写成字节，不写成文字: 用不着解析，也不会被当成域名去查。默认路由就是全 0 的地址、前缀长度 0。
        internal val TUNNEL_V4 = byteArrayOf(10, 215.toByte(), 173.toByte(), 1)
        internal const val TUNNEL_V4_PREFIX = 30
        internal val TUNNEL_V6 = byteArrayOf(0xfd.toByte(), 0, 0x02, 0x15, 0x01, 0x73, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        internal const val TUNNEL_V6_PREFIX = 126
        private const val MTU = 1500

        // 配给 VPN 的虚拟域名服务器地址: 10.215.173.2 和 fd00:215:173::2，网卡自己那个小网段里的另一个地址。
        // 取在网卡的网段里有两个好处。一是不用另外加路由: 发往这个网段的包本来就进 VPN 网卡。
        // 二是不会多占别人的地址: 这个网段已经因为网卡的地址归了 VPN，真实网络上即使有同样的地址，
        // 抓包期间应用也到不了，再用其中一个当域名服务器不会多挡住任何东西。
        // 它在真实的网络上不存在，发给它的包只在转发里有意义（见 VirtualDns）。
        internal val VIRTUAL_DNS_V4 = byteArrayOf(10, 215.toByte(), 173.toByte(), 2)
        internal val VIRTUAL_DNS_V6 = byteArrayOf(0xfd.toByte(), 0, 0x02, 0x15, 0x01, 0x73, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2)

        /** 启动服务、开始一次抓包用的 Intent。 */
        internal fun startIntent(context: Context, request: CaptureRequest): Intent =
            Intent(context, CaptureVpnService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SCOPE, CaptureScope.encode(request.scope))
                .putExtra(EXTRA_DURATION_MINUTES, request.durationMinutes)

        /**
         * 从启动服务的 Intent 里读出这一次要怎么抓。读不懂（范围不对、时长不在选项里）是 null。
         *
         * [debuggable]: 这是不是可调试的版本。只有可调试的版本认"测试用的时长"这个参数:
         * 端到端检查用它把"到时间自动停止"缩短到几秒。正式版忽略它，时长只能是界面上的那几个选项。
         */
        internal fun planFrom(intent: Intent, debuggable: Boolean): Plan? {
            val scope = intent.getStringExtra(EXTRA_SCOPE)?.let(CaptureScope::decode) ?: return null
            val testMs = if (debuggable) intent.getLongExtra(EXTRA_TEST_DURATION_MS, 0L) else 0L
            if (testMs > 0) return Plan(scope, testMs)
            val minutes = intent.getIntExtra(EXTRA_DURATION_MINUTES, CaptureDefaults.DEFAULT_DURATION_MINUTES)
            if (minutes !in CaptureDefaults.DURATION_OPTIONS_MINUTES) return null
            return Plan(scope, CaptureRequest(scope, minutes).durationMs)
        }

        /**
         * 通知上的那一行字: 有时限的写"到几点几分自动停止"（绝对时间，照用户的 12 / 24 小时制），不限时的写怎么停。
         * 最长的时限是一小时，所以只写几点几分不会有歧义。
         */
        internal fun notificationText(context: Context, endsAt: Long?): String =
            if (endsAt == null) {
                context.getString(R.string.capture_notification_unlimited)
            } else {
                context.getString(R.string.capture_notification_until, DateFormat.getTimeFormat(context).format(Date(endsAt)))
            }
    }
}
