package io.github.handsomevictor.accessmonitor.data.gateway

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.update.Checksum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 用 Robolectric 模拟的系统来测。真实系统上的行为由模拟器冒烟测试核对。 */
@RunWith(AndroidJUnit4::class)
class SystemPackageGatewayTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pm = shadowOf(context.packageManager)

    private fun install(
        name: String,
        uid: Int = 10_050,
        flags: Int = 0,
        version: Long = 3,
        lastUpdate: Long = 2_000,
        permissions: List<Pair<String, Boolean>> = emptyList(),
        signing: SigningInfo? = null,
        label: String = "Label of $name",
        sharedUser: String? = null,
    ) {
        val info = PackageInfo().apply {
            packageName = name
            longVersionCode = version
            versionName = "v$version"
            firstInstallTime = 1_000
            lastUpdateTime = lastUpdate
            @Suppress("DEPRECATION")
            sharedUserId = sharedUser
            requestedPermissions = permissions.map { it.first }.toTypedArray()
            requestedPermissionsFlags = permissions.map { if (it.second) PackageInfo.REQUESTED_PERMISSION_GRANTED else 0 }.toIntArray()
            signingInfo = signing
            applicationInfo = ApplicationInfo().apply {
                packageName = name
                this.uid = uid
                this.flags = flags
                targetSdkVersion = 35
                nonLocalizedLabel = label
            }
        }
        pm.installPackage(info)
    }

    /** Robolectric 里签名信息要通过它的模拟类来设。[history] 是密钥轮换的历史（含现在的签名者）。 */
    private fun signing(signers: List<Signature>, history: List<Signature>? = null): SigningInfo {
        val info = SigningInfo()
        shadowOf(info).setSignatures(signers.toTypedArray())
        if (history != null) shadowOf(info).setPastSigningCertificates(history.toTypedArray())
        return info
    }

    private fun definePermission(name: String, protection: Int) {
        @Suppress("DEPRECATION")
        pm.addPermissionInfo(PermissionInfo().apply { this.name = name; protectionLevel = protection })
    }

    private fun read(gateway: PackageGateway, known: Map<String, AppRecord> = emptyMap()) =
        (gateway.installedApps(known) as Reading.Ok).value.associateBy { it.packageName }

    @Test
    fun `基本信息 - 版本、UID、系统标志、时间、共用 UID`() {
        install("com.example.user", uid = 10_077, version = 12, lastUpdate = 5_000)
        install("com.example.system", uid = 1_000, flags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_PERSISTENT, sharedUser = "android.uid.system")
        val apps = read(SystemPackageGateway(context))

        val user = apps.getValue("com.example.user").app
        assertEquals(10_077, user.uid)
        assertEquals(12L, user.versionCode)
        assertEquals("v12", user.versionName)
        assertEquals("Label of com.example.user", user.label)
        assertEquals(false, user.isSystem)
        assertEquals(false, user.persistent)
        assertEquals(35, user.targetSdk)
        assertEquals(1_000L, user.firstInstall)
        assertEquals(5_000L, user.lastUpdate)
        assertEquals(null, user.sharedUserId)

        val system = apps.getValue("com.example.system").app
        assertEquals(true, system.isSystem)
        assertEquals(true, system.persistent)
        assertEquals("android.uid.system", system.sharedUserId)
        assertTrue(apps.values.all { it.specialAccess.isEmpty() })
    }

    @Test
    fun `权限 - 授予状态和保护级别，没人定义的权限算其他`() {
        definePermission("com.example.permission.NORMAL", PermissionInfo.PROTECTION_NORMAL)
        definePermission("com.example.permission.DANGEROUS", PermissionInfo.PROTECTION_DANGEROUS)
        definePermission("com.example.permission.SIGNATURE", PermissionInfo.PROTECTION_SIGNATURE or PermissionInfo.PROTECTION_FLAG_PRIVILEGED)
        definePermission("com.example.permission.INTERNAL", PermissionInfo.PROTECTION_INTERNAL)
        install(
            "com.example.user",
            permissions = listOf(
                "com.example.permission.NORMAL" to true,
                "com.example.permission.DANGEROUS" to false,
                "com.example.permission.SIGNATURE" to true,
                "com.example.permission.INTERNAL" to false,
                "com.example.permission.UNDEFINED" to false,
            ),
        )
        install("com.example.none")
        val apps = read(SystemPackageGateway(context))
        assertEquals(
            mapOf(
                "com.example.permission.NORMAL" to PermissionState(true, Protection.NORMAL),
                "com.example.permission.DANGEROUS" to PermissionState(false, Protection.DANGEROUS),
                "com.example.permission.SIGNATURE" to PermissionState(true, Protection.SIGNATURE),
                "com.example.permission.INTERNAL" to PermissionState(false, Protection.OTHER),
                "com.example.permission.UNDEFINED" to PermissionState(false, Protection.OTHER),
            ),
            apps.getValue("com.example.user").permissions,
        )
        assertEquals(emptyMap<String, PermissionState>(), apps.getValue("com.example.none").permissions)
    }

    @Test
    fun `签名 - 小写十六进制的 SHA-256；单个签名者带上轮换历史；没读到是空的`() {
        val old = Signature(byteArrayOf(1, 2, 3))
        val current = Signature(byteArrayOf(4, 5, 6))
        val second = Signature(byteArrayOf(7, 8, 9))
        install("com.example.rotated", signing = signing(listOf(current), history = listOf(old, current)))
        install("com.example.single", signing = signing(listOf(current)))
        install("com.example.multi", signing = signing(listOf(current, second)))
        install("com.example.unread", signing = null)
        val apps = read(SystemPackageGateway(context))

        fun digest(signature: Signature) = Checksum.sha256Hex(signature.toByteArray())
        assertEquals(setOf(digest(old), digest(current)), apps.getValue("com.example.rotated").app.signingSha256)
        assertEquals(setOf(digest(current)), apps.getValue("com.example.single").app.signingSha256)
        assertEquals(setOf(digest(current), digest(second)), apps.getValue("com.example.multi").app.signingSha256)
        assertEquals(emptySet<String>(), apps.getValue("com.example.unread").app.signingSha256)
        assertEquals("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81", digest(old))
        assertTrue(apps.values.flatMap { it.app.signingSha256 }.all { it.matches(Regex("[0-9a-f]{64}")) })
    }

    @Test
    fun `桌面图标和安装来源`() {
        install("com.example.launchable")
        install("com.example.hidden")
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activity = ActivityInfo().apply {
            packageName = "com.example.launchable"
            name = "com.example.launchable.Main"
            applicationInfo = ApplicationInfo().apply { packageName = "com.example.launchable" }
        }
        pm.addOrUpdateActivity(activity)
        pm.addIntentFilterForActivity(android.content.ComponentName(activity.packageName, activity.name), IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        assertEquals(1, context.packageManager.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0)).size)
        pm.setInstallSourceInfo("com.example.launchable", "com.example.store", "com.example.store")

        val apps = read(SystemPackageGateway(context))
        assertEquals(true, apps.getValue("com.example.launchable").app.hasLauncher)
        assertEquals(false, apps.getValue("com.example.hidden").app.hasLauncher)
        assertEquals("com.example.store", apps.getValue("com.example.launchable").app.installer)
        assertEquals(null, apps.getValue("com.example.hidden").app.installer)
    }

    @Test
    fun `版本和更新时间都没变时沿用已知的名称和安装来源，变了就重新读`() {
        install("com.example.same", version = 3, lastUpdate = 2_000, label = "New label")
        install("com.example.updated", version = 4, lastUpdate = 2_000, label = "New label")
        install("com.example.touched", version = 3, lastUpdate = 9_000, label = "New label")
        val gateway = SystemPackageGateway(context)
        val fresh = read(gateway)
        fun known(name: String) = fresh.getValue(name).app.copy(label = "Old label", installer = "com.example.oldstore", versionCode = 3, lastUpdate = 2_000)
        val names = listOf("com.example.same", "com.example.updated", "com.example.touched")

        val apps = read(gateway, names.associateWith(::known))
        assertEquals("Old label", apps.getValue("com.example.same").app.label)
        assertEquals("com.example.oldstore", apps.getValue("com.example.same").app.installer)
        assertEquals("New label", apps.getValue("com.example.updated").app.label)
        assertEquals(null, apps.getValue("com.example.updated").app.installer)
        assertEquals("New label", apps.getValue("com.example.touched").app.label)
        // 其余字段总是用系统现在给的值。
        assertEquals(4L, apps.getValue("com.example.updated").app.versionCode)
        assertEquals(9_000L, apps.getValue("com.example.touched").app.lastUpdate)
    }

    @Test
    fun `保护级别记下来重复用；有 App 新装或更新时重新查`() {
        definePermission("com.example.permission.CHANGING", PermissionInfo.PROTECTION_NORMAL)
        install("com.example.user", permissions = listOf("com.example.permission.CHANGING" to true))
        val gateway = SystemPackageGateway(context)
        val first = read(gateway)
        fun protection(apps: Map<String, io.github.handsomevictor.accessmonitor.core.model.AppState>) =
            apps.getValue("com.example.user").permissions.getValue("com.example.permission.CHANGING").protection
        assertEquals(Protection.NORMAL, protection(first))

        definePermission("com.example.permission.CHANGING", PermissionInfo.PROTECTION_DANGEROUS)
        val known = first.mapValues { it.value.app }
        assertEquals("没有 App 变化: 沿用记下来的", Protection.NORMAL, protection(read(gateway, known)))
        install("com.example.new")
        assertEquals("有新装的 App: 重新查", Protection.DANGEROUS, protection(read(gateway, known)))
    }

    @Test
    fun `系统接口出错时返回读不到和原因，不抛异常`() {
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "IllegalStateException"), readSafely<Int> { throw IllegalStateException("com.example.secret") })
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED, "SecurityException"), readSafely<Int> { throw SecurityException("com.example.secret") })
        assertEquals(Reading.Ok(5), readSafely { 5 })
    }
}
