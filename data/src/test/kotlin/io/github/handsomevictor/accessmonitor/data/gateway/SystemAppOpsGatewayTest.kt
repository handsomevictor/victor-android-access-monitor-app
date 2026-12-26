package io.github.handsomevictor.accessmonitor.data.gateway

import android.app.AppOpsManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Reading
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 长得和系统的 `PackageOps` 一样的测试替身: 方法名相同，网关用反射读它。 */
class FakePackageOps(val packageName: String, val uid: Int, val ops: List<Any?>)

/** 长得和系统的 `OpEntry` 一样的测试替身。 */
@Suppress("unused") // 这些方法只通过反射调用。
class FakeOpEntry(
    val opStr: String,
    val mode: Int,
    private val foreground: Long = -1,
    private val background: Long = -1,
    private val reject: Long = -1,
    private val duration: Long = -1,
    val isRunning: Boolean = false,
) {
    val flagsSeen = ArrayList<Int>()
    fun getLastAccessForegroundTime(flags: Int): Long = foreground.also { flagsSeen.add(flags) }
    fun getLastAccessBackgroundTime(flags: Int): Long = background.also { flagsSeen.add(flags) }
    fun getLastRejectTime(flags: Int): Long = reject.also { flagsSeen.add(flags) }
    fun getLastDuration(flags: Int): Long = duration.also { flagsSeen.add(flags) }
}

/** 少了方法的替身: 模拟系统换了写法。 */
class BrokenOpEntry(val opStr: String)

