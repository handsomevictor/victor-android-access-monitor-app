package io.github.handsomevictor.accessmonitor.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * 探针: 对每个"待验证"的数据来源做一次真实调用，把结果记成 JSON。
 *
 * - 全部是只读调用，不改任何 App 或系统的状态。
 * - 不联网。
 * - 一次运行只做一遍，没有循环等待和定时任务。
 * - 探针编号（P1、P3 等）对应 docs/DATA_SOURCES.md。
 *
 * Lint 的 PrivateApi 提醒"用反射访问隐藏接口不可靠"。探针的目的正是查清这些接口在目标系统上能不能用，
 * 所以在这里关掉这条提醒。正式 App 用不用这些接口，看探针的结果再定。
 */
@SuppressLint("PrivateApi")
class ProbeRunner(private val context: Context) {

    private val packageManager: PackageManager = context.packageManager
    private val appOps: AppOpsManager = context.getSystemService(AppOpsManager::class.java)

    /** 运行全部探针，把结果写到 App 自己的文件目录，并返回同样的文本。 */
    fun runAll(label: String): String {
        val root = JSONObject()
        root.put("label", label)
        root.put("probeVersion", PROBE_VERSION)
        root.put("device", deviceInfo())
        root.put("grants", grants())

        val probes = JSONArray()
        probes.put(measure("P1", "getInstalledPackages(GET_PERMISSIONS) 的耗时和数量") { p1InstalledPackages() })
        probes.put(measure("P3", "AppOpsManager 的隐藏接口能不能用反射拿到") { p3HiddenApiVisibility() })
        probes.put(measure("P4", "getPackagesForOps 返回的是全部 App 还是只有自己") { p4PackagesForOps() })
        probes.put(measure("P5", "没有授权时能不能读其他 App 的 AppOps 模式") { p5ModesOfOtherApps() })
        probes.put(measure("P9", "getHistoricalOps 返回什么，能回溯多久") { p9HistoricalOps() })
        probes.put(measure("P10", "NetworkStatsManager 保留多少天的明细") { p10NetworkStatsRetention() })
        root.put("probes", probes)

        val text = root.toString(2)
        // 先写临时文件再改名，取文件的一方不会读到写了一半的内容。
        val target = File(context.filesDir, "probe-$label.json")
        val temp = File(context.filesDir, "probe-$label.json.tmp")
        temp.writeText(text)
        if (!temp.renameTo(target)) {
            target.writeText(text)
        }
        return text
    }

    private fun deviceInfo(): JSONObject = JSONObject()
        .put("sdkInt", Build.VERSION.SDK_INT)
        .put("release", Build.VERSION.RELEASE)
        .put("securityPatch", Build.VERSION.SECURITY_PATCH)
        .put("manufacturer", Build.MANUFACTURER)
        .put("brand", Build.BRAND)
        .put("model", Build.MODEL)
        .put("type", Build.TYPE)
        .put("probeIsDebuggable", context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        .put("probeTargetSdk", context.applicationInfo.targetSdkVersion)

    /** 本 App 现在持有哪些授权。 */
    private fun grants(): JSONObject {
        val result = JSONObject()
        for (permission in listOf(
            Manifest.permission.QUERY_ALL_PACKAGES,
            PERMISSION_GET_APP_OPS_STATS,
            PERMISSION_GET_HISTORICAL_APP_OPS_STATS,
            Manifest.permission.PACKAGE_USAGE_STATS,
        )) {
            val granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            result.put(permission.substringAfterLast('.'), granted)
        }
        result.put("usageAccessMode", modeName(checkMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)))
        return result
    }

    // ---------------------------------------------------------------- P1

    private fun p1InstalledPackages(): JSONObject {
        val result = JSONObject()
        val runs = JSONArray()
        var packages: List<PackageInfo> = emptyList()
        // 跑两次: 第一次是冷的，第二次系统里已经有缓存。
        repeat(2) {
            val start = SystemClock.elapsedRealtime()
            packages = packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            runs.put(SystemClock.elapsedRealtime() - start)
        }
        var system = 0
        var requested = 0
        var granted = 0
        var withLauncherIcon = 0
        for (info in packages) {
            val flags = info.applicationInfo?.flags ?: 0
            if (flags and ApplicationInfo.FLAG_SYSTEM != 0) system++
            val names = info.requestedPermissions
            val grantFlags = info.requestedPermissionsFlags
            if (names != null) {
                requested += names.size
                if (grantFlags != null) {
                    granted += grantFlags.count { it and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 }
                }
            }
            if (packageManager.getLaunchIntentForPackage(info.packageName) != null) withLauncherIcon++
        }
        result.put("millisPerRun", runs)
        result.put("packages", packages.size)
        result.put("systemPackages", system)
        result.put("packagesWithLauncherIcon", withLauncherIcon)
        result.put("requestedPermissionsTotal", requested)
        result.put("grantedPermissionsTotal", granted)
        return result
    }

