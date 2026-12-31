package io.github.handsomevictor.accessmonitor.core.net

/** 连接走的是哪种传输协议。 */
enum class FlowProtocol { TCP, UDP }

/**
 * 抓包时看到的一条连接（或者一条连接在一段时间里新增的量）。
 *
 * [host] 要么是 null，要么是过了 [Hostnames.normalize] 的名字；是 null 时 [hostSource] 必须是 [HostSource.NONE]，
 * 反过来也一样。
 */
data class FlowSample(
    /** 所属 App 的 UID。查不到是 -1。 */
    val uid: Int,

    /** 所属 App 的包名。不知道是 null。 */
    val packageName: String?,
    val protocol: FlowProtocol,
    val remoteAddress: IpAddress,
    val remotePort: Int,
    val host: String?,
    val hostSource: HostSource,
    val bytesUp: Long,
    val bytesDown: Long,
    val firstSeen: Long,
    val lastSeen: Long,

    /**
     * 这份里有几条新连接。一条连接第一次报上来时是 1；
     * 同一条连接之后只是补报新增的字节数时是 0，这样次数不会重复算。
     */
    val connections: Int = 1,
) {
    init {
        require((host == null) == (hostSource == HostSource.NONE)) { "没有域名时来源必须是 NONE，有域名时不能是 NONE" }
        require(bytesUp >= 0 && bytesDown >= 0 && connections >= 0) { "字节数和次数不能是负数" }
        require(firstSeen <= lastSeen) { "开始时间不能晚于结束时间" }
    }
}

/** 合并以后的一行: 同一个 App、同一个目的、同一个域名的全部连接。 */
data class MergedFlow(
    val uid: Int,
    val packageName: String?,
    val protocol: FlowProtocol,
    val remoteAddress: IpAddress,
    val remotePort: Int,
    val host: String?,
    val hostSource: HostSource,
    val bytesUp: Long,
    val bytesDown: Long,
    val firstSeen: Long,
    val lastSeen: Long,

    /** 一共几条连接。 */
    val count: Long,
)

/**
 * 把一次抓包里的连接合并成行。
 *
 * 同一行的条件: UID、包名、协议、目的地址、目的端口、域名都一样。
 * 域名的来源不在条件里: 同一个域名，一条连接是从 SNI 知道的，另一条是从 DNS 推断的，合成一行，
 * 来源取更直接的那个（SNI 和 HTTP 的 Host 是连接自己说的，排在 DNS 的推断前面）。
 *
 * 字节数和次数相加（加到 Long 的上限为止，不会绕成负数），时间取最早的开始和最晚的结束。
 * 纯函数，结果和输入的顺序无关。
 */
object FlowMerge {

    private data class Key(
        val uid: Int,
        val packageName: String?,
        val protocol: FlowProtocol,
        val remoteAddress: IpAddress,
        val remotePort: Int,
        val host: String?,
    )

    /** 把 [samples] 合并成行。行按最早出现的时间排；时间一样时按 UID、包名、协议、地址、端口、域名排。 */
    fun merge(samples: Collection<FlowSample>): List<MergedFlow> {
        val rows = HashMap<Key, MergedFlow>()
        for (sample in samples) {
            val key = Key(sample.uid, sample.packageName, sample.protocol, sample.remoteAddress, sample.remotePort, sample.host)
            rows[key] = add(rows[key], sample)
        }
        return rows.values.sortedWith(ORDER)
    }

    /**
     * 把 [sample] 加到 [row] 上（[row] 是 null 时新开一行）。
     * 调用方保证两者是同一行的（合并条件见 [FlowMerge]）；这里不检查，按 [row] 的键走。
     * 边抓边记的时候用: 内存里留着每一行，每来一份就加上去。
     */
    fun add(row: MergedFlow?, sample: FlowSample): MergedFlow {
        if (row == null) {
            return MergedFlow(
                uid = sample.uid,
                packageName = sample.packageName,
                protocol = sample.protocol,
                remoteAddress = sample.remoteAddress,
                remotePort = sample.remotePort,
                host = sample.host,
                hostSource = sample.hostSource,
                bytesUp = sample.bytesUp,
                bytesDown = sample.bytesDown,
                firstSeen = sample.firstSeen,
                lastSeen = sample.lastSeen,
                count = sample.connections.toLong(),
            )
        }
        return row.copy(
            hostSource = stronger(row.hostSource, sample.hostSource),
            bytesUp = plus(row.bytesUp, sample.bytesUp),
            bytesDown = plus(row.bytesDown, sample.bytesDown),
            firstSeen = minOf(row.firstSeen, sample.firstSeen),
            lastSeen = maxOf(row.lastSeen, sample.lastSeen),
            count = plus(row.count, sample.connections.toLong()),
        )
    }

    /** 两个来源里更直接的那个: SNI、HTTP 的 Host、DNS、没有。 */
    fun stronger(a: HostSource, b: HostSource): HostSource = if (rank(a) <= rank(b)) a else b

    private fun rank(source: HostSource): Int = when (source) {
        HostSource.SNI -> 0
        HostSource.HTTP_HOST -> 1
        HostSource.DNS -> 2
        HostSource.NONE -> 3
    }

    /** 两个非负数相加，超过 Long 的上限时停在上限。 */
    private fun plus(a: Long, b: Long): Long {
        val sum = a + b
        return if (sum < 0) Long.MAX_VALUE else sum
    }

    private val ORDER: Comparator<MergedFlow> = compareBy<MergedFlow> { it.firstSeen }
        .thenBy { it.uid }
        .thenBy(nullsFirst<String>()) { it.packageName }
        .thenBy { it.protocol }
        .thenBy { it.remoteAddress.toString() }
        .thenBy { it.remotePort }
        .thenBy(nullsFirst<String>()) { it.host }
}
