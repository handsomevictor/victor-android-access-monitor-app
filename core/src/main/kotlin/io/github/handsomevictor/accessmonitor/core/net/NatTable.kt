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
 * 已有的那条在关闭中时不算冲突，见下面。
 *
 * **哪些包记，哪些包查。** [recordOutbound] 对什么包都会记一条，所以只给连接的第一个包用
 * （TCP 是 SYN 置位、ACK 没有的，见 [PacketHeader.isTcpOpening]）。同一条连接后面的出方向的包用 [lookupOutbound]:
 * 查不到就丢掉，不让一个零散的包凭空建出一条会话。
 *
 * **关闭。** 代理关掉一条连接时调 [close]（带远端端口的那个），不调 [remove]，并且**先关会话、再关 socket**:
 * socket 一关，这个键就可能被一条新连接用上（App 用同一个源端口再连同一个远端，新连接记成"重新打开"）。
 * 这时才去关会话，关掉的是新连接的。先关会话的话，新连接来的时候看到的是一条关闭中的会话，照下面的规则重新打开或者顶掉它。
 *
 * socket 关了以后连接并没有走完:
 * 内核还要把排着队的数据、FIN 和对它们的确认经过 VPN 网卡发出去，对端的回应也还会来。
 * 这些包照样要查表改写，这时就把会话删掉的话它们全都会被丢掉，两头的连接都收不了尾。
 * 一直不删也不行: 会话要等 [idleTimeoutMs] 才过期，连接开得勤的话表很快就满。
 * 所以关了的会话先标成"关闭中":
 * - 所有的查询照样查得到它，包照样改写。
 * - 它不再按 [idleTimeoutMs] 过期，改成从"关闭"和"最后一次活动"里晚的那个时刻算起，过了 [closeLingerMs] 过期。
 *   收尾的包每经过一个就重新算，所以这段时间只要比两个收尾的包之间的间隔长，不用盖住整个收尾的过程。
 * - 不管中间有多少活动，从关闭算起最多留 [closeLingerCapMs]（[closeLingerMs] 的 [CLOSE_LINGER_CAP_FACTOR] 倍）。
 *   没有这个上限的话，一个不停重传或者不停发包的对端能让一条已经关掉的连接一直占着位置。
 * - 正好到时间还不算过期，多 1 毫秒才算（和 [idleTimeoutMs] 一样）。过期以后和别的过期会话一样: 查不到，占的位置算空的。
 * - 同一个键、**另一个** dp 的新连接直接顶掉它（[Recorded.NEW]），不算冲突: 旧连接在代理那一头已经关了，
 *   剩下的只是收尾，不值得让新连接为它等上一段停留时间。顶掉以后，旧连接晚到的出方向的包 dp 对不上，
 *   [lookupOutbound] 查不到，不会被改写到新连接上。入方向分不出来: 两条连接在代理那一头是同一组地址和端口，
 *   旧连接晚到的回包会按新的 dp 改写，由 App 那一头的 TCP 按序号对不上的包处理。
 * - 同一个键、**同一个** dp 再记一次，它就重新打开（[Recorded.REFRESHED]，不再是关闭中）: App 可以用同一个源端口
 *   再连同一个远端的同一个端口（端口复用），键和 dp 都一样，就是这同一条记录。新连接要按 [idleTimeoutMs] 算，
 *   不能留在关闭中、过了停留时间就被掐断。
 *
 * **没人应的连接。** 一条会话记下以后，要等代理接受了这条连接，才有人负责关它。SYN 被丢掉的
 * （代理的等待队列满了、代理没在听这种地址）、App 发了 SYN 就不管了的，代理从头到尾不知道有这条连接，
 * 按 [idleTimeoutMs] 算的话它要白占两个小时的位置。所以"还没见过任何入方向的包"（[lookupInbound] 一次都没查到过它）的会话
 * 按短得多的 [unansweredTimeoutMs] 过期，从最后一次活动算起；重发的 SYN 是再记一次，会重新计时。
 * 见过一个入方向的包以后（代理那一头的内核应了 SYN），它就按 [idleTimeoutMs] 算，直到关闭。
 * 新记的、顶掉旧的、从关闭中重新打开的，都是一条新连接，都从"没见过"算起。
 * （重新打开以后，旧连接晚到的回包也会被当成新连接的回包。和上面"入方向分不出来"是同一件事，不处理。）
 *
 * **协议。** 键里没有协议号: TCP 和 UDP 的端口互不相干，各用一张表（现在只有 TCP 走这张表）。
 *
 * **时间。** 由调用方传进来（单调递增的毫秒数），这里不读时钟。没关的会话超过 [idleTimeoutMs] 没有活动算过期，
 * 关闭中的按上面的规则算。过期的查不到，也可以被同一个键的新连接顶掉，和有没有调过 [expire] 无关。
 * [expire] 只是把它们占的位置腾出来。
 *
 * **满了。** 先回收过期的；还是满就拒绝新的（[Recorded.FULL]），不挤掉还活着的会话（关闭中、还没过停留时间的也算活着）:
 * 悄悄弄断一条正在用的连接，比让一条新连接失败更糟。
 *
 * **线程。** 线程安全: 读写 VPN 网卡的线程记录和刷新，代理的线程查询和关闭，两边会同时用。
 * 每个操作都很短，用一把锁就够了。查询和关闭不建对象。
 */
