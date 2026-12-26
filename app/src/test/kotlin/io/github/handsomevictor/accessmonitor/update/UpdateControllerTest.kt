package io.github.handsomevictor.accessmonitor.update

import io.github.handsomevictor.accessmonitor.core.update.ApkFacts
import io.github.handsomevictor.accessmonitor.core.update.AppVersion
import io.github.handsomevictor.accessmonitor.core.update.Outcome
import io.github.handsomevictor.accessmonitor.core.update.Release
import io.github.handsomevictor.accessmonitor.core.update.ReleaseAsset
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.data.update.InMemoryUpdateStore
import io.github.handsomevictor.accessmonitor.data.update.UpdateInstaller
import io.github.handsomevictor.accessmonitor.data.update.UpdateStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用内更新的流程: 什么时候联网、每一步之后是什么状态、失败和取消以后怎么收场。
 *
 * 联网、下载、安装都是假的。测试里的 token 只写 `example` 这个词。
 */
class UpdateControllerTest {

    private val installed = ApkFacts("com.example.app", 301, setOf("ab"))
    private val api = "https://api.github.com/repos/example/example/releases/assets"

    private fun release(version: AppVersion) = Release(
        version,
        "- fixed",
        ReleaseAsset("app.apk", "$api/1", 3_000_000),
        ReleaseAsset("app.apk.sha256", "$api/2", 80),
    )

    private val newer = release(AppVersion(0, 3, 2))

    // ---- 假的后端 ----

    private var installedFacts: ApkFacts? = installed
    private var latest: Outcome<Release> = Outcome.Ok(newer)
    private var fetchResult: Outcome<File> = Outcome.Ok(File("update.apk"))
    private var duringFetch: (keepGoing: () -> Boolean, onProgress: (Long) -> Unit) -> Unit = { _, _ -> }
    private var installResult: suspend () -> Outcome<Unit> = { Outcome.Failed(UpdateFailure.INSTALL_FAILED) }

    private val latestTokens = mutableListOf<String?>()
    private val fetchTokens = mutableListOf<String?>()
    private var clears = 0
    private var installs = 0
    private val seen = mutableListOf<UpdateStatus>()

    private var clock = 1_000_000_000_000L
    private var autoCheck = true
    private var store: UpdateStore = InMemoryUpdateStore()

    private val backend = UpdateBackend(
        installed = { installedFacts },
        latest = { token ->
            latestTokens += token
            seen += controller.status.value
            latest
        },
        fetch = { token, _, _, keepGoing, onProgress ->
            fetchTokens += token
            seen += controller.status.value
            duringFetch(keepGoing, onProgress)
            fetchResult
        },
        clear = { clears++ },
    )

