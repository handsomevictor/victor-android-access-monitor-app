package io.github.handsomevictor.accessmonitor.core.net

/**
 * NAT 会话表: 记住每条被绕到本机代理的连接原来要去哪。
 *
 * 记号同 [NatRewriter]: App 的包是 `A:sp → R:dp`，改写后是 `R:sp → A:P`。
 * 表里记的是 `(协议族, sp, R) → dp` 和最后活动的时间。
 *
 * **为什么键里除了 sp 还有 R。** 只用 sp 不够: 系统给不同目的地址的连接可以分到同一个源端口
 * （临时端口紧张时会这样，App 自己绑定端口时也会）。那时两条连接会互相盖掉，代理会把一条连接接到
 * 另一条的目的地址上。把 R 放进键里没有额外的代价: 查表的两处手里都有 R——
 * 代理接受连接时，对端地址就是 R:sp；代理的回包目的地址就是 R:sp。
 *
 * **剩下分不开的一种。** 同一个 sp、同一个 R、不同的 dp: 改写后两条连接都是 `R:sp → A:P`，
 * 内核自己也分不开。这时 [record] 返回 [Recorded.CONFLICT]，已有的那条不动，调用方丢掉新的包。
 * 代理在连接关闭时调 [remove]，这个键就能马上再用。
 *
 * **协议。** 键里没有协议号: TCP 和 UDP 的端口互不相干，各用一张表（现在只有 TCP 走这张表）。
 *
 * **时间。** 由调用方传进来（单调递增的毫秒数），这里不读时钟。超过 [idleTimeoutMs] 没有活动的会话算过期:
 * 过期的查不到，也可以被同一个键的新连接顶掉，和有没有调过 [expire] 无关。[expire] 只是把它们占的位置腾出来。
 *
 * **满了。** 先回收过期的；还是满就拒绝新的（[Recorded.FULL]），不挤掉还活着的会话:
 * 悄悄弄断一条正在用的连接，比让一条新连接失败更糟。
 *
 * **线程。** 线程安全: 读写 VPN 网卡的线程记录和刷新，代理的线程查询和删除，两边会同时用。
 * 每个操作都很短，用一把锁就够了。查询不建对象。
 */
