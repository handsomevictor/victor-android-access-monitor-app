package io.github.handsomevictor.accessmonitor.core.net

/*
 * 抓包存下来的东西: 一次抓包（会话）、会话里的连接记录、按 App 的汇总。
 * 只有"谁连了哪里、多少字节、什么时候"，没有任何负载内容。
 */

/** 一次抓包抓哪些 App: 全部、只抓选中的，或者全部里去掉几个。 */
sealed interface CaptureScope {

    /** 全部 App。 */
    data object All : CaptureScope

    /** 只抓选中的这些 App（包名）。至少一个。 */
    data class Selected(val packages: Set<String>) : CaptureScope {
        init {
            require(packages.isNotEmpty()) { "至少选一个 App" }
            require(packages.all { storable(it) }) { "包名里不能有逗号、星号、空白，也不能是空的" }
        }
    }

    /** 全部 App，只有这些（包名）不抓。至少一个: 一个都不排除就是 [All]。 */
    data class AllExcept(val packages: Set<String>) : CaptureScope {
        init {
            require(packages.isNotEmpty()) { "至少排除一个 App" }
            require(packages.all { storable(it) }) { "包名里不能有逗号、星号、空白，也不能是空的" }
        }
    }

    companion object {
        /** [All] 存成的文字。包名里不会有星号，所以不会和包名的清单混淆。 */
        const val ALL_TEXT: String = "*"

        /**
         * [AllExcept] 存成的文字的开头。
         *
         * 用星号打头: 选中的清单里任何一项都不能有星号，所以以它开头的文字不可能是一份选中的清单，
         * 原来存下来的两种写法读出来不受影响。
         */
        const val EXCEPT_PREFIX: String = "*-"

        private const val SEPARATOR = ','

        /**
         * 存成一段文字: 全部 App 是 [ALL_TEXT]，选中的是排好序、用逗号连起来的包名，
         * "除了这些"是 [EXCEPT_PREFIX] 后面接排好序、用逗号连起来的包名。同一个范围只有一种写法。
         */
        fun encode(scope: CaptureScope): String = when (scope) {
            All -> ALL_TEXT
            is Selected -> scope.packages.sorted().joinToString(SEPARATOR.toString())
            is AllExcept -> EXCEPT_PREFIX + scope.packages.sorted().joinToString(SEPARATOR.toString())
        }

        /** 把 [encode] 写出来的文字读回来。读不懂的（空的、有空的一项、有不能出现的字符）返回 null，不抛异常。 */
        fun decode(text: String): CaptureScope? {
            if (text == ALL_TEXT) return All
            val except = text.startsWith(EXCEPT_PREFIX)
            val names = (if (except) text.substring(EXCEPT_PREFIX.length) else text).split(SEPARATOR)
            if (!names.all { storable(it) }) return null
            return if (except) AllExcept(names.toSet()) else Selected(names.toSet())
        }

        private fun storable(name: String): Boolean =
            name.isNotEmpty() && name.none { it == SEPARATOR || it == '*' || it.isWhitespace() }
    }
}

/** 一次抓包。 */
data class CaptureSession(
    val id: Long,
    val startedAt: Long,

    /** 什么时候结束的。还没结束时是 null。 */
    val endedAt: Long?,
    val scope: CaptureScope,
) {
    val finished: Boolean get() = endedAt != null
}

/** 存下来的一行连接记录: 哪一次抓包里的哪一行。 */
data class CaptureFlow(
    val id: Long,
    val sessionId: Long,
    val flow: MergedFlow,
)

/** 一次抓包里一个 App 的汇总。 */
data class CaptureAppSummary(
    /** 查不到是 -1。 */
    val uid: Int,

    /** 不知道是 null。 */
    val packageName: String?,

    /** 连接记录有几行（不同的目的和域名各算一行）。 */
    val rows: Int,

    /** 一共几条连接。 */
    val connections: Long,
    val bytesUp: Long,
    val bytesDown: Long,

    /** 连过几个不同的域名。只有 IP、不知道域名的不算。 */
    val hosts: Int,

    /** 连过几个不同的地址。 */
    val addresses: Int,
) {
    /** 收发合计，加到 Long 的上限为止。 */
    val bytes: Long get() = saturatingPlus(bytesUp, bytesDown)
}

/** 把一次抓包的连接记录按 App 汇总。纯函数，结果和输入的顺序无关。 */
object CaptureSummary {

    private data class Owner(val uid: Int, val packageName: String?)

    /**
     * 每个 App 一行（UID 和包名都一样才算同一个）。字节数和次数加到 Long 的上限为止。
     * 流量多的排前面；一样多时按包名排（不知道包名的排最后），再按 UID。
     */
    fun byApp(flows: Collection<MergedFlow>): List<CaptureAppSummary> =
        flows.groupBy { Owner(it.uid, it.packageName) }.map { (owner, rows) ->
            CaptureAppSummary(
                uid = owner.uid,
                packageName = owner.packageName,
                rows = rows.size,
                connections = rows.fold(0L) { sum, row -> saturatingPlus(sum, row.count) },
                bytesUp = rows.fold(0L) { sum, row -> saturatingPlus(sum, row.bytesUp) },
                bytesDown = rows.fold(0L) { sum, row -> saturatingPlus(sum, row.bytesDown) },
                hosts = rows.mapNotNullTo(HashSet()) { it.host }.size,
                addresses = rows.mapTo(HashSet()) { it.remoteAddress }.size,
            )
        }.sortedWith(ORDER)

    private val ORDER: Comparator<CaptureAppSummary> = compareByDescending<CaptureAppSummary> { it.bytes }
        .thenBy(nullsLast<String>()) { it.packageName }
        .thenBy { it.uid }
}
