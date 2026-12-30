package io.github.handsomevictor.accessmonitor.core.format

enum class ByteUnit { B, KB, MB, GB, TB }

/**
 * 一个字节数格式化后的结果，比如 1.5 MB 是 `whole = 1, tenth = 5, unit = MB`。
 *
 * [tenth] 为 null 表示不显示小数（数值不小于 10，或者单位是字节）。
 * 界面按当前语言把它拼成文字（小数点的写法各语言不同）。
 */
data class ByteQuantity(val whole: Long, val tenth: Int?, val unit: ByteUnit) {
    override fun toString(): String = if (tenth == null) "$whole $unit" else "$whole.$tenth $unit"

    /**
     * 界面上用的写法: 数字和单位之间是不换行空格。
     * 地方窄、字体大的时候一行放不下，普通空格会让单位单独掉到下一行（"32"一行、"MB"一行）；这样两样总在同一行。
     */
    fun display(): String = toString().replace(' ', NO_BREAK_SPACE)

    private companion object {
        const val NO_BREAK_SPACE = '\u00A0'
    }
}

/**
 * 流量的格式化。
 *
 * 用 1000 进位（1 MB = 1,000,000 字节），和 Android 系统设置里显示流量的算法一致，
 * 这样用户在两边看到的数字对得上。
 */
object ByteFormat {

    private const val STEP = 1000L

    /** 小于它的数值显示一位小数（1.5 MB），不小于它的只显示整数（15 MB）。 */
    private const val DECIMAL_BELOW = 10L

    /**
     * 格式化 [bytes]。负数当成 0。
     *
     * 四舍五入后如果够得上下一个单位就进位，所以不会出现"1000 KB"。
     */
    fun format(bytes: Long): ByteQuantity {
        val value = bytes.coerceAtLeast(0)
        if (value < STEP) return ByteQuantity(value, null, ByteUnit.B)
        var unitSize = STEP
        var quantity = inUnit(value, unitSize, ByteUnit.KB)
        for (unit in LARGER_UNITS) {
            if (quantity.whole < STEP) break
            unitSize *= STEP
            quantity = inUnit(value, unitSize, unit)
        }
        return quantity
    }

    private val LARGER_UNITS = listOf(ByteUnit.MB, ByteUnit.GB, ByteUnit.TB)

    private fun inUnit(value: Long, unitSize: Long, unit: ByteUnit): ByteQuantity {
        // 先按一位小数四舍五入（以十分之一个单位为单位来算，避免浮点误差）。
        val tenthSize = unitSize / 10
        val tenths = value / tenthSize + if (value % tenthSize >= tenthSize - tenthSize / 2) 1 else 0
        if (tenths < DECIMAL_BELOW * 10) return ByteQuantity(tenths / 10, (tenths % 10).toInt(), unit)
        val whole = value / unitSize + if (value % unitSize >= unitSize - unitSize / 2) 1 else 0
        return ByteQuantity(whole, null, unit)
    }
}