class NatTable(
    /** 最多同时记这么多条会话。 */
    val capacity: Int = DEFAULT_CAPACITY,

    /** 一条会话多久没有活动算过期。 */
    val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {

    /** [record] 的结果。 */
    enum class Recorded {
        /** 新记了一条。 */
        NEW,

        /** 已经有同一条（键和 dp 都一样），刷新了活动时间。 */
        REFRESHED,

        /** 同一个键已经记着另一个 dp，并且没过期。已有的不动；这个包不能转发。 */
        CONFLICT,

        /** 表满了，回收过期的以后还是满。这个包不能转发。 */
        FULL,
    }

    private class Key(var ipv6: Boolean, var port: Int, var high: Long, var low: Long) {
        override fun equals(other: Any?): Boolean =
            other is Key && ipv6 == other.ipv6 && port == other.port && high == other.high && low == other.low

        override fun hashCode(): Int {
            var hash = port * 31 + if (ipv6) 1 else 0
            hash = hash * 31 + (high xor (high ushr 32)).toInt()
            hash = hash * 31 + (low xor (low ushr 32)).toInt()
            return hash
        }
    }

    private class Session(var remotePort: Int, var lastActive: Long)

    private val lock = Any()
    private val sessions = HashMap<Key, Session>()

    // 查表用的键，反复改写着用，这样查询不建对象。它从不放进表里（放进去的是新建的），只在持有锁时用。
    private val probe = Key(false, 0, 0, 0)

    init {
        require(capacity > 0) { "容量必须大于 0" }
        require(idleTimeoutMs > 0) { "过期时间必须大于 0" }
    }

    /** 现在表里有几条（包括已经过期、还没回收的）。 */
    val size: Int get() = synchronized(lock) { sessions.size }

    /**
     * 记下一条连接: 远端地址 [remote]（4 个或 16 个字节）、源端口 [sourcePort]、远端端口 [remotePort]。
     * 已经有同一条时刷新活动时间。地址的长度不对、端口不在 0 到 65535 之间时不记，返回 null。
     */
    fun record(remote: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Recorded? {
        if (!isAddress(remote.size) || sourcePort !in PORTS || remotePort !in PORTS) return null
        return record(remote, 0, remote.size, sourcePort, remotePort, nowMs)
    }

    /**
     * 记下一个出方向的包（改写**之前**解析的）: sp 是它的源端口，R 是它的目的地址，dp 是它的目的端口。
     * [header] 不是 [PacketVerdict.OK] 时不记，返回 null。
     */
    fun recordOutbound(buf: ByteArray, header: PacketHeader, nowMs: Long): Recorded? {
        if (!usable(buf, header)) return null
        return record(buf, header.destinationAddressOffset, header.addressLength, header.sourcePort, header.destinationPort, nowMs)
    }

    /**
     * 查原来的远端端口 dp: [remote] 是远端地址 R，[sourcePort] 是 sp。
     * 代理接受连接时，对端的地址和端口正好就是这两个。
     * 没有记录、已经过期、地址的长度不对时返回 [NOT_FOUND]。[refresh] 为 true 时顺便刷新活动时间。
     */
    fun lookup(remote: ByteArray, sourcePort: Int, nowMs: Long, refresh: Boolean = false): Int {
        if (!isAddress(remote.size)) return NOT_FOUND
        return lookup(remote, 0, remote.size, sourcePort, nowMs, refresh)
    }

    /**
     * 查一个入方向的包（代理回给 App 的，改写**之前**解析的）: R 是它的目的地址，sp 是它的目的端口。
     * 查到时刷新活动时间。[header] 不是 [PacketVerdict.OK] 时返回 [NOT_FOUND]。
     */
    fun lookupInbound(buf: ByteArray, header: PacketHeader, nowMs: Long): Int {
        if (!usable(buf, header)) return NOT_FOUND
        return lookup(buf, header.destinationAddressOffset, header.addressLength, header.destinationPort, nowMs, refresh = true)
    }

    /** 删掉一条（连接关闭时）。参数同 [lookup]。返回原来有没有。 */
    fun remove(remote: ByteArray, sourcePort: Int): Boolean {
        if (!isAddress(remote.size)) return false
        synchronized(lock) {
            return sessions.remove(probe(remote, 0, remote.size, sourcePort)) != null
        }
    }

    /** 回收过期的会话，返回回收了几条。要整张表走一遍，隔一段时间调一次就够，不用每个包都调。 */
    fun expire(nowMs: Long): Int = synchronized(lock) { expireLocked(nowMs) }

    /** 清空（一次抓包结束时）。 */
    fun clear() {
        synchronized(lock) { sessions.clear() }
    }

    private fun record(address: ByteArray, at: Int, size: Int, sourcePort: Int, remotePort: Int, nowMs: Long): Recorded {
        synchronized(lock) {
            val key = probe(address, at, size, sourcePort)
            val existing = sessions[key]
            if (existing != null) {
                if (!expired(existing, nowMs)) {
                    if (existing.remotePort != remotePort) return Recorded.CONFLICT
                    existing.lastActive = maxOf(existing.lastActive, nowMs)
                    return Recorded.REFRESHED
                }
                // 过期的被同一个键的新连接顶掉。
                existing.remotePort = remotePort
                existing.lastActive = nowMs
                return Recorded.NEW
            }
            if (sessions.size >= capacity) {
                expireLocked(nowMs)
                if (sessions.size >= capacity) return Recorded.FULL
            }
            sessions[Key(key.ipv6, key.port, key.high, key.low)] = Session(remotePort, nowMs)
            return Recorded.NEW
        }
    }

    private fun lookup(address: ByteArray, at: Int, size: Int, sourcePort: Int, nowMs: Long, refresh: Boolean): Int {
        synchronized(lock) {
            val session = sessions[probe(address, at, size, sourcePort)]
            if (session == null || expired(session, nowMs)) return NOT_FOUND
            if (refresh) session.lastActive = maxOf(session.lastActive, nowMs)
            return session.remotePort
        }
    }

    private fun usable(buf: ByteArray, header: PacketHeader): Boolean =
        header.verdict == PacketVerdict.OK && inRange(buf, header.ipOffset, header.totalLength)

    private fun isAddress(size: Int): Boolean = size == IpAddress.IPV4_LENGTH || size == IpAddress.IPV6_LENGTH

    /**
     * 把查表用的键设成给定的地址和端口。地址按两个 64 位数存: IPv6 是前后各 8 个字节，
     * IPv4 是 0 和整个地址。只在持有锁时调。
     */
    private fun probe(address: ByteArray, at: Int, size: Int, port: Int): Key {
        val ipv6 = size == IpAddress.IPV6_LENGTH
        probe.ipv6 = ipv6
        probe.port = port
        probe.high = if (ipv6) (u32(address, at) shl 32) or u32(address, at + 4) else 0L
        probe.low = if (ipv6) (u32(address, at + 8) shl 32) or u32(address, at + 12) else u32(address, at)
        return probe
    }

    private fun expired(session: Session, nowMs: Long): Boolean {
        if (nowMs <= session.lastActive) return false
        val idle = nowMs - session.lastActive
        // 两个时间离得太远时减法会溢出成负数，那也是过期。
        return idle < 0 || idle > idleTimeoutMs
    }

    private fun expireLocked(nowMs: Long): Int {
        val before = sessions.size
        sessions.values.removeAll { expired(it, nowMs) }
        return before - sessions.size
    }

    companion object {
        /** [lookup] 没查到。 */
        const val NOT_FOUND: Int = -1

        /**
         * 默认容量。每条会话在代理那边占两个连接，同时开着几千条已经远超一台手机的正常用量；
         * 一条会话占几十个字节，这么多条不到 1 MB。
         */
        const val DEFAULT_CAPACITY: Int = 4096

        /**
         * 默认的过期时间: 2 小时 4 分钟，是 RFC 5382 对 NAT 保留已建立的 TCP 连接的最低要求。
         * 定得短的话，长时间不说话的连接（比如等推送的）会被掐断。
         * 正常关闭的连接由代理调 [remove] 删掉，不靠过期。
         */
        const val DEFAULT_IDLE_TIMEOUT_MS: Long = 124L * 60 * 1000

        private val PORTS = 0..0xFFFF
    }
}