class NatTable(
    /** 最多同时记这么多条会话。 */
    val capacity: Int = DEFAULT_CAPACITY,

    /** 一条没关的会话多久没有活动算过期。 */
    val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,

    /** 一条关闭中的会话，从关闭和最后一次活动里晚的那个时刻算起，再留多久。见类说明的"关闭"。 */
    val closeLingerMs: Long = DEFAULT_CLOSE_LINGER_MS,

    /**
     * 一条还没见过任何入方向的包的会话多久没有活动算过期。见类说明的"没人应的连接"。
     * 比 [idleTimeoutMs] 长时不起作用（按 [idleTimeoutMs] 算）。
     */
    val unansweredTimeoutMs: Long = DEFAULT_UNANSWERED_TIMEOUT_MS,
) {

    /** [record] 的结果。 */
    enum class Recorded {
        /** 新记了一条。原来没有；或者原来那条过期了；或者原来那条在关闭中、记的是另一个 dp（被顶掉了）。 */
        NEW,

        /** 已经有同一条（键和 dp 都一样），刷新了活动时间。原来在关闭中的话，现在重新打开了。 */
        REFRESHED,

        /** 同一个键已经记着另一个 dp，没过期，也不在关闭中。已有的不动；这个包不能转发。 */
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

    /**
     * [closing] 为 true 时 [closedAt] 才有意义: 关闭的时刻（不早于那时的 [lastActive]）。
     * [answered]: 这条连接见过入方向的包没有。
     */
    private class Session(var remotePort: Int, var lastActive: Long) {
        var closing: Boolean = false
        var closedAt: Long = 0
        var answered: Boolean = false
    }

    private val lock = Any()
    private val sessions = HashMap<Key, Session>()

    // 查表用的键，反复改写着用，这样查询不建对象。它从不放进表里（放进去的是新建的），只在持有锁时用。
    private val probe = Key(false, 0, 0, 0)

    init {
        require(capacity > 0) { "容量必须大于 0" }
        require(idleTimeoutMs > 0) { "过期时间必须大于 0" }
        require(closeLingerMs > 0) { "停留时间必须大于 0" }
        require(unansweredTimeoutMs > 0) { "没人应的连接的过期时间必须大于 0" }
    }

    /** 没见过入方向的包的会话实际按这么久过期: 两个过期时间里短的那个。 */
    private val unansweredLimitMs: Long = minOf(unansweredTimeoutMs, idleTimeoutMs)

    /**
     * 一条关闭中的会话从关闭算起最多留这么久，中间有多少活动都一样:
     * [closeLingerMs] 的 [CLOSE_LINGER_CAP_FACTOR] 倍（乘出来放不下时取最大的数）。
     */
    val closeLingerCapMs: Long =
        if (closeLingerMs > Long.MAX_VALUE / CLOSE_LINGER_CAP_FACTOR) Long.MAX_VALUE else closeLingerMs * CLOSE_LINGER_CAP_FACTOR

    /** 现在表里有几条（包括关闭中的，和已经过期、还没回收的）。 */
    val size: Int get() = synchronized(lock) { sessions.size }

    /**
     * 记下一条连接: 远端地址 [remote]（4 个或 16 个字节）、源端口 [sourcePort]、远端端口 [remotePort]。
     * 已经有同一条时刷新活动时间；已有的那条在关闭中时，见类说明的"关闭"。
     * 地址的长度不对、端口不在 0 到 65535 之间时不记，返回 null。
     */
    fun record(remote: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Recorded? {
        if (!isAddress(remote.size) || sourcePort !in PORTS || remotePort !in PORTS) return null
        return record(remote, 0, remote.size, sourcePort, remotePort, nowMs)
    }

    /**
     * 记下一个出方向的包（改写**之前**解析的）: sp 是它的源端口，R 是它的目的地址，dp 是它的目的端口。
     * [header] 不是 [PacketVerdict.OK] 时不记，返回 null。
     *
     * 只给连接的第一个包用: 这里不看包是不是开头的，什么包都会记一条。后面的包用 [lookupOutbound]。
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
        return lookup(remote, 0, remote.size, sourcePort, ANY_PORT, nowMs, refresh)
    }

    /**
     * 查一个出方向的包（App 发给远端的，改写**之前**解析的）属于哪条会话: sp 是它的源端口，R 是它的目的地址。
     * 返回记着的远端端口，它一定等于这个包的目的端口。
     *
     * 记着的端口和包的目的端口不一样时返回 [NOT_FOUND]，也不算活动: 那是同一个源端口发往同一个地址的
     * 另一条连接的包（比如被顶掉的旧连接晚到的包），按这条会话改写会把它送进别人的连接里。
     * 没有记录、已经过期、[header] 不是 [PacketVerdict.OK] 时也返回 [NOT_FOUND]。
     * [refresh] 为 true（默认）时，查到就刷新活动时间。
     */
    fun lookupOutbound(buf: ByteArray, header: PacketHeader, nowMs: Long, refresh: Boolean = true): Int {
        if (!usable(buf, header)) return NOT_FOUND
        return lookup(buf, header.destinationAddressOffset, header.addressLength, header.sourcePort, header.destinationPort, nowMs, refresh)
    }

    /**
     * 查一个入方向的包（代理回给 App 的，改写**之前**解析的）: R 是它的目的地址，sp 是它的目的端口。
     * 查到时刷新活动时间，并且记下这条会话见过入方向的包了（见类说明的"没人应的连接"）。
     * [header] 不是 [PacketVerdict.OK] 时返回 [NOT_FOUND]。
     */
    fun lookupInbound(buf: ByteArray, header: PacketHeader, nowMs: Long): Int {
        if (!usable(buf, header)) return NOT_FOUND
        return lookup(
            buf, header.destinationAddressOffset, header.addressLength, header.destinationPort, ANY_PORT, nowMs,
            refresh = true, answered = true,
        )
    }

    /**
     * 把一条会话标成关闭中（代理关掉这条连接时，在关 socket **之前**）: 远端地址 [remote]、源端口 [sourcePort]，
     * 并且记着的远端端口必须是 [remotePort]。之后它照样查得到，过了停留时间才过期；规则和原因见类说明的"关闭"。
     *
     * 为什么要核对远端端口: 代理手里的连接和表里的会话各过各的期。会话过期以后，同一个键可以被另一条连接占上
     * （同一个源端口、同一个远端地址、另一个远端端口）；原来那条连接的代理这时才来关，不核对的话关掉的是别人的会话。
     * 代理接受连接时查到的远端端口就是它自己那条连接的，关的时候带上它。
     *
     * 返回有没有这样一条还没过期的会话。已经在关闭中的再关一次也返回 true，但什么都不变:
     * 停留时间和上限还是从第一次关闭算起，不然反复调用就能让它一直留着。
     * 关闭本身不算活动；[nowMs] 比最后一次活动还早时，按最后一次活动的时刻算。
     * 地址的长度不对、端口不在 0 到 65535 之间时返回 false。
     */
    fun close(remote: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Boolean {
        if (!isAddress(remote.size) || remotePort !in PORTS) return false
        return close(remote, 0, remote.size, sourcePort, remotePort, nowMs)
    }

    /**
     * 同上，但**不核对远端端口**: 这个键上记着哪条连接就关哪条。
     * 只在调用方确定这个键上还是它自己那条连接时才能用；转发用的代理不用这个，用带远端端口的那个。
     */
    fun close(remote: ByteArray, sourcePort: Int, nowMs: Long): Boolean {
        if (!isAddress(remote.size)) return false
        return close(remote, 0, remote.size, sourcePort, ANY_PORT, nowMs)
    }

    /**
     * 按一个出方向的包（改写**之前**解析的）关闭它所属的会话，不用先把地址拷出来。哪个字段是什么同 [lookupOutbound]。
     * 记着的远端端口和包的目的端口不一样时不关，返回 false: 那是另一条连接的包。
     * [header] 不是 [PacketVerdict.OK] 时也返回 false。其余同 [close]。
     */
    fun closeOutbound(buf: ByteArray, header: PacketHeader, nowMs: Long): Boolean {
        if (!usable(buf, header)) return false
        return close(buf, header.destinationAddressOffset, header.addressLength, header.sourcePort, header.destinationPort, nowMs)
    }

    /**
     * 马上删掉一条，不留停留时间。参数同 [lookup]。返回原来有没有。
     *
     * 删掉以后这个键上的包立刻查不到，所以只在确定不会再有它的包要改写时用。
     * 连接正常关闭时不要调这个，调 [close]: 收尾的包还要经过这张表。
     */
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
                    if (existing.remotePort == remotePort) {
                        existing.lastActive = maxOf(existing.lastActive, nowMs)
                        if (existing.closing) {
                            // 关闭中的在这里重新打开。它是一条新连接，还没见过回包。
                            existing.closing = false
                            existing.answered = false
                        }
                        return Recorded.REFRESHED
                    }
                    if (!existing.closing) return Recorded.CONFLICT
                }
                // 过期的、关闭中的，被同一个键的新连接顶掉。
                existing.remotePort = remotePort
                existing.lastActive = nowMs
                existing.closing = false
                existing.answered = false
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

    /** [remotePort] 不是 [ANY_PORT] 时，记着的远端端口还必须等于它。[answered]: 查的是一个入方向的包。 */
    private fun lookup(
        address: ByteArray,
        at: Int,
        size: Int,
        sourcePort: Int,
        remotePort: Int,
        nowMs: Long,
        refresh: Boolean,
        answered: Boolean = false,
    ): Int {
        synchronized(lock) {
            val session = sessions[probe(address, at, size, sourcePort)]
            if (session == null || expired(session, nowMs)) return NOT_FOUND
            if (remotePort != ANY_PORT && session.remotePort != remotePort) return NOT_FOUND
            if (refresh) session.lastActive = maxOf(session.lastActive, nowMs)
            if (answered) session.answered = true
            return session.remotePort
        }
    }

    /** [remotePort] 不是 [ANY_PORT] 时，记着的远端端口还必须等于它。 */
    private fun close(address: ByteArray, at: Int, size: Int, sourcePort: Int, remotePort: Int, nowMs: Long): Boolean {
        synchronized(lock) {
            val session = sessions[probe(address, at, size, sourcePort)]
            if (session == null || expired(session, nowMs)) return false
            if (remotePort != ANY_PORT && session.remotePort != remotePort) return false
            if (!session.closing) {
                session.closing = true
                // 不早于最后活动: 这样上限不会在停留时间之前就到。
                session.closedAt = maxOf(session.lastActive, nowMs)
            }
            return true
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
        if (!session.closing) {
            return longerThan(session.lastActive, nowMs, if (session.answered) idleTimeoutMs else unansweredLimitMs)
        }
        return longerThan(maxOf(session.closedAt, session.lastActive), nowMs, closeLingerMs) ||
            longerThan(session.closedAt, nowMs, closeLingerCapMs)
    }

    /** 从 [sinceMs] 到 [nowMs] 是不是超过了 [limitMs]。时间往回走（[nowMs] 更早）不算超过。 */
    private fun longerThan(sinceMs: Long, nowMs: Long, limitMs: Long): Boolean {
        if (nowMs <= sinceMs) return false
        val elapsed = nowMs - sinceMs
        // 两个时间离得太远时减法会溢出成负数，那也是超过。
        return elapsed < 0 || elapsed > limitMs
    }

    private fun expireLocked(nowMs: Long): Int {
        val before = sessions.size
        sessions.values.removeAll { expired(it, nowMs) }
        return before - sessions.size
    }

    companion object {
        /** [lookup]、[lookupOutbound]、[lookupInbound] 没查到。 */
        const val NOT_FOUND: Int = -1

        /**
         * 默认容量。每条会话在代理那边占两个连接，同时开着几千条已经远超一台手机的正常用量；
         * 一条会话占几十个字节，这么多条不到 1 MB。
         */
        const val DEFAULT_CAPACITY: Int = 4096

        /**
         * 默认的过期时间: 2 小时 4 分钟，是 RFC 5382 对 NAT 保留已建立的 TCP 连接的最低要求。
         * 定得短的话，长时间不说话的连接（比如等推送的）会被掐断。
         * 正常关闭的连接由代理调 [close]，按停留时间过期，不用等这么久。
         */
        const val DEFAULT_IDLE_TIMEOUT_MS: Long = 124L * 60 * 1000

        /**
         * 默认的停留时间: 30 秒。收尾的包（排着队的数据、FIN、确认）一个接一个地来，每来一个就重新算，
         * 所以它要盖住的只是两个包之间最长的间隔，也就是丢包以后重传的等待。重传的等待每次加倍，
         * 30 秒够连着丢好几次；再长的话，关掉的连接白占位置的时间也跟着变长。
         */
        const val DEFAULT_CLOSE_LINGER_MS: Long = 30L * 1000

        /**
         * 默认的"没人应的连接"的过期时间: 75 秒，从最后一次活动算起。
         *
         * 正常情况下回包是本机代理那一头的内核应的 SYN，几毫秒就到，用不上这段时间。用得上的是 SYN 没人应的连接:
         * 系统会重发 SYN，间隔每次加倍（1、2、4、8、16、32 秒），最后一次重发以后再等 64 秒才放弃。
         * 每次重发都重新计时，所以要盖住的是其中最长的一段等待（64 秒），再留一点余量:
         * 这样只要 App 那一头还在等，晚到的回包就还查得到、改得回去。
         * 再长没有用处（App 那一头已经放弃了），只会让没人管的会话多占一会儿位置。
         */
        const val DEFAULT_UNANSWERED_TIMEOUT_MS: Long = 75L * 1000

        /**
         * 关闭中的会话最多留停留时间的这么多倍（从关闭算起）。默认是 2 分钟:
         * 够一次正常的收尾走完，又比 [DEFAULT_IDLE_TIMEOUT_MS] 短得多，关掉的连接占不满表。
         */
        const val CLOSE_LINGER_CAP_FACTOR: Int = 4

        /** 查询和关闭时"不核对远端端口"。端口都不是负数，不会和真的端口撞上。 */
        private const val ANY_PORT = -1

        private val PORTS = 0..0xFFFF
    }
}
