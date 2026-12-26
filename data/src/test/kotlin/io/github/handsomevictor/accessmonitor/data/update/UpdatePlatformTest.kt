package io.github.handsomevictor.accessmonitor.data.update

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.update.ApkFacts
import io.github.handsomevictor.accessmonitor.core.update.Checksum
import io.github.handsomevictor.accessmonitor.core.update.HostNotAllowedException
import io.github.handsomevictor.accessmonitor.core.update.Outcome
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 更新里碰系统的三样: 发请求、读安装包、交给系统安装。用 Robolectric 模拟的系统来测。 */
@RunWith(AndroidJUnit4::class)
class UpdatePlatformTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val installer = context.packageManager.packageInstaller

    // ---- 发请求 ----

    @Test
    fun `白名单之外的地址在连接之前就被拒绝`() {
        val transport = UrlConnectionTransport()
        val urls = listOf(
            "https://evil.example/",
            "http://api.github.com/",
            "https://api.github.com:8443/",
            "https://api.github.com.evil.example/",
            "file:///data/x",
            "not a url",
        )
        for (url in urls) {
            val _ = assertThrows(url, HostNotAllowedException::class.java) { val _ = transport.get(url, emptyMap()) }
        }
    }

    // ---- 读安装包 ----

    private fun signed(packageName: String, versionCode: Long, certificate: ByteArray?): PackageInfo = PackageInfo().apply {
        this.packageName = packageName
        longVersionCode = versionCode
        if (certificate != null) {
            signingInfo = SigningInfo()
            shadowOf(signingInfo).setSignatures(arrayOf(Signature(certificate)))
        }
    }

    // Robolectric 模拟的系统不支持"读一个安装包文件"的新写法，所以这里测的是"系统给了信息以后怎么取"。
    // 读真的安装包文件要在模拟器或手机上验证。
    @Test
    fun `取出包名、版本和签名证书的 SHA-256`() {
        val certificate = byteArrayOf(1, 2, 3)
        val facts = ApkInspector.facts(signed("com.example.app", 302, certificate))
        assertEquals(ApkFacts("com.example.app", 302, setOf(Checksum.sha256Hex(certificate))), facts)
    }

    @Test
    fun `读不到证书时证书是空的，系统读不懂的文件返回 null`() {
        assertEquals(ApkFacts("com.example.app", 302, emptySet()), ApkInspector.facts(signed("com.example.app", 302, null)))
        val inspector = ApkInspector(context)
        assertNull(inspector.archive(File(context.cacheDir, "missing.apk")))
        assertNull(inspector.archive(File(context.cacheDir, "not-an-apk.apk").apply { writeText("x") }))
    }

    @Test
    fun `读得到现在装着的本 App`() {
        val own = signed(context.packageName, 301, byteArrayOf(9))
        shadowOf(context.packageManager).installPackage(own)
        assertEquals(ApkFacts(context.packageName, 301, setOf(Checksum.sha256Hex(byteArrayOf(9)))), ApkInspector(context).installed())
    }

    // ---- 系统的状态码 ----

    @Test
    fun `系统的状态码归类`() {
        assertEquals(InstallStep.NeedsConfirmation, InstallStep.of(PackageInstaller.STATUS_PENDING_USER_ACTION))
        assertEquals(InstallStep.Done(Outcome.Ok(Unit)), InstallStep.of(PackageInstaller.STATUS_SUCCESS))
        assertEquals(InstallStep.Done(Outcome.Failed(UpdateFailure.CANCELLED)), InstallStep.of(PackageInstaller.STATUS_FAILURE_ABORTED))
        val failures = listOf(
            PackageInstaller.STATUS_FAILURE,
            PackageInstaller.STATUS_FAILURE_BLOCKED,
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            PackageInstaller.STATUS_FAILURE_INVALID,
            PackageInstaller.STATUS_FAILURE_STORAGE,
            PackageInstaller.STATUS_FAILURE_TIMEOUT,
            999,
            -5,
        )
        for (status in failures) {
            assertEquals("$status", InstallStep.Done(Outcome.Failed(UpdateFailure.INSTALL_FAILED)), InstallStep.of(status))
        }
    }

    // ---- 交给系统安装 ----

    private val action = context.packageName + ".UPDATE_INSTALL_STATUS"
    private val app = context as Application

    private fun apk(): File = File(context.cacheDir, "update.apk").apply { writeBytes(ByteArray(5000) { it.toByte() }) }

    /** 在后台线程上开始安装（测试线程就是主线程，要留着收广播），等到它建好会话、注册好接收器。 */
    private fun start(file: File): Deferred<Outcome<Unit>> {
        val result = CoroutineScope(Dispatchers.IO).async { SystemUpdateInstaller(context).install(file) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!result.isCompleted && System.nanoTime() < deadline && !(listening() && installer.mySessions.isNotEmpty())) {
            Thread.sleep(10)
        }
        return result
    }

    private fun listening(): Boolean = shadowOf(app).registeredReceivers.any { it.intentFilter.hasAction(action) }

    /** 假装系统发来一次安装状态。和真的一样，只发给本 App。 */
    private fun systemSays(status: Int, confirm: Intent? = null) {
        val intent = Intent(action).setPackage(context.packageName).putExtra(PackageInstaller.EXTRA_STATUS, status)
        if (confirm != null) intent.putExtra(Intent.EXTRA_INTENT, confirm)
        context.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun await(result: Deferred<Outcome<Unit>>): Outcome<Unit> = runBlocking { withTimeout(10_000) { result.await() } }

    @Test
    fun `系统说装好了就返回成功`() {
        val result = start(apk())
        systemSays(PackageInstaller.STATUS_SUCCESS)
        assertEquals(Outcome.Ok(Unit), await(result))
    }

    @Test
    fun `系统说装不了就返回安装失败`() {
        val result = start(apk())
        systemSays(PackageInstaller.STATUS_FAILURE_INVALID)
        assertEquals(Outcome.Failed(UpdateFailure.INSTALL_FAILED), await(result))
    }

    @Test
    fun `系统要用户确认时打开系统给的确认页面，然后继续等结果`() {
        val result = start(apk())
        val confirm = Intent("com.example.CONFIRM_INSTALL")
        systemSays(PackageInstaller.STATUS_PENDING_USER_ACTION, confirm)
        val started = shadowOf(app).nextStartedActivity
        assertEquals("com.example.CONFIRM_INSTALL", started.action)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertFalse(result.isCompleted)
        // 用户在确认框里点了取消。
        systemSays(PackageInstaller.STATUS_FAILURE_ABORTED)
        assertEquals(Outcome.Failed(UpdateFailure.CANCELLED), await(result))
    }

    @Test
    fun `不带状态的广播不算结果，接着等`() {
        val result = start(apk())
        context.sendBroadcast(Intent(action).setPackage(context.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(result.isCompleted)
        systemSays(PackageInstaller.STATUS_SUCCESS)
        assertEquals(Outcome.Ok(Unit), await(result))
    }

    @Test
    fun `系统要用户确认却没给确认页面，算安装失败`() {
        val result = start(apk())
        systemSays(PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertEquals(Outcome.Failed(UpdateFailure.INSTALL_FAILED), await(result))
    }

    @Test
    fun `会话写明只装本 App`() {
        val result = start(apk())
        val info = installer.mySessions.single()
        assertEquals(context.packageName, info.appPackageName)
        runBlocking { result.cancelAndJoin() }
    }

    @Test
    fun `等结果的时候取消，会话被放弃，接收器也注销了`() {
        val result = start(apk())
        assertTrue(listening())
        runBlocking { result.cancelAndJoin() }
        assertTrue(installer.mySessions.isEmpty())
        assertFalse(listening())
    }

    @Test
    fun `有了结果以后接收器注销了`() {
        val result = start(apk())
        systemSays(PackageInstaller.STATUS_SUCCESS)
        val _ = await(result)
        assertFalse(listening())
    }

    @Test
    fun `文件不存在时返回安装失败，不留会话，不留接收器`() {
        val result = start(File(context.cacheDir, "nothing.apk"))
        assertEquals(Outcome.Failed(UpdateFailure.INSTALL_FAILED), await(result))
        assertTrue(installer.mySessions.isEmpty())
        assertFalse(listening())
    }
}
