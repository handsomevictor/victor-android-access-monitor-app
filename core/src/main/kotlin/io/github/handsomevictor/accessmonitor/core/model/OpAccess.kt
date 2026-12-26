package io.github.handsomevictor.accessmonitor.core.model

/** 系统对一个敏感操作（AppOps）设的模式。 */
enum class OpMode {
    ALLOWED,

    /** 拒绝，调用方拿到空数据，不报错。 */
    IGNORED,

    /** 拒绝，调用方收到异常。 */
    ERRORED,

    /** 没有单独设置，跟随权限的授予状态。 */
    DEFAULT,

    /** 只在 App 位于前台时允许。 */
    FOREGROUND,

    /** 系统返回了我们不认识的值。 */
    UNKNOWN,
}

/**
 * 一个 App 的一个敏感操作的最近情况（数据源 S3）。
 *
 * 操作名（如 `android:camera`）是所在 Map 的键，不放在这里。
 * 时间都是毫秒时间戳，null 表示系统没有记录。
 * 这里只算 App 自己发起的访问。经系统界面代办的访问（系统相机、系统选图器）
 * 记在系统组件名下，由读数据的那一层排除。
 */
data class OpAccess(
    val mode: OpMode,
    val lastAccessForeground: Long? = null,
    val lastAccessBackground: Long? = null,

    /** 最近一次被系统拒绝的时间。 */
    val lastReject: Long? = null,

    /** 最近一次访问持续了多久（比如录音的时长）。 */
    val lastDurationMs: Long? = null,

    /** 现在是否正在使用。 */
    val running: Boolean = false,
) {
    /** 最近一次访问的时间，不分前台后台。 */
    val lastAccess: Long?
        get() = when {
            lastAccessForeground == null -> lastAccessBackground
            lastAccessBackground == null -> lastAccessForeground
            else -> maxOf(lastAccessForeground, lastAccessBackground)
        }
}

/** 时间线上的一次访问是怎么知道的。 */
enum class OpEventSource {
    /** 系统的历史记录。 */
    HISTORY,

    /** 比较前后两次快照的"最近访问时间"推断出来的。两次快照之间的多次访问只能看到最后一次。 */
    SNAPSHOT,
}

/** 时间线上的一次访问。 */
data class OpEvent(
    val packageName: String,
    val op: String,
    val time: Long,
    val background: Boolean,
    val source: OpEventSource,
    val durationMs: Long? = null,
)
