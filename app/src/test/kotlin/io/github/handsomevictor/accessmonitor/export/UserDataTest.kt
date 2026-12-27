package io.github.handsomevictor.accessmonitor.export

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 导出和清除的结果怎么告诉界面: 只有真的写完才算成功，失败了不留半截文件。 */
@RunWith(AndroidJUnit4::class)
class UserDataTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 记下被打开、被丢弃了几次的位置。 */
    private class Target(private val stream: () -> OutputStream?) : ExportTarget {
        var opened = 0
        var discarded = 0

        override fun open(): OutputStream? {
            opened++
            return stream()
        }

        override fun discard() {
            discarded++
        }
    }

    /** 假的数据层: 打开流，写几个字节，报告写了 [rows] 行。 */
    private fun data(rows: Int = 7, clear: suspend () -> Unit = {}) = UserData(
        exportTo = { open ->
            val out = open() ?: throw IOException("cannot open")
            out.use { it.write("{}".toByteArray()) }
            rows
        },
        clearAll = clear,
        io = Dispatchers.Unconfined,
    )

    @Test
    fun `导出成功 - 说导出了几行；文件留着`() = runBlocking {
        val bytes = ByteArrayOutputStream()
        val target = Target { bytes }
        assertEquals(ExportResult.Done(7), data().export(target))
        assertEquals("{}", bytes.toString(Charsets.UTF_8.name()))
        assertEquals(1 to 0, target.opened to target.discarded)
    }

    @Test
    fun `打不开 - 说打不开，不说已导出；那个空文件删掉`() = runBlocking {
        val cases = listOf<() -> OutputStream?>(
            { null },
            { throw FileNotFoundException("gone") },
            { throw SecurityException("no access") },
        )
        for (open in cases) {
            val target = Target(open)
            assertEquals(ExportResult.Failed(ExportFailure.OPEN), data().export(target))
            assertEquals(1, target.discarded)
        }
    }

    @Test
    fun `写到一半失败、关的时候失败 - 说没写完；半截文件删掉`() = runBlocking {
        val failsOnWrite = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }
        val failsOnClose = object : ByteArrayOutputStream() {
            override fun close() = throw IOException("upload failed")
        }
        for (stream in listOf(failsOnWrite, failsOnClose)) {
            val target = Target { stream }
            assertEquals(ExportResult.Failed(ExportFailure.WRITE), data().export(target))
            assertEquals(1, target.discarded)
        }
    }

    @Test
    fun `数据库读不出来 - 说读不出来；文件删掉`() = runBlocking {
        val broken = UserData(exportTo = { open ->
            val _ = open()
            throw SQLiteException("corrupt")
        }, clearAll = {}, io = Dispatchers.Unconfined)
        val target = Target { ByteArrayOutputStream() }
        assertEquals(ExportResult.Failed(ExportFailure.READ), broken.export(target))
        assertEquals(1, target.discarded)
    }

    @Test
    fun `清除 - 成功是 true；数据库或文件出错是 false，不抛出来`() = runBlocking {
        var calls = 0
        assertEquals(true, data(clear = { calls++ }).clear())
        assertEquals(1, calls)
        assertEquals(false, data(clear = { throw SQLiteException("locked") }).clear())
        assertEquals(false, data(clear = { throw IOException("disk") }).clear())
    }

    @Test
    fun `默认的文件名 - 带应用的名字和日期`() {
        assertEquals("watchful-export-1999-01-31.json", UserData.fileName(LocalDate.of(1999, 1, 31)))
        assertEquals("watchful-export-1987-12-05.json", UserData.fileName(LocalDate.of(1987, 12, 5)))
        assertEquals("application/json", UserData.MIME_TYPE)
    }

    @Test
    fun `文件选择器给的位置 - 写进系统给的那个流；丢弃时那个位置不认也不抛异常`() {
        val uri = Uri.parse("content://com.example.documents/document/1")
        val bytes = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(uri, bytes)
        val target = DocumentTarget(context.contentResolver, uri)
        val out = target.open()
        assertNotNull(out)
        out!!.use { it.write("ok".toByteArray()) }
        assertEquals("ok", bytes.toString(Charsets.UTF_8.name()))
        // 这个位置背后没有能删文件的提供方: 删不掉就算了。
        target.discard()
    }
}
