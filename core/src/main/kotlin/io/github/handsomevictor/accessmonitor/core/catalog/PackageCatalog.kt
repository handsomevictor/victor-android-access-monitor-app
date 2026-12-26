package io.github.handsomevictor.accessmonitor.core.catalog

/**
 * 已知的数据收集组件。
 *
 * 清单从空开始，只收我们自己有证据的包（见 docs/DATA_SOURCES.md）。
 * 没有证据的包不标成"数据收集组件"。
 */
data class KnownCollector(
    val packageName: String,

    /** 这个包是什么。 */
    val what: String,

    /** 依据: 厂商文档、包里声明的组件，或者实测到的行为。 */
    val evidence: String,
)

object PackageCatalog {

    /** 已知数据收集组件清单。现在是空的: 等真机数据出来后逐个人工确认再加。 */
    val KNOWN_COLLECTORS: Map<String, KnownCollector> = emptyMap()

    /**
     * 系统核心组件。它们命中规则时降为"信息"，避免刷屏（见 docs/SPEC.md 的"提示规则"）。
     *
     * 只收 Android 开源系统里的基础组件: 没有它们手机就不能正常工作，它们访问敏感数据是本职。
     * 厂商组件和 Google 服务不在这里。
     * 只有系统 App 才享受降级: 用户安装的 App 即使包名相同也不算。
     */
    val CORE_COMPONENTS: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.shell",
        "com.android.providers.contacts",
        "com.android.providers.telephony",
        "com.android.providers.calendar",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.android.providers.settings",
        "com.android.providers.downloads",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.location.fused",
        "com.android.bluetooth",
        "com.android.nfc",
        "com.android.networkstack",
        "com.android.networkstack.tethering",
        "com.android.mms.service",
        "com.android.keychain",
        "com.android.externalstorage",
    )

    /**
     * 应用商店。从这些来源安装的 App 不命中"安装来源不是应用商店"（规则 R17）。
     */
    val STORE_INSTALLERS: Set<String> = setOf(
        "com.android.vending", // Google Play
        "org.fdroid.fdroid", // F-Droid
        "app.grapheneos.apps", // GrapheneOS 的应用商店
        "app.accrescent.client", // Accrescent
        "com.aurora.store", // Aurora Store（Google Play 的第三方客户端）
    )

    /** 应用编号的起点。应用编号小于它的是系统自己的 UID（system、phone 等）。 */
    const val FIRST_APPLICATION_UID: Int = 10_000

    /** 每个用户空间占用的 UID 范围: UID = 用户编号 * 100000 + 应用编号。 */
    const val PER_USER_RANGE: Int = 100_000

    /** UID 里的应用编号（去掉用户空间的部分）。主用户的 UID 就等于应用编号。 */
    fun appId(uid: Int): Int = Math.floorMod(uid, PER_USER_RANGE)

    /** 这个 UID 是不是系统自己的（不管在哪个用户空间里）。 */
    fun isSystemUid(uid: Int): Boolean = appId(uid) < FIRST_APPLICATION_UID

    /** 系统共用 UID 的名字。 */
    const val SYSTEM_SHARED_UID: String = "android.uid.system"

    fun isCoreComponent(packageName: String, isSystem: Boolean): Boolean =
        isSystem && packageName in CORE_COMPONENTS
}
