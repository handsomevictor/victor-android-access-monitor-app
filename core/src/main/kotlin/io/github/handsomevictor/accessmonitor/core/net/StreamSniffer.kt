package io.github.handsomevictor.accessmonitor.core.net

/** 看了一条 TCP 流开头的字节以后的结论。 */
sealed interface Sniffed {
    /** 还看不出来，要更多字节。 */
    data object NeedMore : Sniffed

    /** 找到了域名。[host] 已经过 [Hostnames.normalize]（小写、合规矩）。 */
    data class Found(val host: String, val source: HostSource) : Sniffed

    /** 不是这个嗅探器认识的协议（或者开头像，但格式是坏的）。 */
    data object NotMatched : Sniffed

    /** 是这个协议，但里面没有域名（没有 SNI、没有 Host 头），或者写的不是一个合规矩的域名。 */
    data object NoHost : Sniffed

    /** 开头是这个协议，但到缓冲上限还没看完，放弃。 */
    data object TooLong : Sniffed
}

/**
 * 从一条 TCP 流（App 发出的方向）开头的字节里找域名。
 *
 * 字节可能分成任意多段到达，所以做成一段一段喂: 每来一段调一次 [feed]。
 * 结论只和收到的字节序列有关，和怎么分段无关。
 * 一旦有了结论（不是 [Sniffed.NeedMore]），之后再喂什么都返回同一个结论，不再看。
 *
 * 嗅探器只是旁观: 它自己留一份要用的字节，不持有调用方的数组，调用方照常转发，不用等它。
 * 每条连接一个实例；不是线程安全的。
 */
interface StreamSniffer {

    /** 现在的结论。 */
    val result: Sniffed

    /**
     * 喂一段字节（[buf] 里 [offset] 起的 [length] 个），返回现在的结论。
     * 任何内容都不抛异常。范围不在数组里时当作没喂。
     */
    fun feed(buf: ByteArray, offset: Int, length: Int): Sniffed
}

/**
 * 一条流的开头是 TLS 还是明文 HTTP，事先不知道，所以两个一起试:
 * 同一段字节同时喂给 [TlsSniSniffer] 和 [HttpHostSniffer]。
 *
 * 两种协议的第一个字节就不一样（TLS 是 0x16，HTTP 是字母），所以第一段之后最多只有一个还在看。
 * 两个都说不是，结论才是 [Sniffed.NotMatched]。
 */
class HostSniffer : StreamSniffer {

    private val tls = TlsSniSniffer()
    private val http = HttpHostSniffer()

    override var result: Sniffed = Sniffed.NeedMore
        private set

    override fun feed(buf: ByteArray, offset: Int, length: Int): Sniffed {
        if (result !== Sniffed.NeedMore) return result
        val fromTls = tls.feed(buf, offset, length)
        val fromHttp = http.feed(buf, offset, length)
        // TLS 那边只要没说"不是"，HTTP 那边就已经说了"不是"（或者一个字节都还没来，两边都在等）。
        result = if (fromTls === Sniffed.NotMatched) fromHttp else fromTls
        return result
    }
}
