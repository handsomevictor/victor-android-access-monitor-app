package io.github.handsomevictor.accessmonitor.probe

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 一次 VPN 探针怎么跑: 模式、要不要给 VPN 配 DNS 服务器、结果文件的名字、把 VPN 留着等外部客户端多少秒。 */
internal data class VpnProbeConfig(val mode: String, val dns: String, val label: String, val holdSeconds: Int) {

    fun toIntent(context: Context): Intent = Intent(context, VpnProbeService::class.java)
        .putExtra(EXTRA_MODE, mode)
        .putExtra(EXTRA_DNS, dns)
        .putExtra(EXTRA_LABEL, label)
        .putExtra(EXTRA_HOLD, holdSeconds)

    companion object {
        const val EXTRA_MODE = "vpn"
        const val EXTRA_DNS = "dns"
        const val EXTRA_LABEL = "label"
        const val EXTRA_HOLD = "hold"

        /** 只有探针自己的流量进 VPN。真实手机上只允许这一种: 别的 App 的流量完全不经过探针。 */
        const val MODE_ONLY_SELF = "only-self"

        /** 不设名单: 所有 App（包括探针自己）的流量都进 VPN。 */
        const val MODE_ALL = "all"

        /** 把探针自己排除在 VPN 之外，其他 App 都进。 */
        const val MODE_EXCLUDED = "excluded"

        /** 只让 shell（adb 命令的身份）进 VPN，探针自己不进。 */
        const val MODE_ALLOWED_SHELL = "allowed-shell"

        /** shell 和探针自己都进 VPN。 */
        const val MODE_ALLOWED_SHELL_SELF = "allowed-shell-self"

        /** 不给 VPN 配 DNS 服务器。 */
        const val DNS_NONE = "none"

        /** 把底下那张网的 DNS 服务器原样配给 VPN。 */
        const val DNS_SYSTEM = "system"

        /**
         * 同上，另外本机代理拒绝连到这些服务器 853 端口（加密 DNS）的连接。
         * 用来看系统的"私人 DNS"在自动模式下会不会退回到 53 端口的明文查询。
         */
        const val DNS_SYSTEM_NO_DOT = "system-no-dot"
        const val MAX_HOLD_SECONDS = 30

        val MODES = setOf(MODE_ONLY_SELF, MODE_ALL, MODE_EXCLUDED, MODE_ALLOWED_SHELL, MODE_ALLOWED_SHELL_SELF)

        fun of(mode: String?, dns: String?, label: String, holdSeconds: Int): VpnProbeConfig = VpnProbeConfig(
            mode = mode.orEmpty(),
            dns = if (dns == DNS_SYSTEM || dns == DNS_SYSTEM_NO_DOT) dns else DNS_NONE,
            label = label,
            holdSeconds = holdSeconds.coerceIn(0, MAX_HOLD_SECONDS),
        )

        fun from(intent: Intent): VpnProbeConfig = of(
            mode = intent.getStringExtra(EXTRA_MODE),
            dns = intent.getStringExtra(EXTRA_DNS),
            label = intent.getStringExtra(EXTRA_LABEL) ?: "manual",
            holdSeconds = intent.getIntExtra(EXTRA_HOLD, 0),
        )
    }
}

/**
 * VPN 探针: 建一个最小的本地 VPN，验证 docs/DATA_SOURCES.md "抓包"一节的两个问题。
 *
 * - P12: "改写地址、写回虚拟网卡、绕到本机代理"这一圈在目标系统上走不走得通（转发见 [VpnForwarder]）。
 * - P11: 进了 VPN 的 DNS 查询，用 getConnectionOwnerUid() 查到的是发起查询的 App 还是系统的 DNS 进程。
 *
 * 安全上的几条，每种模式都一样:
 * - 已经有别的 VPN 连着时不建（建了会把那一个顶掉），只写一条"拒绝"的结果。
 * - 除了"只有探针自己的流量进 VPN"的模式，其余模式只在模拟器上运行。
 * - 测试一做完就关掉虚拟网卡；不管出什么情况，最多 [MAX_RUN_SECONDS] 秒后一定关掉。
 * - 不用前台服务，不拿 wakelock: 探针只在它的页面开着的那一小段时间里运行。
 * - 结果里只有计数、端口、标志位、UID、用时、布尔值和我们自己的测试目标，不记任何包的内容。
 */
class VpnProbeService : VpnService() {

    private val started = AtomicBoolean(false)
    private val stopRequested = CountDownLatch(1)

    @Volatile
    private var forwarder: VpnForwarder? = null

