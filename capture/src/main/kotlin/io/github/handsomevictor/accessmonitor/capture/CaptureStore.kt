package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 抓包要用的存储: 开始和结束一次会话，往里写合并好的行。正式的实现是 [RepositoryCaptureStore]。 */
interface CaptureStore {
    /** 开始一次会话，返回它的编号。 */
    suspend fun start(scope: CaptureScope): Long

    /** 写一批行（自上一批以来新增的量）。返回 false: 这次会话不在了或者已经结束，不用再写。 */
    suspend fun recordRows(sessionId: Long, rows: Collection<MergedFlow>): Boolean

    /** 结束一次会话。 */
    suspend fun end(sessionId: Long): Boolean

    /** 把一次会话整个去掉，连同它的记录。给没开始成的那一次用: 它什么都没记到，留着只会是一条空的记录。 */
    suspend fun discard(sessionId: Long): Boolean

    /** 给以前没来得及结束的会话收尾，返回收了几个。 */
    suspend fun closeUnfinished(): Int
}

/** 存进 App 的数据库。 */
class RepositoryCaptureStore(private val repository: CaptureRepository) : CaptureStore {
    override suspend fun start(scope: CaptureScope): Long = repository.start(scope)
    override suspend fun recordRows(sessionId: Long, rows: Collection<MergedFlow>): Boolean = repository.recordRows(sessionId, rows)
    override suspend fun end(sessionId: Long): Boolean = repository.end(sessionId)
    override suspend fun discard(sessionId: Long): Boolean = repository.delete(sessionId)
    override suspend fun closeUnfinished(): Int = repository.closeUnfinished()
}

/**
 * 会话的开始和"给上一次收尾"之间的先后。整个 App 只有一个。
 *
 * 抓包进行到一半时进程被系统结束掉，库里那次会话就没有结束时间。下次进程启动时要给它补上（[closeLeftovers]）。
 * 难处是"正在抓的那一次"也没有结束时间: 补的动作是进程启动时在后台做的，要是它排在用户新开始的一次抓包之后才轮到，
 * 会把正在抓的这一次也收尾掉，之后的记录就写不进去了。
 *
 * 所以两件事用同一把锁，并且记着"这个进程里开始过抓包没有": 开始过以后，[closeLeftovers] 什么都不做
 * （开始的那一刻已经顺带把以前没结束的都收尾了）。抓包的服务和 App 在同一个进程里，
 * 进程刚启动时一定没有抓包在跑，所以没开始过之前收尾是安全的。
 */
class CaptureSessions(private val store: CaptureStore) {

    private val mutex = Mutex()
    private var started = false

    /** 进程启动时调一次: 给以前没结束的会话收尾。这个进程里已经开始过抓包时什么都不做。返回收了几个。 */
    suspend fun closeLeftovers(): Int = mutex.withLock {
        if (started) 0 else store.closeUnfinished()
    }

    /** 开始一次会话。 */
    internal suspend fun begin(scope: CaptureScope): Long = mutex.withLock {
        started = true
        store.start(scope)
    }

    internal suspend fun recordRows(sessionId: Long, rows: Collection<MergedFlow>): Boolean = store.recordRows(sessionId, rows)

    internal suspend fun end(sessionId: Long): Boolean = store.end(sessionId)

    internal suspend fun discard(sessionId: Long): Boolean = store.discard(sessionId)
}

/** `Application` 实现它，把抓包的服务要用的东西交给它。 */
interface CaptureHost {
    val captureSessions: CaptureSessions

    /** 通知上的小图标（一个 drawable 资源）。 */
    val captureNotificationIcon: Int

    /** 点通知时打开哪个页面。不想让通知能点是 null。 */
    fun captureContentIntent(): android.app.PendingIntent?
}
