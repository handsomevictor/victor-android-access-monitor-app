package io.github.handsomevictor.accessmonitor.core.model

/**
 * 一个已安装 App 的基本信息（数据源 S1）。
 *
 * 所有时间都是从 1970-01-01 UTC 起的毫秒数。
 */
data class AppRecord(
    val packageName: String,
    val uid: Int,
    val label: String,
    val versionCode: Long,
    val versionName: String?,
    val isSystem: Boolean,
    val hasLauncher: Boolean,

    /** 安装来源的包名。系统预装或查不到时是 null。 */
    val installer: String?,

    /** 签名证书的 SHA-256（十六进制小写）。一个 App 可以有多个签名者。 */
    val signingSha256: Set<String>,
    val targetSdk: Int,
    val firstInstall: Long,
    val lastUpdate: Long,

    /** 共用 UID 的名字（比如 `android.uid.system`）。没有时是 null。 */
    val sharedUserId: String? = null,

    /** 是否常驻（系统会一直保持它的进程）。 */
    val persistent: Boolean = false,
)

/**
 * 一个 App 在某一时刻的"状态": 基本信息、申请的权限、已启用的特殊权限。
 *
 * 快照比对（`diff` 包）比较的就是它。
 * 访问记录、流量、使用时长一直在变，不属于"状态"，不放在这里。
 *
 * 约定: 某个数据源这次没读到（没授权或出错）时，刷新流程要沿用上一次的值，
 * 不能当成"没有"。否则下一次读到时会被误报成"新启用"。
 */
data class AppState(
    val app: AppRecord,

    /** 键是权限名（如 `android.permission.CAMERA`）。 */
    val permissions: Map<String, PermissionState> = emptyMap(),

    /** 当前已启用的特殊权限。 */
    val specialAccess: Set<SpecialAccessType> = emptySet(),
) {
    val packageName: String get() = app.packageName
}

/**
 * 某一时刻手机上全部 App 的状态。
 *
 * @throws IllegalArgumentException 同一个包名出现了两次。
 */
data class Snapshot(
    val time: Long,
    val apps: List<AppState>,
) {
    init {
        val seen = HashSet<String>(apps.size * 2)
        for (app in apps) {
            require(seen.add(app.packageName)) { "快照里包名重复: ${app.packageName}" }
        }
    }

    /** 按包名查。 */
    fun byPackage(): Map<String, AppState> = apps.associateBy { it.packageName }
}
