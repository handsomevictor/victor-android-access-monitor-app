package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets

/** 规则用到的全部阈值。集中放在这里，方便测试和以后调整。 */
object RuleThresholds {

    /** R02、R12: 看最近多少天的流量。 */
    const val TRAFFIC_WINDOW_DAYS: Int = 7

    /** R03: 最近多久的后台访问算数。 */
    const val BACKGROUND_ACCESS_WINDOW: Long = 24 * TimeBuckets.HOUR

    /** R04: 签名变化在多少天内一直提示。 */
    const val SIGNATURE_CHANGE_WINDOW_DAYS: Int = 30

    /** R11: 新授予的危险权限在多少天内一直提示。 */
    const val NEW_GRANT_WINDOW_DAYS: Int = 7

    /** R12: 多少天没有前台使用才算"不用"。 */
    const val UNUSED_WINDOW_DAYS: Int = 30

    /** R12: 后台流量超过多少字节才提示。10 MB。 */
    const val BACKGROUND_TRAFFIC_BYTES: Long = 10_000_000L

    /** R13: 看最近多少天的剪贴板读取。 */
    const val CLIPBOARD_WINDOW_DAYS: Int = 7

    /** R20: 看最近多少天的短信发送。 */
    const val SMS_WINDOW_DAYS: Int = 7

    /**
     * R20: 可以发短信的默认应用。持有其中一种身份的 App 发短信是本职，不算。
     * 规则要知道一个 App 是不是其中之一，所以这两项这次都读到了才下结论。
     */
    val SMS_SENDING_DEFAULTS: List<SpecialAccessType> =
        listOf(SpecialAccessType.DEFAULT_SMS, SpecialAccessType.DEFAULT_DIALER)

    /** R21: 看最近多少天。 */
    const val REGULAR_UPLOAD_WINDOW_DAYS: Int = 7

    /**
     * R21: 这些天里至少有多少天在后台上传过，才算"有规律"。
     * 这个数和下面的字节数是照真实手机上的流量数据定的。
     */
    const val REGULAR_UPLOAD_MIN_DAYS: Int = 6

    /** R21: 一天里后台上传至少多少字节才算"上传过"。10 KB。 */
    const val REGULAR_UPLOAD_MIN_BYTES_PER_DAY: Long = 10_000L
}
