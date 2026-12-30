package io.github.handsomevictor.accessmonitor.core.time

import java.time.LocalDate

/**
 * 一个日子离"今天"有多远，决定界面上把它写成什么样。
 *
 * 越近的写得越短: 今天和昨天直接说"今天""昨天"，这一周里的说星期几，再早的才写日期；同一年的日期不写年份。
 */
enum class DayDistance {
    TODAY,
    YESTERDAY,

    /** 前天到 6 天前: 写星期几。 */
    THIS_WEEK,

    /** 更早，或者在今天之后（手机的时钟被改过），但和今天同一年: 写几月几日。 */
    THIS_YEAR,

    /** 不在今年: 写完整的日期。 */
    OTHER_YEAR;

    companion object {
        /**
         * 星期几最远用到几天前。7 天前和今天是同一个星期几，写出来分不清是今天还是上周，所以到 6 天前为止。
         */
        const val WEEKDAY_DAYS: Long = 6

        /**
         * @param day 要写的那一天。
         * @param today 今天。两个都是按手机的时区、从 1970-01-01 起的第几天。
         */
        fun of(day: Long, today: Long): DayDistance {
            // 两个数差得太远时相减会溢出。溢出的那些本来也不是"这一周"，按"很远"算。
            val ago = try {
                Math.subtractExact(today, day)
            } catch (_: ArithmeticException) {
                Long.MIN_VALUE
            }
            return when {
                ago == 0L -> TODAY
                ago == 1L -> YESTERDAY
                ago in 2..WEEKDAY_DAYS -> THIS_WEEK
                yearOf(day) == yearOf(today) -> THIS_YEAR
                else -> OTHER_YEAR
            }
        }

        /** 日历认得的天数范围。超出的按边界算，不抛异常。 */
        private val SAFE: LongRange = LocalDate.MIN.toEpochDay()..LocalDate.MAX.toEpochDay()

        private fun yearOf(day: Long): Int = LocalDate.ofEpochDay(day.coerceIn(SAFE)).year
    }
}