    // 不切线程: 每一步都在调用的那一刻跑到下一个挂起点，测试里不用等。
    private fun controller(supported: Boolean = true) = UpdateController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        io = Dispatchers.Unconfined,
        supported = supported,
        store = store,
        backend = backend,
        installer = UpdateInstaller {
            installs++
            seen += controller.status.value
            installResult()
        },
        autoCheck = { autoCheck },
        now = { clock },
    )

    private var built: UpdateController? = null
    private val controller: UpdateController get() = built ?: controller().also { built = it }

    private fun lastCheck(): Long = runBlocking { store.lastCheckMs() }

    // ---- 检查 ----

    @Test
    fun `一开始是还没检查过，什么都没联网`() {
        assertEquals(UpdateStatus.Idle, controller.status.value)
        assertTrue(latestTokens.isEmpty())
    }

    @Test
    fun `有更新的版本 - 显示有新版本`() {
        controller.check()
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
        assertEquals(listOf<UpdateStatus>(UpdateStatus.Checking), seen)
        assertEquals(clock, lastCheck())
    }

    @Test
    fun `最新的发布和现在装的一样或者更旧 - 已经是最新`() {
        for (version in listOf(AppVersion(0, 3, 1), AppVersion(0, 2, 9))) {
            latest = Outcome.Ok(release(version))
            controller.check()
            assertEquals(UpdateStatus.UpToDate, controller.status.value)
        }
    }

    @Test
    fun `检查时带上保存着的 token，没有就不带`() {
        controller.check()
        runBlocking { assertTrue(store.saveToken("example")) }
        controller.check()
        assertEquals(listOf(null, "example"), latestTokens)
    }

    @Test
    fun `用户自己点的检查失败了，显示原因`() {
        for (failure in listOf(UpdateFailure.TOKEN_NEEDED, UpdateFailure.TOKEN_REJECTED, UpdateFailure.RATE_LIMITED, UpdateFailure.BAD_RESPONSE)) {
            latest = Outcome.Failed(failure)
            controller.check()
            assertEquals(UpdateStatus.Failed(failure, null), controller.status.value)
        }
    }

    @Test
    fun `连不上不算查过一次，GitHub 给了答复才算`() {
        latest = Outcome.Failed(UpdateFailure.NO_NETWORK)
        controller.check()
        assertEquals(UpdateStatus.Failed(UpdateFailure.NO_NETWORK, null), controller.status.value)
        assertEquals(0L, lastCheck())

        latest = Outcome.Failed(UpdateFailure.TOKEN_NEEDED)
        controller.check()
        assertEquals(clock, lastCheck())
    }

    @Test
    fun `读不到自己的安装信息时不联网`() {
        installedFacts = null
        controller.check()
        assertEquals(UpdateStatus.Failed(UpdateFailure.UNREADABLE_APK, null), controller.status.value)
        assertTrue(latestTokens.isEmpty())
    }

    @Test
    fun `没有应用内更新的版本（调试版）什么都不做`() {
        built = controller(supported = false)
        controller.check()
        controller.onForeground()
        controller.download()
        controller.cancel()
        assertEquals(UpdateStatus.Idle, controller.status.value)
        assertTrue(latestTokens.isEmpty())
        assertEquals(0, clears)
    }

    /** 读 token 时停住的 store: 用来让一次检查停在半路。 */
    private class GatedStore(val gate: CompletableDeferred<Unit>, private val inner: UpdateStore = InMemoryUpdateStore()) : UpdateStore by inner {
        override val hasToken: Flow<Boolean> get() = inner.hasToken

        override suspend fun token(): String? {
            gate.await()
            return inner.token()
        }
    }

    @Test
    fun `正在检查的时候再点检查或下载不起作用`() {
        val gate = CompletableDeferred<Unit>()
        store = GatedStore(gate)
        controller.check()
        assertEquals(UpdateStatus.Checking, controller.status.value)
        controller.check()
        controller.download()
        controller.onForeground()
        gate.complete(Unit)
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
        assertEquals(1, latestTokens.size)
    }

    // ---- 进入前台时的自动检查 ----

    @Test
    fun `进入前台 - 从没查过就查一次，并清掉上次留下的文件`() {
        controller.onForeground()
        assertEquals(1, clears)
        assertEquals(1, latestTokens.size)
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
    }

    @Test
    fun `进入前台 - 距上次检查不到 24 小时不联网，满 24 小时才查`() {
        latest = Outcome.Ok(release(AppVersion(0, 3, 1)))
        controller.onForeground()
        assertEquals(1, latestTokens.size)

        clock += UpdateController.AUTO_CHECK_INTERVAL_MS - 1
        controller.onForeground()
        assertEquals(1, latestTokens.size)

        clock += 1
        controller.onForeground()
        assertEquals(2, latestTokens.size)
        assertEquals(3, clears)
    }

    @Test
    fun `进入前台 - 设置里关了自动检查就不联网，但文件照样清`() {
        autoCheck = false
        controller.onForeground()
        assertTrue(latestTokens.isEmpty())
        assertEquals(1, clears)
        assertEquals(UpdateStatus.Idle, controller.status.value)
    }

    @Test
    fun `自动检查失败了不打扰用户`() {
        latest = Outcome.Failed(UpdateFailure.TOKEN_NEEDED)
        controller.onForeground()
        assertEquals(UpdateStatus.Idle, controller.status.value)
        // 但算查过一次: 24 小时内不再试。
        controller.onForeground()
        assertEquals(1, latestTokens.size)
    }

    @Test
    fun `自动检查连不上 - 不算查过，下次进入前台再试`() {
        latest = Outcome.Failed(UpdateFailure.NO_NETWORK)
        controller.onForeground()
        controller.onForeground()
        assertEquals(2, latestTokens.size)
        assertEquals(UpdateStatus.Idle, controller.status.value)
    }

    @Test
    fun `已经知道有新版本或者刚失败过时，进入前台不重新查`() {
        controller.check()
        clock += UpdateController.AUTO_CHECK_INTERVAL_MS * 2
        controller.onForeground()
        assertEquals(1, latestTokens.size)
        assertEquals(UpdateStatus.Available(newer), controller.status.value)

        fetchResult = Outcome.Failed(UpdateFailure.CHECKSUM_MISMATCH)
        controller.download()
        controller.onForeground()
        assertEquals(1, latestTokens.size)
        assertEquals(UpdateStatus.Failed(UpdateFailure.CHECKSUM_MISMATCH, newer), controller.status.value)
    }

    @Test
    fun `记上次检查时间的文件读不了时，不自动检查`() {
        store = object : UpdateStore by InMemoryUpdateStore() {
            override suspend fun lastCheckMs(): Long = throw IOException("读不了")
        }
        controller.onForeground()
        assertTrue(latestTokens.isEmpty())
        assertEquals(UpdateStatus.Idle, controller.status.value)
    }

    // ---- 下载和安装 ----

    @Test
    fun `没有新版本可下载时点下载不起作用`() {
        controller.download()
        assertTrue(fetchTokens.isEmpty())
        latest = Outcome.Ok(release(AppVersion(0, 3, 1)))
        controller.check()
        controller.download()
        assertTrue(fetchTokens.isEmpty())
    }

    @Test
    fun `下载、校验、交给系统 - 每一步的状态`() {
        duringFetch = { _, onProgress ->
            onProgress(1_000_000)
            seen += controller.status.value
        }
        controller.check()
        seen.clear()
        controller.download()
        assertEquals(
            listOf(UpdateStatus.Downloading(newer, 0), UpdateStatus.Downloading(newer, 1_000_000), UpdateStatus.Installing(newer)),
            seen,
        )
        assertEquals(1, installs)
        // 系统拒绝了。
        assertEquals(UpdateStatus.Failed(UpdateFailure.INSTALL_FAILED, newer), controller.status.value)
        assertEquals(1, clears)
    }

    @Test
    fun `下载时带上保存着的 token`() {
        runBlocking { assertTrue(store.saveToken("example")) }
        controller.check()
        controller.download()
        assertEquals(listOf<String?>("example"), fetchTokens)
    }

    @Test
    fun `系统说装好了 - 已经是最新，文件删掉`() {
        installResult = { Outcome.Ok(Unit) }
        controller.check()
        controller.download()
        assertEquals(UpdateStatus.UpToDate, controller.status.value)
        assertEquals(1, clears)
    }

    @Test
    fun `校验没过 - 不交给系统，显示原因，文件删掉，可以再试一次`() {
        fetchResult = Outcome.Failed(UpdateFailure.SIGNER_MISMATCH)
        controller.check()
        controller.download()
        assertEquals(UpdateStatus.Failed(UpdateFailure.SIGNER_MISMATCH, newer), controller.status.value)
        assertEquals(0, installs)
        assertEquals(1, clears)

        fetchResult = Outcome.Ok(File("update.apk"))
        controller.download()
        assertEquals(1, installs)
        assertEquals(2, fetchTokens.size)
    }

    @Test
    fun `用户在系统的确认框里点了取消 - 回到有新版本，不算出错`() {
        installResult = { Outcome.Failed(UpdateFailure.CANCELLED) }
        controller.check()
        controller.download()
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
        assertEquals(1, clears)
    }

    @Test
    fun `下载到一半取消 - 下载停下，回到有新版本，文件删掉`() {
        var stopped: Boolean? = null
        duringFetch = { keepGoing, _ ->
            assertTrue(keepGoing())
            controller.cancel()
            stopped = !keepGoing()
        }
        fetchResult = Outcome.Failed(UpdateFailure.CANCELLED)
        controller.check()
        controller.download()
        assertEquals(true, stopped)
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
        assertEquals(0, installs)
        assertEquals(1, clears)
    }

    @Test
    fun `等系统确认的时候取消 - 安装被放弃，回到有新版本，文件删掉`() {
        val waiting = CompletableDeferred<Outcome<Unit>>()
        var abandoned = false
        installResult = {
            try {
                waiting.await()
            } finally {
                abandoned = true
            }
        }
        controller.check()
        controller.download()
        assertEquals(UpdateStatus.Installing(newer), controller.status.value)
        assertEquals(0, clears)

        controller.cancel()
        assertTrue(abandoned)
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
        assertEquals(1, clears)
        // 取消以后可以重新下载。
        installResult = { Outcome.Ok(Unit) }
        controller.download()
        assertEquals(UpdateStatus.UpToDate, controller.status.value)
    }

    @Test
    fun `没在下载也没在安装时点取消不起作用`() {
        controller.cancel()
        assertEquals(UpdateStatus.Idle, controller.status.value)
        controller.check()
        controller.cancel()
        assertEquals(UpdateStatus.Available(newer), controller.status.value)
        assertEquals(0, clears)
    }

    @Test
    fun `下载时读不到自己的安装信息 - 不下载`() {
        controller.check()
        installedFacts = null
        controller.download()
        assertEquals(UpdateStatus.Failed(UpdateFailure.UNREADABLE_APK, newer), controller.status.value)
        assertTrue(fetchTokens.isEmpty())
        assertNull(installs.takeIf { it > 0 })
        assertFalse(clears == 0)
    }
}
