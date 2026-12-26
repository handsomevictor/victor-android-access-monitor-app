package io.github.handsomevictor.accessmonitor.data.gateway

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.Reading
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/** 向系统要访问记录，原样的数字。单独拆出来，是为了让网关的判断逻辑能在电脑上测。 */
internal fun interface AppOpsSource {
    fun read(ops: Set<String>): List<RawOp>
}

/**
 * S3 的真实实现（方案 A）: 读每个 App 对敏感数据的最近访问情况。只读。
 *
 * 需要用 ADB 授予一次 `GET_APP_OPS_STATS`。
 * 没有授权时系统**不报错**，只悄悄返回本 App 自己的记录。所以必须先检查授权，没授权就不问系统。
 */
class SystemAppOpsGateway internal constructor(
    private val granted: () -> Boolean,
    private val userId: Int,
    private val source: AppOpsSource,
    private val watched: Set<String> = OpCatalog.WATCHED_OPS,
) : AppOpsGateway {

    constructor(context: Context) : this(
        granted = { appOpsStatsGranted(context.applicationContext) },
        userId = Normalize.userOf(Process.myUid()),
        source = ReflectiveAppOpsSource(context.applicationContext),
    )

    override fun read(): Reading<Map<String, Map<String, OpAccess>>> {
        if (!granted()) return Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        return readSafely { Normalize.ops(source.read(watched), userId, watched) }
    }
}

/**
 * 用反射调 `AppOpsManager.getPackagesForOps(String[])`，再用反射读返回的对象。
 *
 * 这个接口和它返回的两个类（`PackageOps`、`OpEntry`）不在公开的 SDK 里，但系统允许 App 用普通反射调
 * （在模拟器和真实手机上都验证过），不绕过任何系统限制。只读，不调任何会改模式的接口。
 *
 * [query]: 传操作名的数组，返回系统给的列表。传 null 表示"所有操作"。
 */
internal class ReflectiveAppOpsSource(private val query: (Array<String>?) -> List<*>?) : AppOpsSource {

    constructor(context: Context) : this(systemQuery(context))

    override fun read(ops: Set<String>): List<RawOp> {
        val list = try {
            query(ops.toTypedArray())
        } catch (_: IllegalArgumentException) {
            // 这个系统版本不认识其中某个操作名。改成要全部操作，由调用方按名字筛。
            query(null)
        }
        return try {
            parse(list.orEmpty())
        } catch (e: ReflectiveOperationException) {
            // 系统换了这两个类的写法。按"不支持"处理，不猜。
            throw UnsupportedOperationException(e.javaClass.simpleName)
        } catch (e: ClassCastException) {
            throw UnsupportedOperationException(e.javaClass.simpleName)
        }
    }

    private fun parse(list: List<*>): List<RawOp> {
        val result = ArrayList<RawOp>()
        var packageReader: PackageReader? = null
        var entryReader: EntryReader? = null
        for (packageOps in list) {
            if (packageOps == null) continue
            val packages = packageReader?.takeIf { it.type == packageOps.javaClass } ?: PackageReader(packageOps.javaClass).also { packageReader = it }
            val packageName = packages.packageName.invoke(packageOps) as String
            val uid = packages.uid.invoke(packageOps) as Int
            for (entry in packages.ops.invoke(packageOps) as List<*>) {
                if (entry == null) continue
                val entries = entryReader?.takeIf { it.type == entry.javaClass } ?: EntryReader(entry.javaClass).also { entryReader = it }
                result.add(
                    RawOp(
                        uid = uid,
                        packageName = packageName,
                        op = entries.opStr.invoke(entry) as String,
                        mode = entries.mode.invoke(entry) as Int,
                        lastAccessForeground = entries.lastAccessForeground.invoke(entry, OP_FLAGS_ALL) as Long,
                        lastAccessBackground = entries.lastAccessBackground.invoke(entry, OP_FLAGS_ALL) as Long,
                        lastReject = entries.lastReject.invoke(entry, OP_FLAGS_ALL) as Long,
                        lastDuration = entries.lastDuration.invoke(entry, OP_FLAGS_ALL) as Long,
                        running = entries.running.invoke(entry) as Boolean,
                    ),
                )
            }
        }
        return result
    }

    /** `PackageOps` 的三个读取方法。找一次，重复用。 */
    private class PackageReader(val type: Class<*>) {
        val packageName: Method = type.getMethod("getPackageName")
        val uid: Method = type.getMethod("getUid")
        val ops: Method = type.getMethod("getOps")
    }

    /** `OpEntry` 的读取方法。带一个 int 参数的那几个，参数是"算哪几类访问"的标志。 */
    private class EntryReader(val type: Class<*>) {
        private val int: Class<*> = Int::class.javaPrimitiveType!!
        val opStr: Method = type.getMethod("getOpStr")
        val mode: Method = type.getMethod("getMode")
        val lastAccessForeground: Method = type.getMethod("getLastAccessForegroundTime", int)
        val lastAccessBackground: Method = type.getMethod("getLastAccessBackgroundTime", int)
        val lastReject: Method = type.getMethod("getLastRejectTime", int)
        val lastDuration: Method = type.getMethod("getLastDuration", int)
        val running: Method = type.getMethod("isRunning")
    }

    internal companion object {
        /** `AppOpsManager.OP_FLAGS_ALL`: App 自己访问的和代别人访问的都算。 */
        const val OP_FLAGS_ALL = 0x1f

        private fun systemQuery(context: Context): (Array<String>?) -> List<*>? = { ops ->
            val appOps = context.service<AppOpsManager>()
            val method = try {
                AppOpsManager::class.java.getMethod("getPackagesForOps", Array<String>::class.java)
            } catch (e: NoSuchMethodException) {
                throw UnsupportedOperationException(e.javaClass.simpleName)
            }
            try {
                method.invoke(appOps, ops) as List<*>?
            } catch (e: InvocationTargetException) {
                // 反射把系统抛的异常包了一层。拆出来，让上层按原来的类型处理（没授权、不认识的操作名等）。
                throw e.targetException ?: e
            }
        }
    }
}
