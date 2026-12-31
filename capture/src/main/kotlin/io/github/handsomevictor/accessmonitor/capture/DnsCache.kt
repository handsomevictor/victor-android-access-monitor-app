package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.DnsParser
import io.github.handsomevictor.accessmonitor.core.net.Hostnames
import io.github.handsomevictor.accessmonitor.core.net.IpAddress

/** 一条流现在知道的归属 UID。还没查到、查不到都是 [FlowRecorder.UNKNOWN_UID]。 */
internal fun interface UidSource {
    fun currentUid(): Int
}

/**
 * 这次抓包里从域名查询的应答学到的"地址 → 域名"。
 *
 * 用处: 一条连接自己没说域名（不是 TLS 也不是明文 HTTP，或者是 UDP）时，看它连的地址是不是刚才
 * 某次域名查询的结果，是的话把那个域名记成"推断的"。
 *
 * 一个地址可以对应几个域名（几个网站共用一台服务器）。挑哪一个:
 * 1. 同一个 UID 自己查到过的，取最近的。
 * 2. 没有的话，取任何 UID 最近查到的: 系统会缓存查询结果，这个应用可能没有亲自查，用的是别的应用刚查过的。
 *
 * 推断出来的可能不对，所以记录里的来源是"由域名查询推断"，界面上照这个说。
 *
 * 只认 UDP 53 上的明文应答。加密的域名查询看不到，这张表里就没有，连接只能靠自己说的域名。
 *
 * 不管应答里的有效期: 应用拿到地址以后会一直用下去，过了有效期的地址照样有连接连过去。
 * 表有上限，满了丢掉最久没用到的地址。线程安全: 转发 UDP 的线程往里写，汇总记录的线程查。
 */
internal class DnsCache(
    private val maxAddresses: Int = MAX_ADDRESSES,
    private val maxNamesPerAddress: Int = MAX_NAMES_PER_ADDRESS,
) {
    private class Entry(val name: String, val asker: UidSource)

    // 按最近用到的顺序排，最久没用到的在最前面。每个地址下面最近学到的域名在最前面。
    private val entries = object : LinkedHashMap<IpAddress, ArrayList<Entry>>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<IpAddress, ArrayList<Entry>>): Boolean = size > maxAddresses
    }

    init {
        require(maxAddresses > 0 && maxNamesPerAddress > 0) { "上限必须大于 0" }
    }

    /** 现在记着几个地址。 */
    val size: Int get() = synchronized(entries) { entries.size }

    /**
     * 看一个域名查询的应答（UDP 的负载），把里面的"地址 → 查询的域名"记下来。[asker] 是发起查询的那条流。
     * 读不懂的、不是应答的、里面的名字不是一个合规矩的域名的，都不记。返回记了几个地址。
     */
    fun learn(payload: ByteArray, offset: Int, length: Int, asker: UidSource): Int {
        val message = DnsParser.parse(payload, offset, length) ?: return 0
        var learned = 0
        for (resolution in message.resolutions()) {
            val name = Hostnames.normalize(resolution.queryName) ?: continue
            put(resolution.address, name, asker)
            learned++
        }
        return learned
    }

    /** 直接记一条。测试和 [learn] 用。 */
    fun put(address: IpAddress, name: String, asker: UidSource) {
        synchronized(entries) {
            val names = entries.getOrPut(address) { ArrayList(1) }
            // 同一个域名、同一条流再来一次: 挪到最前面，不重复记。
            names.removeAll { it.name == name && it.asker === asker }
            names.add(0, Entry(name, asker))
            while (names.size > maxNamesPerAddress) names.removeAt(names.size - 1)
        }
    }

    /** [uid] 连到 [address] 的连接，推断出来的域名。没有是 null。规则见类说明。 */
    fun nameFor(address: IpAddress, uid: Int): String? {
        synchronized(entries) {
            val names = entries[address] ?: return null
            if (uid != FlowRecorder.UNKNOWN_UID) {
                names.firstOrNull { it.asker.currentUid() == uid }?.let { return it.name }
            }
            return names.firstOrNull()?.name
        }
    }

    private companion object {
        /** 一次抓包里见到的不同地址到不了这个数；每个地址几十个字节。 */
        const val MAX_ADDRESSES = 4096
        const val MAX_NAMES_PER_ADDRESS = 4
        const val INITIAL_CAPACITY = 64
        const val LOAD_FACTOR = 0.75f
    }
}
