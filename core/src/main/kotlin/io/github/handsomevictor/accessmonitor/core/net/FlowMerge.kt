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

/**
 * 合并以后的一行: 同一个 App、同一个目的、同一个域名的全部连接。
 *
 * 和 [FlowSample] 守同样的规矩: 没有域名时来源是 [HostSource.NONE]，反过来也一样；数量不是负数；开始不晚于结束。
 * 存进数据库和从数据库读出来的都是这种行，所以构造时就查，不合规矩的行进不了库。
 */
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
) {
    init {
        require((host == null) == (hostSource == HostSource.NONE)) { "没有域名时来源必须是 NONE，有域名时不能是 NONE" }
        require(bytesUp >= 0 && bytesDown >= 0 && count >= 0) { "字节数和次数不能是负数" }
        require(firstSeen <= lastSeen) { "开始时间不能晚于结束时间" }
    }
}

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
            bytesUp = saturatingPlus(row.bytesUp, sample.bytesUp),
            bytesDown = saturatingPlus(row.bytesDown, sample.bytesDown),
            firstSeen = minOf(row.firstSeen, sample.firstSeen),
            lastSeen = maxOf(row.lastSeen, sample.lastSeen),
            count = saturatingPlus(row.count, sample.connections.toLong()),
        )
    }

    /**
     * 把已经合并过的行再合并一次: 键一样的合成一行，规则和 [merge] 一样，排序也一样。
     *
     * 分几批合并、再把各批的结果合起来，和一次合并全部是同一个结果:
     * `mergeRows(merge(a) + merge(b)) == merge(a + b)`。分批写进数据库靠的就是这一条。
     */
    fun mergeRows(rows: Collection<MergedFlow>): List<MergedFlow> {
        val merged = HashMap<Key, MergedFlow>()
        for (row in rows) {
            val key = Key(row.uid, row.packageName, row.protocol, row.remoteAddress, row.remotePort, row.host)
            val existing = merged[key]
            merged[key] = if (existing == null) row else combine(existing, row)
        }
        return merged.values.sortedWith(ORDER)
    }

    /**
     * 把同一行的两份合成一份: 字节数和次数相加（加到上限为止），时间取最早和最晚，来源取更直接的。
     * 调用方保证两者的键一样（合并条件见 [FlowMerge]）；这里不检查，键按 [row] 的走。
     * 把新的一批加到数据库里已有的那一行上时用。
     */
    fun combine(row: MergedFlow, other: MergedFlow): MergedFlow = row.copy(
        hostSource = stronger(row.hostSource, other.hostSource),
        bytesUp = saturatingPlus(row.bytesUp, other.bytesUp),
        bytesDown = saturatingPlus(row.bytesDown, other.bytesDown),
        firstSeen = minOf(row.firstSeen, other.firstSeen),
        lastSeen = maxOf(row.lastSeen, other.lastSeen),
        count = saturatingPlus(row.count, other.count),
    )

    /** 两个来源里更直接的那个: SNI、HTTP 的 Host、DNS、没有。 */
    fun stronger(a: HostSource, b: HostSource): HostSource = if (rank(a) <= rank(b)) a else b

    private fun rank(source: HostSource): Int = when (source) {
        HostSource.SNI -> 0
        HostSource.HTTP_HOST -> 1
        HostSource.DNS -> 2
        HostSource.NONE -> 3
    }

    /** [merge] 给出的行的顺序: 最早出现的时间，然后 UID、包名、协议、地址、端口、域名。键不同的两行不会排成一样。 */
    val ORDER: Comparator<MergedFlow> = compareBy<MergedFlow> { it.firstSeen }
        .thenBy { it.uid }
        .thenBy(nullsFirst<String>()) { it.packageName }
        .thenBy { it.protocol }
        .thenBy { it.remoteAddress.toString() }
        .thenBy { it.remotePort }
        .thenBy(nullsFirst<String>()) { it.host }
}

/** 两个非负数相加，超过 Long 的上限时停在上限。 */
internal fun saturatingPlus(a: Long, b: Long): Long {
    val sum = a + b
    return if (sum < 0) Long.MAX_VALUE else sum
}
