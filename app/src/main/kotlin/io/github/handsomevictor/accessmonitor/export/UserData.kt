package io.github.handsomevictor.accessmonitor.export

import android.content.ContentResolver
import android.database.SQLException
import android.net.Uri
import android.provider.DocumentsContract
import io.github.handsomevictor.accessmonitor.data.export.LocalData
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 用户选的导出位置。两个函数都要读写存储，只在后台线程调。 */
interface ExportTarget {

    /** 打开来写（原来有内容就清掉）。打不开时返回 null，或者抛 `IOException`、`SecurityException`。 */
    fun open(): OutputStream?

    /** 导出失败以后: 把那个没写完的文件删掉。删不掉就算了，不抛异常。 */
    fun discard()
}

/** 导出为什么没成功。界面把它写成一句人话。 */
enum class ExportFailure {
    /** 用户选的位置打不开。 */
    OPEN,

    /** 开始写了，没写完（空间满了、那个位置中途用不了）。 */
    WRITE,

    /** 自己的数据库读不出来。 */
    READ,
}

sealed interface ExportResult {
    /** 写完了，并且关上了。[rows] 是一共导出了几行记录。 */
    data class Done(val rows: Int) : ExportResult

    data class Failed(val reason: ExportFailure) : ExportResult
}

/**
 * 系统的文件选择器（Storage Access Framework）给的位置。
 *
 * 只靠用户这一次选择给的授权读写这一个文件: 不申请任何存储权限，也碰不到别的文件。
 */
class DocumentTarget(private val resolver: ContentResolver, private val uri: Uri) : ExportTarget {

    // "wt": 写，并且先清空。用户选了一个已有的文件来覆盖时，旧内容比新内容长也不会留下尾巴。
    override fun open(): OutputStream? = resolver.openOutputStream(uri, "wt")

    override fun discard() {
        try {
            val _ = DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: FileNotFoundException) {
            // 已经不在了。
        } catch (_: SecurityException) {
            // 那个位置不让删。
        } catch (_: UnsupportedOperationException) {
            // 那个位置不支持删除。
        } catch (_: IllegalArgumentException) {
            // 那个位置认不出这个文件了。
        }
    }
}

/**
 * 设置页上"导出数据"和"清除所有数据"背后的两件事。把数据层抛出来的异常变成界面能说清楚的结果:
 * 只有真的写完并关上才算成功。
 */
class UserData(
    /** 把全部数据写进给它的那个流里，返回写了几行。失败时抛异常。 */
    private val exportTo: suspend (open: () -> OutputStream?) -> Int,
    /** 清除全部监控数据。失败时抛异常。 */
    private val clearAll: suspend () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(local: LocalData) : this(exportTo = { open -> local.export(open).rows }, clearAll = local::clear)

    suspend fun export(target: ExportTarget): ExportResult {
        val opened = AtomicBoolean(false)
        val result = try {
            ExportResult.Done(exportTo { target.open()?.also { opened.set(true) } })
        } catch (_: IOException) {
            ExportResult.Failed(if (opened.get()) ExportFailure.WRITE else ExportFailure.OPEN)
        } catch (_: SecurityException) {
            ExportResult.Failed(ExportFailure.OPEN)
        } catch (_: SQLException) {
            ExportResult.Failed(ExportFailure.READ)
        }
        // 没成功: 不留一个看起来像导出结果的半截文件。
        if (result is ExportResult.Failed) withContext(io) { target.discard() }
        return result
    }

    /** 清除全部监控数据。返回成没成功；不成功时数据库没有被改（清除是一个事务）。 */
    suspend fun clear(): Boolean = try {
        clearAll()
        true
    } catch (_: SQLException) {
        false
    } catch (_: IOException) {
        false
    }

    companion object {
        /** 导出文件的类型。 */
        const val MIME_TYPE: String = "application/json"

        /** 文件选择器里默认填的文件名: 带 App 的名字和日期，比如 `watchful-export-<年-月-日>.json`。 */
        fun fileName(date: LocalDate): String = "watchful-export-${DateTimeFormatter.ISO_LOCAL_DATE.format(date)}.json"
    }
}
