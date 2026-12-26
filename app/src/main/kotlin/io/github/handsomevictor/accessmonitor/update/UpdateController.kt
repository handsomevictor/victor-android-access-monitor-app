package io.github.handsomevictor.accessmonitor.update

import androidx.compose.runtime.Immutable
import io.github.handsomevictor.accessmonitor.core.update.ApkFacts
import io.github.handsomevictor.accessmonitor.core.update.AppVersion
import io.github.handsomevictor.accessmonitor.core.update.Outcome
import io.github.handsomevictor.accessmonitor.core.update.Release
import io.github.handsomevictor.accessmonitor.core.update.UpdateCheck
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.data.update.UpdateInstaller
import io.github.handsomevictor.accessmonitor.data.update.UpdateStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 更新现在进行到哪了。 */
@Immutable
sealed interface UpdateStatus {
    /** 这次打开 App 以后还没检查过。 */
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val release: Release) : UpdateStatus

    /** @param bytes 已经下载了多少字节（总数是 `release.apk.size`）。 */
    data class Downloading(val release: Release, val bytes: Long) : UpdateStatus

    /** 下载并校验完了，交给了系统，等用户在系统的确认框里点一下。 */
    data class Installing(val release: Release) : UpdateStatus

    /** @param release 失败之前已经知道的新版本（可以直接再下载一次）。检查这一步就失败时是 null。 */
    data class Failed(val failure: UpdateFailure, val release: Release?) : UpdateStatus
}

/** 更新器要用的、会联网或读写文件的几样东西。都会阻塞，[UpdateController] 把它们放到后台线程上。 */
class UpdateBackend(
    /** 现在装着的本 App。读不到返回 null。 */
    val installed: () -> ApkFacts?,
    /** 问 GitHub 最新的发布。参数是 token（没有就是 null）。 */
    val latest: (token: String?) -> Outcome<Release>,
    /** 下载并校验。参数: token、哪次发布、现在装着的、要不要继续、进度。 */
    val fetch: (token: String?, release: Release, installed: ApkFacts, keepGoing: () -> Boolean, onProgress: (Long) -> Unit) -> Outcome<File>,
    /** 删掉下载下来的文件。 */
    val clear: () -> Unit,
)

/**
 * 应用内更新的流程（docs/RELEASE.md）: 检查 → 下载 → 校验 → 交给系统安装。整个 App 只有一个。
 *
 * - 同一时间只做一件事。正在检查、下载、安装时，再点"检查"或"下载"不起作用。
 * - 只在两种时候联网: 用户点了按钮；或者 App 进入前台、设置里开着自动检查、并且距上次检查超过 24 小时。没有后台任务。
 * - 自动检查失败时不打扰用户（状态回到"还没检查过"）。用户自己点的检查失败了才显示原因。
 * - token 每次要用时现读，不留在这个对象里。
 *
 * @param supported 这个版本有没有应用内更新（只有正式版有）。没有时所有函数什么都不做。
 * @param autoCheck 设置里"打开 App 时自动检查"开没开。
 */