    // ---------------------------------------------------------------- P3

    /** 列出反射能看到的隐藏方法。被隐藏接口限制拦住的方法不会出现在列表里。 */
    private fun p3HiddenApiVisibility(): JSONObject {
        val result = JSONObject()
        val wanted = setOf("getPackagesForOps", "getOpsForPackage", "getHistoricalOps", "getHistoricalOpsFromDiskRaw", "getAllPackagesForOps")
        val visible = JSONArray()
        for (method in AppOpsManager::class.java.declaredMethods.sortedBy { it.toGenericString() }) {
            if (method.name in wanted) visible.put(method.toGenericString())
        }
        result.put("visibleMethods", visible)
        val classes = JSONObject()
        for (name in listOf(CLASS_PACKAGE_OPS, CLASS_OP_ENTRY, CLASS_HISTORICAL_OPS, CLASS_HISTORICAL_REQUEST_BUILDER)) {
            classes.put(name.substringAfterLast('.'), describe { Class.forName(name).declaredMethods.size.toString() + " 个方法可见" })
        }
        result.put("classes", classes)
        result.put("getPackagesForOps(String[])", describe { Reflect.method(AppOpsManager::class.java, "getPackagesForOps", Array<String>::class.java).toGenericString() })
        result.put("getPackagesForOps(int[])", describe { Reflect.method(AppOpsManager::class.java, "getPackagesForOps", IntArray::class.java).toGenericString() })
        result.put("getOpsForPackage(int,String,String[])", describe {
            Reflect.method(AppOpsManager::class.java, "getOpsForPackage", Int::class.javaPrimitiveType!!, String::class.java, Array<String>::class.java).toGenericString()
        })
        return result
    }

    // ---------------------------------------------------------------- P4

    private fun p4PackagesForOps(): JSONObject {
        val result = JSONObject()
        val method = Reflect.method(AppOpsManager::class.java, "getPackagesForOps", Array<String>::class.java)

        // 传 null 表示"所有操作"。
        val all = Reflect.invoke(method, appOps, null) as List<*>?
        result.put("allOps", summarizePackageOps(all))

        // 只问我们关心的几个操作，对比数量和耗时。
        val start = SystemClock.elapsedRealtime()
        val some = Reflect.invoke(method, appOps, WATCHED_OPS) as List<*>?
        result.put("watchedOpsMillis", SystemClock.elapsedRealtime() - start)
        result.put("watchedOps", summarizePackageOps(some))

        // 单个 App 的查询: 自己，和一个别的 App。
        val single = JSONObject()
        val forPackage = Reflect.method(AppOpsManager::class.java, "getOpsForPackage", Int::class.javaPrimitiveType!!, String::class.java, Array<String>::class.java)
        single.put("self", describe {
            val list = Reflect.invoke(forPackage, appOps, Process.myUid(), context.packageName, null) as List<*>?
            summarizePackageOps(list).toString()
        })
        val other = otherPackages(1).firstOrNull()
        if (other != null) {
            single.put("otherApp", describe {
                val list = Reflect.invoke(forPackage, appOps, other.second, other.first, null) as List<*>?
                summarizePackageOps(list).toString()
            })
        }
        result.put("getOpsForPackage", single)
        return result
    }

