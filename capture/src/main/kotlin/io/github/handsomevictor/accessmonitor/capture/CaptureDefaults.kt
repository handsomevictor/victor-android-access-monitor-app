package io.github.handsomevictor.accessmonitor.capture

/**
 * 抓包会话的时长选项（见 docs/SPEC.md 的"抓包页"）。抓包本身还没实现。
 */
object CaptureDefaults {

    /** 可选的时长，单位分钟。[UNLIMITED] 表示不限时，由用户手动停止。 */
    val DURATION_OPTIONS_MINUTES: List<Int> = listOf(10, 30, 60, UNLIMITED)

    /** 默认时长: 30 分钟后自动停止。 */
    const val DEFAULT_DURATION_MINUTES: Int = 30

    /** 不限时。 */
    const val UNLIMITED: Int = 0
}
