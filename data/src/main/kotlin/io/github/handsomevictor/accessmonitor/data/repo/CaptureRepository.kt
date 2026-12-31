package io.github.handsomevictor.accessmonitor.data.repo

import io.github.handsomevictor.accessmonitor.core.net.CaptureAppSummary
import io.github.handsomevictor.accessmonitor.core.net.CaptureFlow
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.CaptureSession
import io.github.handsomevictor.accessmonitor.core.net.CaptureSummary
import io.github.handsomevictor.accessmonitor.core.net.FlowMerge
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.FlowSample
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.data.db.CaptureFlowEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureSessionEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 抓包记录的读写: 会话，和会话里的连接记录。
 *
 * - 读: 全部是 Flow，数据来自数据库，表一变就发新的结果。行转模型在 [dispatcher] 上做。
 * - 写: 都在 [dispatcher] 上，每一件事在一个数据库事务里做完。
 * - 同一时间最多一个没结束的会话（系统同一时间只允许一个 VPN）: 开始新的会话时，先把以前没结束的收尾。
 * - 存的只有"谁连了哪里、多少字节、什么时候"，没有任何负载内容。
 */
class CaptureRepository(
    private val db: MonitorDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val dao = db.captureDao()

    /** 全部会话，新的在前。读不懂的行跳过（见 [CaptureRows.session]）。 */
    val sessions: Flow<List<CaptureSession>> =
        dao.observeSessions().map { rows -> rows.mapNotNull(CaptureRows::session) }.flowOn(dispatcher)

    /** 一次会话。没有这个编号（或者被删掉了）时发出 null。 */
    fun session(sessionId: Long): Flow<CaptureSession?> =
        dao.observeSession(sessionId).map { row -> row?.let(CaptureRows::session) }.flowOn(dispatcher)

    /**
     * 一次会话的连接记录，先出现的在前。顺序和 [FlowMerge.merge] 给出的一样（[FlowMerge.ORDER]），
     * 所以同样的记录不管是分几批写进来的，读出来的顺序都一样。
     */
    fun flows(sessionId: Long): Flow<List<CaptureFlow>> =
        dao.observeFlowsOf(sessionId).map { rows -> rows.mapNotNull(CaptureRows::captureFlow).sortedWith(FLOW_ORDER) }.flowOn(dispatcher)

    /** 一个 App 在所有会话里的连接记录，最近连过的在前。详情页的"连接记录"用。 */
    fun flowsOf(packageName: String): Flow<List<CaptureFlow>> =
        dao.observeFlowsOfPackage(packageName).map { rows -> rows.mapNotNull(CaptureRows::captureFlow) }.flowOn(dispatcher)

    /**
     * 全部会话的连接记录，混在一起（每一条带着它是哪一次会话的）。读不懂的行跳过。
     * 会话列表要给每一次会话算概况（几个应用、几个域名、多少流量）时用: 一次查出来，不用每个会话各查一次。
     */
    val allFlows: Flow<List<CaptureFlow>> =
        dao.observeAllFlows().map { rows -> rows.mapNotNull(CaptureRows::captureFlow) }.flowOn(dispatcher)

    /** 一次会话按 App 的汇总: 每个 App 几行记录、几条连接、多少字节、几个不同的域名。流量多的在前。 */
    fun summary(sessionId: Long): Flow<List<CaptureAppSummary>> =
        dao.observeFlowsOf(sessionId).map { rows -> CaptureSummary.byApp(rows.mapNotNull(CaptureRows::flow)) }.flowOn(dispatcher)

    /**
     * 开始一次会话，返回它的编号。
     *
     * 以前留下的没结束的会话先收尾（和 [closeUnfinished] 一样）: 同一时间只会有一次抓包在跑，
     * 这时还没有结束时间的只可能是上一次没来得及收尾的。
     */
    suspend fun start(scope: CaptureScope): Long = withContext(dispatcher) {
        db.runInTransaction<Long> {
            closeUnfinishedInTransaction()
            dao.insertSession(CaptureSessionEntity(startedAt = clock(), endedAt = null, scope = CaptureScope.encode(scope)))
        }
    }

    /**
     * 结束一次会话: 写上结束时间（现在）。返回 true 是这次写上的；
     * 会话不存在、或者早就结束了，返回 false，原来的结束时间不改。
     *
     * 结束以后这次会话不再接受新的记录（见 [record]），所以最后一批记录要在这之前写。
     */
    suspend fun end(sessionId: Long): Boolean = withContext(dispatcher) {
        db.runInTransaction<Boolean> {
            val session = dao.session(sessionId) ?: return@runInTransaction false
            // 时钟被往回调过时，结束时间也不早于开始时间。
            dao.endSession(sessionId, maxOf(clock(), session.startedAt)) > 0
        }
    }

    /**
     * 给没有结束时间的会话收尾，返回收了几个。
     *
     * 抓包进行到一半时 App 被系统结束掉，会话就留在"没结束"上。这里把结束时间补成它最后一条记录的时间；
     * 一条记录都没有的补成开始时间。补上的时间不晚于它真正停下来的时间，不把没在抓的时间算进去。
     *
     * 只在确定没有抓包在跑的时候调（进程刚启动、还没开始新的会话）: 正在跑的会话也没有结束时间，会被一起收尾。
     */
    suspend fun closeUnfinished(): Int = withContext(dispatcher) {
        db.runInTransaction<Int> { closeUnfinishedInTransaction() }
    }

    private fun closeUnfinishedInTransaction(): Int {
        var closed = 0
        for (session in dao.unfinishedSessions()) {
            val last = dao.lastFlowTime(session.id) ?: session.startedAt
            closed += dao.endSession(session.id, maxOf(last, session.startedAt))
        }
        return closed
    }

    /**
     * 写入一批连接记录。每一份 [FlowSample] 是上一批之后**新增**的量，不是累计值（见 [FlowSample.connections]）。
     *
     * 在一个事务里和库里已有的同一行合并（规则是 [FlowMerge]），不会插出重复的行。
     * 所以怎么分批、分几次写，结果都和把全部记录一次合并一样。
     *
     * @return true 是写进去了。会话不存在（被删掉了、数据被全部清除了）或者已经结束时什么都不写，返回 false:
     *   调用的地方看到 false 就该停下来，不用再写了。
     */
    suspend fun record(sessionId: Long, samples: Collection<FlowSample>): Boolean = recordRows(sessionId, FlowMerge.merge(samples))

    /** 同 [record]，这一批已经在内存里合并成行了。批里有键一样的行也可以，会先合成一行。 */
    suspend fun recordRows(sessionId: Long, rows: Collection<MergedFlow>): Boolean = withContext(dispatcher) {
        val batch = FlowMerge.mergeRows(rows.map(CaptureRows::storable))
        db.runInTransaction<Boolean> {
            val session = dao.session(sessionId)
            if (session == null || session.endedAt != null) return@runInTransaction false
            val inserts = ArrayList<CaptureFlowEntity>()
            val updates = ArrayList<CaptureFlowEntity>()
            for (row in batch) {
                val added = CaptureRows.entity(sessionId, row)
                val existing = dao.flow(sessionId, added.uid, added.packageName, added.proto, added.dstIp, added.dstPort, added.host)
                if (existing == null) {
                    inserts += added
                } else {
                    // 已有的那一行读不懂时（正常不会出现）用新的盖掉: 它本来也显示不出来。
                    val stored = CaptureRows.flow(existing)
                    val combined = if (stored == null) row else FlowMerge.combine(stored, row)
                    updates += CaptureRows.entity(sessionId, combined).copy(id = existing.id)
                }
            }
            dao.insertFlows(inserts)
            dao.updateFlows(updates)
            true
        }
    }

    /** 删掉一次会话，连同它的连接记录。返回 false: 没有这个会话。正在进行的也可以删，之后它的记录写不进来（见 [record]）。 */
    suspend fun delete(sessionId: Long): Boolean = withContext(dispatcher) {
        db.runInTransaction<Boolean> {
            dao.deleteFlowsOf(sessionId)
            dao.deleteSession(sessionId) > 0
        }
    }

    private companion object {
        val FLOW_ORDER: Comparator<CaptureFlow> = Comparator { x, y -> FlowMerge.ORDER.compare(x.flow, y.flow) }
    }
}