    /** 把 getPackagesForOps 的返回值整理成数量统计和少量样本。 */
    private fun summarizePackageOps(list: List<*>?): JSONObject {
        val result = JSONObject()
        if (list == null) {
            result.put("returned", "null")
            return result
        }
        val uids = HashSet<Int>()
        var otherPackages = 0
        var entries = 0
        var entriesWithAccess = 0
        var entriesWithReject = 0
        val perOp = HashMap<String, Int>()
        val samples = JSONArray()
        val myPackage = context.packageName
        for (packageOps in list) {
            if (packageOps == null) continue
            val name = Reflect.call(packageOps, "getPackageName") as String
            uids.add(Reflect.call(packageOps, "getUid") as Int)
            if (name != myPackage) otherPackages++
            val ops = Reflect.call(packageOps, "getOps") as List<*>
            for (entry in ops) {
                if (entry == null) continue
                entries++
                val op = Reflect.call(entry, "getOpStr") as String
                val lastAccess = Reflect.callWithInt(entry, "getLastAccessTime", OP_FLAGS_ALL) as Long
                val lastReject = Reflect.callWithInt(entry, "getLastRejectTime", OP_FLAGS_ALL) as Long
                if (lastReject > 0) entriesWithReject++
                if (lastAccess <= 0) continue
                entriesWithAccess++
                perOp[op] = (perOp[op] ?: 0) + 1
                if (samples.length() < MAX_SAMPLES) {
                    samples.put(
                        JSONObject()
                            .put("package", name)
                            .put("op", op)
                            .put("mode", describe { modeName(Reflect.call(entry, "getMode") as Int) })
                            .put("lastAccess", lastAccess)
                            .put("lastReject", lastReject)
                            .put("lastAccessForeground", describe { Reflect.callWithInt(entry, "getLastAccessForegroundTime", OP_FLAGS_ALL).toString() })
                            .put("lastAccessBackground", describe { Reflect.callWithInt(entry, "getLastAccessBackgroundTime", OP_FLAGS_ALL).toString() })
                            .put("lastDuration", describe { Reflect.callWithInt(entry, "getLastDuration", OP_FLAGS_ALL).toString() })
                            .put("isRunning", describe { Reflect.call(entry, "isRunning").toString() }),
                    )
                }
            }
        }
        result.put("packages", list.size)
        result.put("distinctUids", uids.size)
        result.put("packagesOtherThanSelf", otherPackages)
        result.put("opEntries", entries)
        result.put("opEntriesWithAccessTime", entriesWithAccess)
        result.put("opEntriesWithRejectTime", entriesWithReject)
        val histogram = JSONObject()
        for ((op, count) in perOp.entries.sortedByDescending { it.value }) histogram.put(op, count)
        result.put("packagesPerOpWithAccess", histogram)
        result.put("samples", samples)
        return result
    }

    // ---------------------------------------------------------------- P5

    private fun p5ModesOfOtherApps(): JSONObject {
        val result = JSONObject()
        val others = otherPackages(MAX_MODE_PACKAGES)
        result.put("packagesChecked", others.size)
        for (op in MODE_OPS) {
            val counts = HashMap<String, Int>()
            for ((name, uid) in others) {
                val outcome = try {
                    modeName(checkMode(op, uid, name))
                } catch (e: Exception) {
                    e.javaClass.simpleName
                }
                counts[outcome] = (counts[outcome] ?: 0) + 1
            }
            val json = JSONObject()
            for ((outcome, count) in counts) json.put(outcome, count)
            result.put(op, json)
        }
        return result
    }

    // ---------------------------------------------------------------- P9

    private fun p9HistoricalOps(): JSONObject {
        val result = JSONObject()
        val now = System.currentTimeMillis()
        for (days in listOf(1, 7, 30, 90)) {
            result.put("last${days}Days", describeJson { historicalOps(now - days * DAY_MILLIS, now) })
        }
        return result
    }

