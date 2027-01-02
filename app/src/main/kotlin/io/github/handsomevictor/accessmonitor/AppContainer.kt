package io.github.handsomevictor.accessmonitor

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.database.SQLException
import android.os.Build
import coil3.ImageLoader
import io.github.handsomevictor.accessmonitor.capture.CaptureSessions
import io.github.handsomevictor.accessmonitor.capture.CaptureVpnService
import io.github.handsomevictor.accessmonitor.capture.RepositoryCaptureStore
import io.github.handsomevictor.accessmonitor.core.capture.WebBrowsers
import io.github.handsomevictor.accessmonitor.core.capture.WebLinkHandlers
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.update.UpdateClient
import io.github.handsomevictor.accessmonitor.core.update.UpdateDownloader
import io.github.handsomevictor.accessmonitor.core.update.UpdateSource
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheck
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import io.github.handsomevictor.accessmonitor.data.export.DataExporter
import io.github.handsomevictor.accessmonitor.data.export.LocalData
import io.github.handsomevictor.accessmonitor.diagnostics.SelfCheckRunner
import io.github.handsomevictor.accessmonitor.data.gateway.GrantGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemGrantGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemPackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemUsageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SystemWebLinkGateway
import io.github.handsomevictor.accessmonitor.data.job.SnapshotRunner
import io.github.handsomevictor.accessmonitor.data.job.SnapshotSchedule
import io.github.handsomevictor.accessmonitor.data.job.SnapshotWork
import io.github.handsomevictor.accessmonitor.data.notify.DataStoreNoticeStore
import io.github.handsomevictor.accessmonitor.data.notify.NoticeStore
import io.github.handsomevictor.accessmonitor.data.notify.NotifyingSnapshot
import io.github.handsomevictor.accessmonitor.data.notify.SnapshotNoticePlanner
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RetentionCleaner
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.data.settings.DataStoreSettings
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.data.update.ApkInspector
import io.github.handsomevictor.accessmonitor.data.update.DataStoreUpdateStore
import io.github.handsomevictor.accessmonitor.data.update.SystemUpdateInstaller
import io.github.handsomevictor.accessmonitor.data.update.UpdateStore
import io.github.handsomevictor.accessmonitor.data.update.UrlConnectionTransport
import io.github.handsomevictor.accessmonitor.export.UserData
import io.github.handsomevictor.accessmonitor.notify.SnapshotNotifier
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureControl
import io.github.handsomevictor.accessmonitor.ui.capture.SystemCaptureControl
import io.github.handsomevictor.accessmonitor.ui.icons.appIconLoader
import io.github.handsomevictor.accessmonitor.update.UpdateBackend
import io.github.handsomevictor.accessmonitor.update.UpdateController
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 手写的依赖容器: 整个 App 共用的对象都在这里建，只建一次。
 *
 * 全部是 `lazy`: 第一次用到时才建。数据库第一次用到是在后台线程上（刷新和 Flow 都在后台线程跑），
 * 所以打开数据库不会占主线程。
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val database: MonitorDatabase by lazy { MonitorDatabase.open(appContext) }

    val grants: GrantGateway by lazy { SystemGrantGateway(appContext) }

    // 读系统数据的网关。刷新流程和诊断共用同一组。
    private val packages by lazy { SystemPackageGateway(appContext) }
    private val special by lazy { SystemSpecialAccessGateway(appContext) }
    private val appOps by lazy { SystemAppOpsGateway(appContext) }
    private val net by lazy { SystemNetStatsGateway(appContext) }
    private val usage by lazy { SystemUsageGateway(appContext) }
    private val webLinks by lazy { SystemWebLinkGateway(appContext) }

    val pipeline: RefreshPipeline by lazy { RefreshPipeline(database, packages, special, appOps, net, usage) }

    val repository: MonitorRepository by lazy { MonitorRepository(database, pipeline, SystemComponentGateway(appContext)) }

    /** 抓包记录的读写（会话和连接记录）。 */
    val captures: CaptureRepository by lazy { CaptureRepository(database) }

    /** 界面开始、停止抓包，和看抓包现在怎么样了，用的那一个。 */
    val captureControl: CaptureControl by lazy { SystemCaptureControl(appContext) }

    /**
     * 系统设置里"正在抓包"这一类通知是不是开着（null: 问不到）。类别还没建出来的算开着: 第一次抓包时才建，建的时候默认是开的。
     * 要问系统服务，在后台线程做。
     */
    suspend fun captureChannelOn(): Boolean? = withContext(Dispatchers.IO) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return@withContext null
        val channel = manager.getNotificationChannel(CaptureVpnService.CHANNEL_ID) ?: return@withContext true
        channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /**
     * 手机上哪些应用是浏览器（包名）。抓包的结果页用它在浏览器那一组里加一句说明。
     * 要问系统，在后台线程做。问不到时是空的: 拿不准就不加那句说明。
     */
    suspend fun webBrowsers(): Set<String> = withContext(Dispatchers.IO) {
        WebBrowsers.of((webLinks.handlers() as? Reading.Ok)?.value ?: WebLinkHandlers.UNKNOWN)
    }

    /** 抓包的服务开始、结束会话和写记录用的那一个。和下面的"给上一次收尾"共用一把锁，所以整个 App 只能有一个。 */
    val captureSessions: CaptureSessions by lazy { CaptureSessions(RepositoryCaptureStore(captures)) }

    /**
     * 上一次抓包进行到一半时进程被结束掉的话，库里那次会话没有结束时间: 在这里补上。App 启动时调一次。
     *
     * 进程刚启动时一定没有抓包在跑；这之后才开始的抓包不会被它收尾掉（见 [CaptureSessions]）。在后台线程做。
     */
    fun closeUnfinishedCaptures() {
        val _ = appScope.launch(Dispatchers.IO) {
            try {
                val _ = captureSessions.closeLeftovers()
            } catch (_: SQLException) {
                // 补不上（比如空间满了）: 下次启动再试。界面上这一次显示成"没有正常结束"。
            }
        }
    }

    /** 跟着整个 App 走的协程范围。只给界面触发的刷新用: 页面关了，已经开始的刷新照常跑完。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 界面触发的刷新（进入前台、手动下拉）。 */
    val refresher: Refresher by lazy { Refresher(repository, appScope) }

    /** 用户的设置（存在 DataStore 里）。 */
    val settings: SettingsStore by lazy { DataStoreSettings(appContext) }

    /** 本 App 自己的授权现在有没有。新拿到读数据要用的授权时马上刷新一次。 */
    val grantMonitor: GrantMonitor by lazy { GrantMonitor(grants, refresher, appScope) }

    /**
     * 用户现在的设置。null 是还没从文件里读出来（只有刚启动的一瞬间）。
     *
     * 第一次用到时就开始读并一直留着: 转屏重建界面时不用再等一次文件。
     */
    val userSettings: StateFlow<UserSettings?> by lazy {
        settings.settings.map<UserSettings, UserSettings?> { it }.stateIn(appScope, SharingStarted.Eagerly, null)
    }

    /**
     * 让定时快照任务跟着设置走: 开着就保证已经登记，用户关了就取消。App 启动时调一次，之后设置一变就照办。
     *
     * 登记和取消要问系统服务，在后台线程做。
     */
    fun keepSnapshotScheduleInStep() {
        val _ = appScope.launch {
            settings.settings.map { it.snapshotEnabled }.distinctUntilChanged().collect { enabled ->
                val _ = SnapshotSchedule.apply(appContext, enabled)
            }
        }
    }

    private val cleaner by lazy { RetentionCleaner(database) }

    /**
     * 到时间了就清一次超出保留期的历史（一天最多一次；没到时间只是查一行）。App 进入前台时调用。
     *
     * 定时快照里也会清。这里再清一次是因为用户可以把定时快照关掉，那样历史记录就只有这里清了。
     */
    fun cleanHistoryIfDue() {
        val _ = appScope.launch(Dispatchers.IO) {
            try {
                val _ = cleaner.cleanIfDue(settings.settings.first().retention)
            } catch (_: SQLException) {
                // 清不了（比如空间满了）: 下次再试，不让 App 崩。
            }
        }
    }

    /** 数据库现在占多少字节。在后台线程读。 */
    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) { MonitorDatabase.sizeBytes(appContext) }

    /** 系统设置里本 App 的那一类通知是不是开着（null: 问不到）。要问系统服务，在后台线程做。 */
    suspend fun noticeChannelOn(): Boolean? = withContext(Dispatchers.IO) { notifier.channelOn() }

    /**
     * 本 App 现在有没有联网权限。清单里一直声明着，但有的系统可以单独关掉一个应用的这项权限，所以要现问。
     * 要问系统服务，在后台线程做。
     */
    suspend fun networkAllowed(): Boolean = withContext(Dispatchers.IO) {
        appContext.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
    }

    /** 引导走完或跳过了: 记下来，下次打开不再出现。写不进去（比如空间满了）就下次再出现一次，不当成错误。 */
    fun finishOnboarding() {
        val _ = appScope.launch {
            try {
                settings.update { it.copy(onboardingDone = true) }
            } catch (_: IOException) {
                // 见上面的说明。
            }
        }
    }

    /** App 图标的加载器（带内存缓存）。整个 App 共用一个。 */
    val iconLoader: ImageLoader by lazy { appIconLoader(appContext) }

    /** 通知自己记的"哪些事已经通知过"。 */
    private val noticeStore: NoticeStore by lazy { DataStoreNoticeStore(appContext) }

    /** 把通知交给系统的那一头。 */
    val notifier: SnapshotNotifier by lazy { SnapshotNotifier(appContext) }

    /** 保证通知类别存在。App 启动时调一次；要问系统服务，在后台线程做。 */
    fun ensureNotificationChannel() {
        val _ = appScope.launch { notifier.ensureChannel() }
    }

    /**
     * 定时快照要做的事: 刷新，到时间了清理历史，最后看有没有值得通知的变化（最多发一条汇总）。
     * 保留期和通知的设置每次运行时从设置里现读。通知只在这里发，没有别的后台工作。
     */
    val snapshotWork: SnapshotWork by lazy {
        NotifyingSnapshot(
            work = SnapshotRunner(pipeline, cleaner, retention = { settings.settings.first().retention }),
            planner = SnapshotNoticePlanner(database, noticeStore, settings = { settings.settings.first() }),
            poster = notifier,
        )
    }

    /** 设置页上的"导出数据"和"清除所有数据"。 */
    val userData: UserData by lazy {
        UserData(
            LocalData(
                db = database,
                pipeline = pipeline,
                exporter = DataExporter(database, appVersion = versionName.orEmpty()),
                notices = noticeStore,
                settings = { settings.settings.first() },
                // 存下来的诊断结果里也有数据源的读取情况: 一起删。
                alsoClear = { val _ = File(appContext.filesDir, SelfCheck.FILE_NAME).delete() },
            ),
        )
    }

    private val selfCheck by lazy {
        SelfCheck(
            packages, special, appOps, net, usage, grants, database,
            job = { SnapshotSchedule.status(appContext) },
            sdk = Build.VERSION.SDK_INT,
            lastRefreshMs = { pipeline.lastDurationMs },
        )
    }

    private val selfCheckRunner by lazy { SelfCheckRunner(refresher, check = { selfCheck.run() }, directory = { appContext.filesDir }) }

    /** 跑一次诊断并把结果存成 `selfcheck.json`。排在界面触发的刷新后面，见 [SelfCheckRunner]。 */
    suspend fun runSelfCheck(): SelfCheckReport = selfCheckRunner.run()

    // ---- 应用内更新（docs/RELEASE.md）。只有正式版有。 ----

    /** 上次检查更新的时间。 */
    private val updateStore: UpdateStore by lazy { DataStoreUpdateStore(appContext) }

    private val apkInspector by lazy { ApkInspector(appContext) }

    /** 本应用自己发起连接的唯一出口。只有 [updates] 用它。（抓包转发的是别的应用的连接，不经过这里。） */
    private val transport by lazy { UrlConnectionTransport() }

    /** 下载的安装包放在缓存目录下的这个子目录里。用完就删。 */
    private val updateDir: File get() = File(appContext.cacheDir, "update")

    private val updateClient by lazy { UpdateClient(transport) }

    private val downloader by lazy { UpdateDownloader(updateClient, updateDir, apkInspector::archive) }

    /** 现在装的版本号。读不到是 null。 */
    val versionName: String? by lazy {
        try {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    /** 更新的流程。调试版和性能基准用的版本（包名带后缀）没有这个功能: 它们自己不发起任何连接。 */
    val updates: UpdateController by lazy {
        UpdateController(
            scope = appScope,
            io = Dispatchers.IO,
            supported = appContext.packageName == UpdateSource.RELEASE_PACKAGE,
            store = updateStore,
            backend = UpdateBackend(
                installed = apkInspector::installed,
                latest = { updateClient.latestRelease() },
                fetch = { release, installed, keepGoing, onProgress -> downloader.fetch(release, installed, keepGoing, onProgress) },
                clear = { downloader.clear() },
            ),
            installer = SystemUpdateInstaller(appContext),
            autoCheck = { settings.settings.first().autoUpdateCheck },
        )
    }
}