@RunWith(AndroidJUnit4::class)
class SystemAppOpsGatewayTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val camera = "android:camera"
    private val watched = setOf(camera, "android:record_audio")

    private fun gateway(granted: Boolean = true, userId: Int = 0, source: AppOpsSource) =
        SystemAppOpsGateway({ granted }, userId, source, watched)

    @Test
    fun `没有授权时不问系统，返回读不到`() {
        var asked = 0
        val result = gateway(granted = false, source = { asked++; emptyList() }).read()
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED), result)
        assertEquals(0, asked)
    }

    @Test
    fun `有授权时只要关心的操作，只留当前用户空间的，系统的 -1 换成没有`() {
        var asked: Set<String>? = null
        val source = AppOpsSource { ops ->
            asked = ops
            listOf(
                RawOp(10_001, "com.example.one", camera, mode = 0, lastAccessForeground = 5_000, lastAccessBackground = -1, lastReject = -1, lastDuration = 30, running = true),
                RawOp(1_010_001, "com.example.work", camera, mode = 0, lastAccessForeground = 6_000, lastAccessBackground = -1, lastReject = -1, lastDuration = -1, running = false),
                RawOp(10_001, "com.example.one", "android:vibrate", mode = 0, lastAccessForeground = 7_000, lastAccessBackground = -1, lastReject = -1, lastDuration = -1, running = false),
            )
        }
        assertEquals(
            Reading.Ok(mapOf("com.example.one" to mapOf(camera to OpAccess(OpMode.ALLOWED, lastAccessForeground = 5_000, lastDurationMs = 30, running = true)))),
            gateway(source = source).read(),
        )
        assertEquals(watched, asked)
        // 本 App 装在别的用户空间时（编号 10），只留那个空间的记录。
        assertEquals(
            Reading.Ok(mapOf("com.example.work" to mapOf(camera to OpAccess(OpMode.ALLOWED, lastAccessForeground = 6_000)))),
            gateway(userId = 10, source = source).read(),
        )
    }

    @Test
    fun `系统报错时返回读不到和原因`() {
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED, "SecurityException"), gateway(source = { throw SecurityException("com.example.secret") }).read())
        assertEquals(Reading.Unavailable(Reading.Reason.UNSUPPORTED, "UnsupportedOperationException"), gateway(source = { throw UnsupportedOperationException() }).read())
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "IllegalStateException"), gateway(source = { throw IllegalStateException() }).read())
    }

    @Test
    fun `反射 - 读出包名、UID、操作、模式、各个时间；标志传的是全部`() {
        val entry = FakeOpEntry(camera, mode = 1, foreground = 100, background = 200, reject = 300, duration = 40, isRunning = true)
        val asked = ArrayList<List<String>?>()
        val source = ReflectiveAppOpsSource { ops ->
            asked.add(ops?.toList())
            listOf(FakePackageOps("com.example.one", 10_001, listOf(entry, null, FakeOpEntry("android:record_audio", mode = 0))), null)
        }
        assertEquals(
            listOf(
                RawOp(10_001, "com.example.one", camera, mode = 1, lastAccessForeground = 100, lastAccessBackground = 200, lastReject = 300, lastDuration = 40, running = true),
                RawOp(10_001, "com.example.one", "android:record_audio", mode = 0, lastAccessForeground = -1, lastAccessBackground = -1, lastReject = -1, lastDuration = -1, running = false),
            ),
            source.read(watched),
        )
        assertEquals(listOf<List<String>?>(watched.toList()), asked)
        // 31 是系统的 OP_FLAGS_ALL。写成数字: 常量被改错时这里要能发现。
        assertEquals(listOf(31, 31, 31, 31), entry.flagsSeen)
    }

    @Test
    fun `反射 - 系统不认识某个操作名时改成要全部操作；系统返回 null 算没有记录`() {
        val asked = ArrayList<List<String>?>()
        val source = ReflectiveAppOpsSource { ops ->
            asked.add(ops?.toList())
            if (ops != null) throw IllegalArgumentException("Unknown operation string") else listOf(FakePackageOps("com.example.one", 10_001, listOf(FakeOpEntry(camera, 0))))
        }
        assertEquals(1, source.read(watched).size)
        assertEquals(listOf(watched.toList(), null), asked)
        assertEquals(emptyList<RawOp>(), ReflectiveAppOpsSource { null }.read(watched))
    }

    @Test
    fun `反射 - 系统换了写法时算不支持，不猜`() {
        val missingMethod = ReflectiveAppOpsSource { listOf(FakePackageOps("com.example.one", 10_001, listOf(BrokenOpEntry(camera)))) }
        assertEquals(Reading.Unavailable(Reading.Reason.UNSUPPORTED, "UnsupportedOperationException"), gateway(source = missingMethod).read())
        val wrongType = ReflectiveAppOpsSource { listOf("not a PackageOps") }
        assertEquals(Reading.Unavailable(Reading.Reason.UNSUPPORTED, "UnsupportedOperationException"), gateway(source = wrongType).read())
    }

    @Test
    fun `反射 - 对着模拟系统里真的 AppOpsManager 能调通`() {
        val appOps = shadowOf(context.getSystemService(AppOpsManager::class.java))
        appOps.setMode(AppOpsManager.OPSTR_CAMERA, 10_001, "com.example.one", AppOpsManager.MODE_IGNORED)
        val raw = ReflectiveAppOpsSource(context).read(setOf(AppOpsManager.OPSTR_CAMERA))
        val entry = raw.single { it.packageName == "com.example.one" }
        assertEquals(10_001, entry.uid)
        assertEquals(AppOpsManager.OPSTR_CAMERA, entry.op)
        assertEquals(AppOpsManager.MODE_IGNORED, entry.mode)
        // 模拟的系统给每条记录填了一个固定的访问时间，不代表真实系统的行为，所以这里不核对时间。
        // 时间的含义（-1 和 0 是"没有记录"）由 NormalizeTest 核对；真实系统上的数字由模拟器冒烟测试核对。
        assertEquals(false, entry.running)
    }

    @Test
    fun `关心的操作名在这个系统版本里都认识`() {
        // 认识的话，带名字查询不会走"要全部操作"那条退路。
        val asked = ArrayList<Boolean>()
        val real = ReflectiveAppOpsSource(context)
        val counting = ReflectiveAppOpsSource { ops ->
            asked.add(ops == null)
            real.read(ops.orEmpty().toSet()).let { emptyList<Any>() }
        }
        assertEquals(emptyList<RawOp>(), counting.read(io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog.WATCHED_OPS))
        assertEquals(listOf(false), asked)
    }
}