    private fun historicalOps(begin: Long, end: Long): JSONObject {
        val builderClass = Class.forName(CLASS_HISTORICAL_REQUEST_BUILDER)
        val builder = builderClass.getConstructor(Long::class.javaPrimitiveType, Long::class.javaPrimitiveType).newInstance(begin, end)
        val notes = JSONObject()
        // 这两个设置在某些版本上不存在，不存在就用默认值。
        notes.put("setFlags", describe { Reflect.callWithInt(builder, "setFlags", OP_FLAGS_ALL); "ok" })
        notes.put("setHistoryFlags", describe { Reflect.callWithInt(builder, "setHistoryFlags", HISTORY_FLAGS_ALL); "ok" })
        val request = Reflect.call(builder, "build")!!
        val method = Reflect.method(AppOpsManager::class.java, "getHistoricalOps", request.javaClass, Executor::class.java, Consumer::class.java)

        val latch = CountDownLatch(1)
        var answer: Any? = null
        val start = SystemClock.elapsedRealtime()
        Reflect.invoke(method, appOps, request, Executor { it.run() }, Consumer<Any?> { value ->
            answer = value
            latch.countDown()
        })
        val finished = latch.await(HISTORICAL_TIMEOUT_SECONDS, TimeUnit.SECONDS)

        val result = JSONObject()
        result.put("builder", notes)
        result.put("millis", SystemClock.elapsedRealtime() - start)
        if (!finished) {
            result.put("returned", "超时，${HISTORICAL_TIMEOUT_SECONDS} 秒内没有回调")
            return result
        }
        val ops = answer
        if (ops == null) {
            result.put("returned", "null")
            return result
        }
        var packages = 0
        var otherPackages = 0
        var accessCount = 0L
        var rejectCount = 0L
        var discrete = 0
        var earliestDiscrete = Long.MAX_VALUE
        val perOp = HashMap<String, Long>()
        val uidCount = Reflect.call(ops, "getUidCount") as Int
        for (u in 0 until uidCount) {
            val uidOps = Reflect.callWithInt(ops, "getUidOpsAt", u)!!
            val packageCount = Reflect.call(uidOps, "getPackageCount") as Int
            for (p in 0 until packageCount) {
                val packageOps = Reflect.callWithInt(uidOps, "getPackageOpsAt", p)!!
                packages++
                if (Reflect.call(packageOps, "getPackageName") != context.packageName) otherPackages++
                val opCount = Reflect.call(packageOps, "getOpCount") as Int
                for (o in 0 until opCount) {
                    val op = Reflect.callWithInt(packageOps, "getOpAt", o)!!
                    val name = Reflect.call(op, "getOpName") as String
                    val accesses = (Reflect.callWithInt(op, "getForegroundAccessCount", OP_FLAGS_ALL) as Long) +
                        (Reflect.callWithInt(op, "getBackgroundAccessCount", OP_FLAGS_ALL) as Long)
                    val rejects = (Reflect.callWithInt(op, "getForegroundRejectCount", OP_FLAGS_ALL) as Long) +
                        (Reflect.callWithInt(op, "getBackgroundRejectCount", OP_FLAGS_ALL) as Long)
                    accessCount += accesses
                    rejectCount += rejects
                    perOp[name] = (perOp[name] ?: 0L) + accesses
                    val discreteCount = try {
                        Reflect.call(op, "getDiscreteAccessCount") as Int
                    } catch (e: ReflectiveOperationException) {
                        0
                    }
                    for (d in 0 until discreteCount) {
                        discrete++
                        val event = Reflect.callWithInt(op, "getDiscreteAccessAt", d)!!
                        val time = Reflect.call(event, "getAccessTime") as Long
                        if (time < earliestDiscrete) earliestDiscrete = time
                    }
                }
            }
        }
        result.put("beginTime", describe { Reflect.call(ops, "getBeginTimeMillis").toString() })
        result.put("endTime", describe { Reflect.call(ops, "getEndTimeMillis").toString() })
        result.put("uids", uidCount)
        result.put("packages", packages)
        result.put("packagesOtherThanSelf", otherPackages)
        result.put("accessCount", accessCount)
        result.put("rejectCount", rejectCount)
        result.put("discreteAccesses", discrete)
        if (discrete > 0) {
            result.put("earliestDiscreteAccess", earliestDiscrete)
            result.put("earliestDiscreteAccessDaysAgo", (System.currentTimeMillis() - earliestDiscrete).toDouble() / DAY_MILLIS)
        }
        val histogram = JSONObject()
        for ((op, count) in perOp.entries.sortedByDescending { it.value }.take(MAX_HISTOGRAM)) histogram.put(op, count)
        result.put("accessCountPerOp", histogram)
        return result
    }

    // ---------------------------------------------------------------- P10

    private fun p10NetworkStatsRetention(): JSONObject {
        val result = JSONObject()
        val manager = context.getSystemService(NetworkStatsManager::class.java)
        val now = System.currentTimeMillis()
        result.put("lookbackDays", RETENTION_LOOKBACK_DAYS)
        for ((label, type) in listOf("wifi" to NETWORK_TYPE_WIFI, "mobile" to NETWORK_TYPE_MOBILE)) {
            result.put(label, describeJson { networkStatsFor(manager, type, now) })
        }
        return result
    }