/**
 * 抓包的行和模型互相转。
 *
 * 读不懂的行返回 null，调用的地方跳过，不让一行坏记录挡住整页。
 * 正常写进去的行都读得懂；这里防的是以后的版本存了这个版本不认识的值。
 */
internal object CaptureRows {

    fun session(row: CaptureSessionEntity): CaptureSession? {
        val scope = CaptureScope.decode(row.scope) ?: return null
        return CaptureSession(row.id, row.startedAt, row.endedAt, scope)
    }

    fun captureFlow(row: CaptureFlowEntity): CaptureFlow? = flow(row)?.let { CaptureFlow(row.id, row.sessionId, it) }

    fun flow(row: CaptureFlowEntity): MergedFlow? {
        val protocol = FlowProtocol.entries.firstOrNull { it.name == row.proto } ?: return null
        val source = HostSource.entries.firstOrNull { it.name == row.hostSource } ?: return null
        val address = IpAddress.parse(row.dstIp) ?: return null
        val host = row.host.ifEmpty { null }
        // MergedFlow 构造时会拒绝这些；这里先查，读不懂就跳过，不抛异常。
        if ((host == null) != (source == HostSource.NONE)) return null
        if (row.bytesUp < 0 || row.bytesDown < 0 || row.count < 0 || row.firstSeen > row.lastSeen) return null
        return MergedFlow(
            uid = row.uid,
            packageName = row.packageName.ifEmpty { null },
            protocol = protocol,
            remoteAddress = address,
            remotePort = row.dstPort,
            host = host,
            hostSource = source,
            bytesUp = row.bytesUp,
            bytesDown = row.bytesDown,
            firstSeen = row.firstSeen,
            lastSeen = row.lastSeen,
            count = row.count,
        )
    }

    /**
     * 空字符串的包名和域名当成"不知道"。库里"不知道"就是存成空字符串的，
     * 不先这样统一的话，空字符串和 null 在内存里算两行，写进库里却是同一行。
     */
    fun storable(flow: MergedFlow): MergedFlow {
        val named = if (flow.packageName?.isEmpty() == true) flow.copy(packageName = null) else flow
        return if (named.host?.isEmpty() == true) named.copy(host = null, hostSource = HostSource.NONE) else named
    }

    /** 一行新的记录（编号由数据库给）。不知道的包名和域名存成空字符串，见 [CaptureFlowEntity]。 */
    fun entity(sessionId: Long, flow: MergedFlow): CaptureFlowEntity = CaptureFlowEntity(
        sessionId = sessionId,
        uid = flow.uid,
        packageName = flow.packageName.orEmpty(),
        proto = flow.protocol.name,
        dstIp = flow.remoteAddress.toString(),
        dstPort = flow.remotePort,
        host = flow.host.orEmpty(),
        hostSource = flow.hostSource.name,
        bytesUp = flow.bytesUp,
        bytesDown = flow.bytesDown,
        firstSeen = flow.firstSeen,
        lastSeen = flow.lastSeen,
        count = flow.count,
    )
}