    @Volatile
    private var stopReason = "finished"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && started.compareAndSet(false, true)) {
            val config = VpnProbeConfig.from(intent)
            Thread({ runProbe(config) }, "vpn-probe").start()
        }
        return START_NOT_STICKY
    }

    /** 系统收回了 VPN（比如别的 VPN 连上了，或者有人在系统设置里断开了它）。 */
    override fun onRevoke() {
        requestStop("revoked")
        super.onRevoke()
    }

    override fun onDestroy() {
        requestStop("service destroyed")
        super.onDestroy()
    }

    private fun requestStop(reason: String) {
        if (stopRequested.count > 0) stopReason = reason
        stopRequested.countDown()
        forwarder?.stop()
    }

    private fun runProbe(config: VpnProbeConfig) {
        val root = baseResult(this, config)
        try {
            val refusal = refusalReason(config)
            if (refusal != null) {
                root.put("status", "refused: $refusal")
            } else {
                establishAndRun(config, root)
            }
        } catch (e: Exception) {
            root.put("status", "failed").put("errorType", e.javaClass.name).put("errorMessage", e.message ?: "")
        } finally {
            forwarder?.stop()
            root.put("stopReason", stopReason)
            publish(this, config.label, root)
            stopRequested.countDown()
            stopSelf()
        }
    }

    /** 不能建 VPN 的原因；可以建时返回 null。 */
    private fun refusalReason(config: VpnProbeConfig): String? {
        if (config.mode !in VpnProbeConfig.MODES) return "unknown mode"
        if (config.mode != VpnProbeConfig.MODE_ONLY_SELF && !looksLikeEmulator()) {
            return "mode ${config.mode} is emulator-only; this device does not look like an emulator"
        }
        if (anotherVpnIsActive()) return "another VPN is active"
        // 页面在启动服务之前已经取得同意；这里再核对一遍，同意被收回了就不建。
        if (VpnService.prepare(this) != null) return "consent missing"
        return null
    }

    private fun anotherVpnIsActive(): Boolean {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        // 这个接口虽然标了过时，却是唯一能马上列出全部网络（包括不管本 App 的 VPN）的办法；用回调的话要等，等不到也不能说明没有。
        @Suppress("DEPRECATION")
        val networks = connectivity.allNetworks
        return networks.any { connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }

    private fun establishAndRun(config: VpnProbeConfig, root: JSONObject) {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val setup = JSONObject()
        root.put("setup", setup)

        // 建 VPN 之前先看好底下那张网: 它通不通、它的 DNS 服务器是谁。
        val underlying = connectivity.activeNetwork
        val underlyingCapabilities = underlying?.let { connectivity.getNetworkCapabilities(it) }
        val underlyingLink = underlying?.let { connectivity.getLinkProperties(it) }
        val systemDns: List<InetAddress> = underlyingLink?.dnsServers.orEmpty()
        setup.put(
            "underlyingNetwork",
            JSONObject()
                .put("present", underlying != null)
                .put("internet", underlyingCapabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
                .put("validated", underlyingCapabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
                .put("dnsServers", systemDns.size)
                .put("privateDnsActive", underlyingLink?.isPrivateDnsActive == true)
                .put("privateDnsServerNameSet", underlyingLink?.privateDnsServerName != null),
        )
        setup.put("privateDnsModeSetting", privateDnsMode())

        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .setBlocking(true)
            .addAddress(TUN_V4, TUN_V4_PREFIX)
            .addAddress(TUN_V6, TUN_V6_PREFIX)
            .addRoute(ANY_V4, 0)
            .addRoute(ANY_V6, 0)
        try {
            when (config.mode) {
                VpnProbeConfig.MODE_ONLY_SELF -> builder.addAllowedApplication(packageName)
                VpnProbeConfig.MODE_EXCLUDED -> builder.addDisallowedApplication(packageName)
                VpnProbeConfig.MODE_ALLOWED_SHELL -> builder.addAllowedApplication(SHELL_PACKAGE)
                VpnProbeConfig.MODE_ALLOWED_SHELL_SELF -> builder.addAllowedApplication(SHELL_PACKAGE).addAllowedApplication(packageName)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            root.put("status", "refused: a package on the list is not installed")
            return
        }
        val dnsAdded = JSONArray()
        if (config.dns != VpnProbeConfig.DNS_NONE) {
            for (server in systemDns) {
                builder.addDnsServer(server)
                // DNS 服务器的地址只在模拟器上写出来；别的设备上只写它属于哪一类。
                dnsAdded.put(if (looksLikeEmulator()) server.hostAddress else VpnForwarder.addressClass(server.address))
            }
        }
        setup.put("dnsServersAdded", dnsAdded)
        val refuseDotTo = if (config.dns == VpnProbeConfig.DNS_SYSTEM_NO_DOT) systemDns.map { it.address } else emptyList()
        setup.put("refusesPort853ToThoseServers", refuseDotTo.isNotEmpty())

        // 先登记回调再建 VPN，才不会错过"VPN 这张网可用了"的通知。
        val vpnAvailable = CountDownLatch(1)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                vpnAvailable.countDown()
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivity.registerNetworkCallback(request, callback)

        val began = SystemClock.elapsedRealtime()
        val tun = try {
            builder.establish()
        } catch (e: RuntimeException) {
            connectivity.unregisterNetworkCallback(callback)
            throw e
        }
        if (tun == null) {
            connectivity.unregisterNetworkCallback(callback)
            root.put("status", "refused: establish() returned null")
            return
        }
        setup.put("establishMillis", SystemClock.elapsedRealtime() - began)

        val myUid = Process.myUid()
        val active = VpnForwarder(
            tun = tun,
            tunV4 = bytesOf(TUN_V4),
            tunV6 = bytesOf(TUN_V6),
            testHost = TEST_HOST,
            recordServerAddresses = looksLikeEmulator(),
            refuseDotTo = refuseDotTo,
            protectTcp = { protect(it) },
            protectUdp = { protect(it) },
            connectionOwnerUid = { protocol, local, remote -> connectivity.getConnectionOwnerUid(protocol, local, remote) },
            uidClass = { uid -> uidClass(uid, myUid) },
        )
        forwarder = active
        active.start()
        // 不管后面出什么情况，到时间一定关掉虚拟网卡。
        Thread(
            {
                if (!stopRequested.await(MAX_RUN_SECONDS, TimeUnit.SECONDS)) requestStop("time cap of $MAX_RUN_SECONDS s")
            },
            "vpn-probe-cap",
        ).start()
        setup.put("proxyPort", active.proxyPort)
        setup.put("probeUid", myUid)
        setup.put("tunAddresses", JSONArray().put("$TUN_V4/$TUN_V4_PREFIX").put("$TUN_V6/$TUN_V6_PREFIX"))
        setup.put("mtu", MTU)

        // 探针自己在 VPN 里时，等系统说"VPN 这张网可用了"再开始，不然头一个连接可能还走在原来的网上。
        // 探针自己不在 VPN 里时收不到这个通知，等一小会儿就往下走。
        val selfInVpn = config.mode != VpnProbeConfig.MODE_EXCLUDED && config.mode != VpnProbeConfig.MODE_ALLOWED_SHELL
        val seen = vpnAvailable.await(if (selfInVpn) VPN_READY_WAIT_MS else VPN_READY_WAIT_OUTSIDE_MS, TimeUnit.MILLISECONDS)
        connectivity.unregisterNetworkCallback(callback)
        setup.put("vpnNetworkSeenByProbe", seen)
        setup.put("vpnReadyMillis", SystemClock.elapsedRealtime() - began)
        setup.put(
            "probeDefaultNetworkIsVpn",
            connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
        )
        root.put("status", "ran")

        val tests = VpnProbeTests(
            forwarder = active,
            fakeV4 = InetAddress.getByAddress(bytesOf(FAKE_V4)),
            fakeV6 = InetAddress.getByAddress(bytesOf(FAKE_V6)),
            testHost = TEST_HOST,
            testUrl = TEST_URL,
        )
        try {
            if (config.holdSeconds > 0) {
                // 留着 VPN，等外部的客户端（脚本从设备的 shell 里发起）连进来。
                active.phase = "hold"
                val interrupted = stopRequested.await(config.holdSeconds.toLong(), TimeUnit.SECONDS)
                root.put(
                    "hold",
                    JSONObject()
                        .put("seconds", config.holdSeconds)
                        .put("endedEarly", interrupted)
                        .put("tcpOnTun", active.tcpFlowsJson("hold"))
                        .put("dnsOnTun", active.dnsJson("hold")),
                )
            }
            if (config.mode == VpnProbeConfig.MODE_EXCLUDED) root.put("ownUnprotectedConnect", tests.ownUnprotectedConnect())
            if (config.mode == VpnProbeConfig.MODE_ONLY_SELF || config.mode == VpnProbeConfig.MODE_ALL) {
                root.put("tests", tests.runAll().fold(JSONArray()) { array, test -> array.put(test) })
            }
        } finally {
            tests.close()
        }
        active.phase = "done"
        active.stop()
        root.put("counters", active.countersJson())
        root.put("sessionTable", active.sessionTableJson())
        root.put("allTcpFlows", active.tcpFlowsJson())
        root.put("allDnsOnTun", active.dnsJson())
    }

    /** 系统设置里"私人 DNS"的模式。只读。读不到时写明原因。 */
    private fun privateDnsMode(): String = try {
        Settings.Global.getString(contentResolver, SETTING_PRIVATE_DNS_MODE) ?: "not set"
    } catch (e: SecurityException) {
        "unreadable: ${e.javaClass.simpleName}"
    }

    companion object {
        /** 最近一次 VPN 探针的结果文本。页面用它来显示结果。 */
        val results = MutableStateFlow<String?>(null)

        private const val TUN_V4 = "10.215.173.1"
        private const val TUN_V4_PREFIX = 30
        private const val TUN_V6 = "fd00:215:173::1"
        private const val TUN_V6_PREFIX = 126
        private const val ANY_V4 = "0.0.0.0"
        private const val ANY_V6 = "::"
        private const val MTU = 1500

        /** 假目标: 文档示例网段里的地址，公网上不存在，由探针自己应答。 */
        private const val FAKE_V4 = "198.51.100.7"
        private const val FAKE_V6 = "2001:db8::7"

        /** 唯一真正往外连的主机。它在 App 的联网白名单里。 */
        internal const val TEST_HOST = "github.com"
        internal const val TEST_URL = "https://github.com/"

        private const val SHELL_PACKAGE = "com.android.shell"
        private const val SHELL_UID = 2000
        private const val SETTING_PRIVATE_DNS_MODE = "private_dns_mode"
        private const val MAX_RUN_SECONDS = 90L
        private const val VPN_READY_WAIT_MS = 5_000L
        private const val VPN_READY_WAIT_OUTSIDE_MS = 2_000L
        private const val PROBE_VERSION = 1

        private fun bytesOf(address: String): ByteArray =
            requireNotNull(IpAddress.parse(address)) { "地址写错了: $address" }.toByteArray()

        /** 这台设备像不像模拟器。两个条件都满足才算: 拿不准时按"不是"处理，那些模式就不运行。 */
        internal fun looksLikeEmulator(): Boolean {
            val hardware = Build.HARDWARE.lowercase()
            val fingerprint = Build.FINGERPRINT.lowercase()
            val hardwareMatches = hardware == "ranchu" || hardware == "goldfish"
            val buildMatches = fingerprint.contains("generic") || fingerprint.contains("/sdk_") || fingerprint.contains("/emu")
            return hardwareMatches && buildMatches
        }

        private fun uidClass(uid: Int, myUid: Int): String = when (uid) {
            myUid -> "self"
            SHELL_UID -> "shell($SHELL_UID)"
            Process.ROOT_UID -> "root(0)"
            Process.INVALID_UID -> "invalid(-1)"
            else -> uid.toString()
        }

        private fun baseResult(context: Context, config: VpnProbeConfig): JSONObject = JSONObject()
            .put("label", config.label)
            .put("kind", "vpn")
            .put("probeVersion", PROBE_VERSION)
            .put("mode", config.mode)
            .put("dns", config.dns)
            .put("holdSeconds", config.holdSeconds)
            .put(
                "device",
                JSONObject()
                    .put("sdkInt", Build.VERSION.SDK_INT)
                    .put("release", Build.VERSION.RELEASE)
                    .put("looksLikeEmulator", looksLikeEmulator())
                    .put("probeTargetSdk", context.applicationInfo.targetSdkVersion),
            )

        /** 没有建 VPN 就结束的情况（比如没有得到同意）: 也写一份结果，脚本才等得到文件。 */
        internal fun publishRefusal(context: Context, config: VpnProbeConfig, reason: String) {
            publish(context, config.label, baseResult(context, config).put("status", "refused: $reason").put("stopReason", "not started"))
        }

        private fun publish(context: Context, label: String, root: JSONObject) {
            val text = root.toString(2)
            // 先写临时文件再改名，取文件的一方不会读到写了一半的内容。
            val target = File(context.filesDir, "probe-$label.json")
            val temp = File(context.filesDir, "probe-$label.json.tmp")
            try {
                temp.writeText(text)
                if (!temp.renameTo(target)) target.writeText(text)
            } catch (e: IOException) {
                results.value = "${e.javaClass.name}: ${e.message}\n$text"
                return
            }
            results.value = text
        }
    }
}