    private fun networkStatsFor(manager: NetworkStatsManager, type: Int, now: Long): JSONObject {
        val json = JSONObject()

        // 1. 按天往回查整机的流量，找最早有数据的那一天。这回答"系统保留多少天"。
        var began = SystemClock.elapsedRealtime()
        var daysWithData = 0
        var earliestDayWithData = -1
        for (day in 0 until RETENTION_LOOKBACK_DAYS.toInt()) {
            val end = now - day * DAY_MILLIS
            val bucket: NetworkStats.Bucket? = manager.querySummaryForDevice(type, null, end - DAY_MILLIS, end)
            if (bucket != null && bucket.rxBytes + bucket.txBytes > 0) {
                daysWithData++
                earliestDayWithData = day
            }
        }
        json.put("dailyQueriesMillis", SystemClock.elapsedRealtime() - began)
        json.put("daysWithData", daysWithData)
        json.put("earliestDayWithDataDaysAgo", earliestDayWithData)

        // 2. 整个时间段按 uid 汇总: 有多少个 uid，哪个流量最大。
        began = SystemClock.elapsedRealtime()
        val perUid = HashMap<Int, Long>()
        val bucket = NetworkStats.Bucket()
        var foreground = 0L
        var background = 0L
        manager.querySummary(type, null, now - RETENTION_LOOKBACK_DAYS * DAY_MILLIS, now).use { stats ->
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket)
                val bytes = bucket.rxBytes + bucket.txBytes
                perUid[bucket.uid] = (perUid[bucket.uid] ?: 0L) + bytes
                if (bucket.state == NetworkStats.Bucket.STATE_FOREGROUND) foreground += bytes else background += bytes
            }
        }
        json.put("summaryMillis", SystemClock.elapsedRealtime() - began)
        json.put("distinctUids", perUid.size)
        json.put("totalBytes", perUid.values.sum())
        json.put("foregroundBytes", foreground)
        json.put("backgroundOrDefaultBytes", background)

        // 3. 明细的时间粒度: 取流量最大的 uid，看它最近 7 天的分桶有多长。
        val busiest = perUid.maxByOrNull { it.value }?.key
        if (busiest != null) {
            began = SystemClock.elapsedRealtime()
            var buckets = 0
            var shortest = Long.MAX_VALUE
            var longest = 0L
            manager.queryDetailsForUid(type, null, now - DETAIL_LOOKBACK_DAYS * DAY_MILLIS, now, busiest).use { stats ->
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    buckets++
                    val length = bucket.endTimeStamp - bucket.startTimeStamp
                    if (length in 1 until shortest) shortest = length
                    if (length > longest) longest = length
                }
            }
            val details = JSONObject()
            details.put("millis", SystemClock.elapsedRealtime() - began)
            details.put("lookbackDays", DETAIL_LOOKBACK_DAYS)
            details.put("buckets", buckets)
            if (buckets > 0) {
                details.put("shortestBucketMinutes", shortest.toDouble() / MINUTE_MILLIS)
                details.put("longestBucketMinutes", longest.toDouble() / MINUTE_MILLIS)
            }
            json.put("detailsOfBusiestUid", details)
        }
        return json
    }

    // ---------------------------------------------------------------- 工具

    /** 除了自己以外的若干个已装 App: (包名, uid)。 */
    private fun otherPackages(limit: Int): List<Pair<String, Int>> =
        packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            .asSequence()
            .filter { it.packageName != context.packageName }
            .sortedBy { it.packageName }
            .take(limit)
            .map { it.packageName to it.uid }
            .toList()

    private fun checkMode(op: String, uid: Int, packageName: String): Int = appOps.checkOpNoThrow(op, uid, packageName)

    private fun modeName(mode: Int): String = when (mode) {
        AppOpsManager.MODE_ALLOWED -> "allowed"
        AppOpsManager.MODE_IGNORED -> "ignored"
        AppOpsManager.MODE_ERRORED -> "errored"
        AppOpsManager.MODE_DEFAULT -> "default"
        AppOpsManager.MODE_FOREGROUND -> "foreground"
        else -> "mode$mode"
    }

    /** 运行一个探针: 记录成功或失败、异常的类型、耗时。一个探针失败不影响其他探针。 */
    private fun measure(id: String, title: String, block: () -> JSONObject): JSONObject {
        val result = JSONObject().put("id", id).put("title", title)
        val start = SystemClock.elapsedRealtime()
        try {
            result.put("detail", block())
            result.put("ok", true)
        } catch (e: Throwable) {
            val cause = unwrap(e)
            result.put("ok", false)
            result.put("errorType", cause.javaClass.name)
            result.put("errorMessage", cause.message ?: "")
        }
        result.put("millis", SystemClock.elapsedRealtime() - start)
        return result
    }

    /** 运行一小步，失败时把异常写成文字，不往外抛。 */
    private fun describe(block: () -> String): String = try {
        block()
    } catch (e: Throwable) {
        val cause = unwrap(e)
        "失败: ${cause.javaClass.name}: ${cause.message ?: ""}"
    }

    private fun describeJson(block: () -> JSONObject): Any = try {
        block()
    } catch (e: Throwable) {
        val cause = unwrap(e)
        "失败: ${cause.javaClass.name}: ${cause.message ?: ""}"
    }

    private fun unwrap(e: Throwable): Throwable = if (e is InvocationTargetException) e.targetException ?: e else e

    private companion object {
        const val PROBE_VERSION = 2
        const val PERMISSION_GET_APP_OPS_STATS = "android.permission.GET_APP_OPS_STATS"
        const val PERMISSION_GET_HISTORICAL_APP_OPS_STATS = "android.permission.GET_HISTORICAL_APP_OPS_STATS"
        const val CLASS_PACKAGE_OPS = "android.app.AppOpsManager\$PackageOps"
        const val CLASS_OP_ENTRY = "android.app.AppOpsManager\$OpEntry"
        const val CLASS_HISTORICAL_OPS = "android.app.AppOpsManager\$HistoricalOps"
        const val CLASS_HISTORICAL_REQUEST_BUILDER = "android.app.AppOpsManager\$HistoricalOpsRequest\$Builder"

        /** AppOpsManager.OP_FLAGS_ALL: 自己访问和代别人访问的都算。 */
        const val OP_FLAGS_ALL = 0x1f

        /** HISTORY_FLAG_AGGREGATE 和 HISTORY_FLAG_DISCRETE: 汇总次数和逐次记录都要。 */
        const val HISTORY_FLAGS_ALL = 0x3
        const val MAX_SAMPLES = 12
        const val MAX_HISTOGRAM = 40
        const val MAX_MODE_PACKAGES = 40
        const val HISTORICAL_TIMEOUT_SECONDS = 20L
        const val RETENTION_LOOKBACK_DAYS = 200L
        const val DETAIL_LOOKBACK_DAYS = 7L
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        const val MINUTE_MILLIS = 60L * 1000

        /** ConnectivityManager.TYPE_MOBILE 和 TYPE_WIFI 的值。querySummary 只认这两个旧常量。 */
        const val NETWORK_TYPE_MOBILE = 0
        const val NETWORK_TYPE_WIFI = 1

        val WATCHED_OPS = arrayOf(
            AppOpsManager.OPSTR_COARSE_LOCATION,
            AppOpsManager.OPSTR_FINE_LOCATION,
            AppOpsManager.OPSTR_CAMERA,
            AppOpsManager.OPSTR_RECORD_AUDIO,
            AppOpsManager.OPSTR_READ_CONTACTS,
            AppOpsManager.OPSTR_READ_CALL_LOG,
            AppOpsManager.OPSTR_READ_SMS,
            AppOpsManager.OPSTR_READ_CALENDAR,
            AppOpsManager.OPSTR_READ_PHONE_STATE,
            AppOpsManager.OPSTR_READ_EXTERNAL_STORAGE,
            AppOpsManager.OPSTR_BODY_SENSORS,
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
        )

        /** S2 里靠 AppOps 模式表示的特殊权限，加一个普通的敏感操作做对照。 */
        val MODE_OPS = listOf(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            AppOpsManager.OPSTR_WRITE_SETTINGS,
            "android:manage_external_storage",
            "android:request_install_packages",
            AppOpsManager.OPSTR_CAMERA,
        )
    }
}