class UpdateController(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    val supported: Boolean,
    private val store: UpdateStore,
    private val backend: UpdateBackend,
    private val installer: UpdateInstaller,
    private val autoCheck: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {

    private val current = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = current

    // 只在主线程上换（用户点按钮、App 进入前台）；取消时会在别的线程上看一眼，所以标成 volatile。
    @Volatile
    private var job: Job? = null
    private val busy: Boolean get() = job?.isActive == true

    /** 用户点了"检查更新"。 */
    fun check() {
        if (!supported || busy) return
        start { runCheck(manual = true) }
    }

    /**
     * App 进入前台时调用: 清掉上次留下的安装包；该自动检查了就查一次。
     * 正在下载或安装时什么都不做（那时候的文件还要用）。
     */
    fun onForeground() {
        if (!supported || busy) return
        start {
            withContext(io) { backend.clear() }
            // 已经知道有新版本、或者刚失败过，就不自动重查: 不把用户正在看的内容换掉。
            if (current.value != UpdateStatus.Idle && current.value != UpdateStatus.UpToDate) return@start
            val due = try {
                autoCheck() && now() - store.lastCheckMs() >= AUTO_CHECK_INTERVAL_MS
            } catch (_: IOException) {
                false
            }
            if (due) runCheck(manual = false)
        }
    }

    /** 用户点了"下载并安装"（或者失败以后点了"再试一次"）。 */
    fun download() {
        if (!supported || busy) return
        val release = when (val status = current.value) {
            is UpdateStatus.Available -> status.release
            is UpdateStatus.Failed -> status.release
            else -> null
        } ?: return
        start { runDownload(release) }
    }

    /** 用户点了"取消"。下载到一半的文件会删掉；已经交给系统的安装会被放弃。 */
    fun cancel() {
        val running = job ?: return
        val release = when (val status = current.value) {
            is UpdateStatus.Downloading -> status.release
            is UpdateStatus.Installing -> status.release
            else -> return
        }
        // 当场发出"停"的信号，不等: 下载的循环每读一块就看一次。
        running.cancel()
        val _ = scope.launch {
            // 等它真的停了再改状态: 不然它最后报的一次进度会把"已取消"盖掉。
            running.join()
            if (job === running) current.value = UpdateStatus.Available(release)
        }
    }

    /** 开始做一件事。先把它记成"现在在做的事"再让它跑: 它一开始跑，[cancel] 就得能找到它。 */
    private fun start(work: suspend () -> Unit) {
        val created = scope.launch(start = CoroutineStart.LAZY) { work() }
        job = created
        val _ = created.start()
    }

    private suspend fun runCheck(manual: Boolean) {
        val before = current.value
        current.value = UpdateStatus.Checking
        val outcome: Outcome<UpdateCheck> = try {
            val token = store.token()
            withContext(io) {
                val version = backend.installed()?.let { AppVersion.ofVersionCode(it.versionCode) }
                    ?: return@withContext Outcome.Failed(UpdateFailure.UNREADABLE_APK)
                when (val latest = backend.latest(token)) {
                    is Outcome.Ok -> Outcome.Ok(UpdateCheck.of(version, latest.value))
                    is Outcome.Failed -> latest
                }
            }
        } catch (_: IOException) {
            Outcome.Failed(UpdateFailure.STORAGE)
        }
        // GitHub 给了答复（不管是什么）就算查过一次。连不上不算: 下次打开再试。
        val answered = outcome is Outcome.Ok || (outcome as Outcome.Failed).failure != UpdateFailure.NO_NETWORK
        if (answered) {
            try {
                store.setLastCheckMs(now())
            } catch (_: IOException) {
                // 记不下来只是下次会早一点再查。
            }
        }
        current.value = when (outcome) {
            is Outcome.Ok -> when (val check = outcome.value) {
                is UpdateCheck.Available -> UpdateStatus.Available(check.release)
                is UpdateCheck.UpToDate -> UpdateStatus.UpToDate
            }
            is Outcome.Failed -> if (manual) UpdateStatus.Failed(outcome.failure, null) else before
        }
    }

    private suspend fun runDownload(release: Release) {
        current.value = UpdateStatus.Downloading(release, 0)
        val running = currentCoroutineJob()
        try {
            val token = try {
                store.token()
            } catch (_: IOException) {
                null
            }
            val fetched = withContext(io) {
                val installed = backend.installed() ?: return@withContext Outcome.Failed(UpdateFailure.UNREADABLE_APK)
                backend.fetch(token, release, installed, { running.isActive }) { bytes ->
                    current.value = UpdateStatus.Downloading(release, bytes)
                }
            }
            val result = when (fetched) {
                is Outcome.Failed -> fetched
                is Outcome.Ok -> {
                    current.value = UpdateStatus.Installing(release)
                    installer.install(fetched.value)
                }
            }
            current.value = when (result) {
                // 装成功时本 App 一般已经被系统换掉了，走不到这里。走到了就照实显示。
                is Outcome.Ok -> UpdateStatus.UpToDate
                is Outcome.Failed -> if (result.failure == UpdateFailure.CANCELLED) UpdateStatus.Available(release) else UpdateStatus.Failed(result.failure, release)
            }
        } finally {
            // 不管怎么结束（装完、失败、取消），下载下来的文件都删掉。
            withContext(NonCancellable + io) { backend.clear() }
        }
    }

    private suspend fun currentCoroutineJob(): Job = kotlin.coroutines.coroutineContext.job

    companion object {
        /** 自动检查最多每 24 小时一次。 */
        const val AUTO_CHECK_INTERVAL_MS: Long = 24L * 60 * 60 * 1000
    }
}
