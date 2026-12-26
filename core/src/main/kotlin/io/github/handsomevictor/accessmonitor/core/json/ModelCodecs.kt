package io.github.handsomevictor.accessmonitor.core.json

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType

/*
 * 变化记录和提示的依据存进数据库时用的 JSON 格式。
 *
 * - 无损: 写出去再读回来和原来完全一样（性质测试 PT-28）。
 * - 值是 null 的字段不写。读的时候，没有这个字段和字段是 null 一样。
 * - 集合按排好的顺序写，所以同样的内容总是写成同样的文本。
 * - 读到不认识的种类、缺字段、类型不对，都抛 [JsonException]。多出来的字段忽略（方便以后加字段）。
 */

/** 变化记录的编解码。 */
object ChangeEventCodec {

    /** 变化的种类。存在 `change_event.type` 里，界面按它筛选。 */
    fun type(event: ChangeEvent): String = when (event) {
        is ChangeEvent.Installed -> "Installed"
        is ChangeEvent.Removed -> "Removed"
        is ChangeEvent.Updated -> "Updated"
        is ChangeEvent.InfoChanged -> "InfoChanged"
        is ChangeEvent.SignatureChanged -> "SignatureChanged"
        is ChangeEvent.PermissionChanged -> "PermissionChanged"
        is ChangeEvent.SpecialAccessChanged -> "SpecialAccessChanged"
        is ChangeEvent.FirstBackgroundAccess -> "FirstBackgroundAccess"
    }

    fun encode(event: ChangeEvent): String = Json.encode(toJson(event))

    fun decode(text: String): ChangeEvent = guarded { fromJson(Fields.of(Json.parse(text))) }

    private fun toJson(event: ChangeEvent): JsonValue = Writer().apply {
        put("type", type(event))
        when (event) {
            is ChangeEvent.Installed -> put("app", appState(event.app))
            is ChangeEvent.Removed -> put("app", appRecord(event.app))
            is ChangeEvent.Updated -> {
                put("old", appRecord(event.old))
                put("new", appRecord(event.new))
            }
            is ChangeEvent.InfoChanged -> {
                put("old", appRecord(event.old))
                put("new", appRecord(event.new))
            }
            is ChangeEvent.SignatureChanged -> {
                put("packageName", event.packageName)
                put("old", strings(event.old))
                put("new", strings(event.new))
            }
            is ChangeEvent.PermissionChanged -> {
                put("packageName", event.packageName)
                put("permission", event.permission)
                event.old?.let { put("old", permissionState(it)) }
                event.new?.let { put("new", permissionState(it)) }
            }
            is ChangeEvent.SpecialAccessChanged -> {
                put("packageName", event.packageName)
                put("access", event.type.name)
                put("enabled", event.enabled)
            }
            is ChangeEvent.FirstBackgroundAccess -> {
                put("packageName", event.packageName)
                put("category", event.category.name)
                put("op", event.op)
                put("time", event.time)
            }
        }
    }.build()

    private fun fromJson(f: Fields): ChangeEvent = when (val type = f.str("type")) {
        "Installed" -> ChangeEvent.Installed(appState(f.obj("app")))
        "Removed" -> ChangeEvent.Removed(appRecord(f.obj("app")))
        "Updated" -> ChangeEvent.Updated(appRecord(f.obj("old")), appRecord(f.obj("new")))
        "InfoChanged" -> ChangeEvent.InfoChanged(appRecord(f.obj("old")), appRecord(f.obj("new")))
        "SignatureChanged" -> ChangeEvent.SignatureChanged(f.str("packageName"), f.strings("old"), f.strings("new"))
        "PermissionChanged" -> ChangeEvent.PermissionChanged(
            f.str("packageName"),
            f.str("permission"),
            f.objOrNull("old")?.let(::permissionState),
            f.objOrNull("new")?.let(::permissionState),
        )
        "SpecialAccessChanged" -> ChangeEvent.SpecialAccessChanged(f.str("packageName"), f.enum<SpecialAccessType>("access"), f.bool("enabled"))
        "FirstBackgroundAccess" -> ChangeEvent.FirstBackgroundAccess(f.str("packageName"), f.enum<DataCategory>("category"), f.str("op"), f.long("time"))
        else -> throw JsonException("不认识的变化种类: $type")
    }
}

/** 提示的依据的编解码。一条提示有一组依据，存成一个 JSON 数组。 */
object EvidenceCodec {

    fun encode(evidence: List<Evidence>): String = Json.encode(JsonValue.Arr(evidence.map(::toJson)))

    fun decode(text: String): List<Evidence> = guarded {
        val array = Json.parse(text) as? JsonValue.Arr ?: throw JsonException("依据应该是一个数组")
        array.items.map { fromJson(Fields.of(it)) }
    }

    private fun toJson(evidence: Evidence): JsonValue = Writer().apply {
        when (evidence) {
            is Evidence.KnownCollector -> {
                put("type", "KnownCollector")
                put("what", evidence.what)
                put("basis", evidence.basis)
            }
            Evidence.NoLauncherIcon -> put("type", "NoLauncherIcon")
            is Evidence.GrantedPermission -> {
                put("type", "GrantedPermission")
                put("permission", evidence.permission)
                put("grantedSeenAt", evidence.grantedSeenAt)
            }
            is Evidence.DeniedPermission -> {
                put("type", "DeniedPermission")
                put("permission", evidence.permission)
                put("deniedSince", evidence.deniedSince)
            }
            is Evidence.Access -> {
                put("type", "Access")
                put("op", evidence.op)
                put("time", evidence.time)
                put("background", evidence.background)
            }
            is Evidence.Special -> {
                put("type", "Special")
                put("access", evidence.type.name)
            }
            is Evidence.Traffic -> {
                put("type", "Traffic")
                put("bytes", evidence.bytes)
                put("windowDays", evidence.windowDays.toLong())
                put("backgroundOnly", evidence.backgroundOnly)
            }
            is Evidence.RegularUpload -> {
                put("type", "RegularUpload")
                put("daysWithUpload", evidence.daysWithUpload.toLong())
                put("windowDays", evidence.windowDays.toLong())
                put("bytes", evidence.bytes)
            }
            is Evidence.NotUsed -> {
                put("type", "NotUsed")
                put("windowDays", evidence.windowDays.toLong())
                put("lastUsed", evidence.lastUsed)
            }
            is Evidence.SignatureChange -> {
                put("type", "SignatureChange")
                put("old", strings(evidence.old))
                put("new", strings(evidence.new))
                put("seenAt", evidence.seenAt)
            }
            is Evidence.Installer -> {
                put("type", "Installer")
                put("packageName", evidence.packageName)
            }
            is Evidence.PersistentSystemUid -> {
                put("type", "PersistentSystemUid")
                put("sharedUserId", evidence.sharedUserId)
            }
        }
    }.build()

    private fun fromJson(f: Fields): Evidence = when (val type = f.str("type")) {
        "KnownCollector" -> Evidence.KnownCollector(f.str("what"), f.str("basis"))
        "NoLauncherIcon" -> Evidence.NoLauncherIcon
        "GrantedPermission" -> Evidence.GrantedPermission(f.str("permission"), f.longOrNull("grantedSeenAt"))
        "DeniedPermission" -> Evidence.DeniedPermission(f.str("permission"), f.long("deniedSince"))
        "Access" -> Evidence.Access(f.str("op"), f.long("time"), f.bool("background"))
        "Special" -> Evidence.Special(f.enum<SpecialAccessType>("access"))
        "Traffic" -> Evidence.Traffic(f.long("bytes"), f.int("windowDays"), f.bool("backgroundOnly"))
        "RegularUpload" -> Evidence.RegularUpload(f.int("daysWithUpload"), f.int("windowDays"), f.long("bytes"))
        "NotUsed" -> Evidence.NotUsed(f.int("windowDays"), f.longOrNull("lastUsed"))
        "SignatureChange" -> Evidence.SignatureChange(f.strings("old"), f.strings("new"), f.long("seenAt"))
        "Installer" -> Evidence.Installer(f.strOrNull("packageName"))
        "PersistentSystemUid" -> Evidence.PersistentSystemUid(f.str("sharedUserId"))
        else -> throw JsonException("不认识的依据种类: $type")
    }
}

// ---------------------------------------------------------------- 两边共用的部分

/** 模型自己的检查（比如"新旧不能相同"）没过，也算内容不对。 */
private inline fun <T> guarded(block: () -> T): T = try {
    block()
} catch (e: IllegalArgumentException) {
    throw JsonException("内容不合法: ${e.message}")
}

private fun strings(values: Set<String>): JsonValue = JsonValue.Arr(values.sorted().map { JsonValue.Str(it) })

private fun appRecord(app: AppRecord): JsonValue = Writer().apply {
    put("packageName", app.packageName)
    put("uid", app.uid.toLong())
    put("label", app.label)
    put("versionCode", app.versionCode)
    put("versionName", app.versionName)
    put("isSystem", app.isSystem)
    put("hasLauncher", app.hasLauncher)
    put("installer", app.installer)
    put("signingSha256", strings(app.signingSha256))
    put("targetSdk", app.targetSdk.toLong())
    put("firstInstall", app.firstInstall)
    put("lastUpdate", app.lastUpdate)
    put("sharedUserId", app.sharedUserId)
    put("persistent", app.persistent)
}.build()

private fun appRecord(f: Fields): AppRecord = AppRecord(
    packageName = f.str("packageName"),
    uid = f.int("uid"),
    label = f.str("label"),
    versionCode = f.long("versionCode"),
    versionName = f.strOrNull("versionName"),
    isSystem = f.bool("isSystem"),
    hasLauncher = f.bool("hasLauncher"),
    installer = f.strOrNull("installer"),
    signingSha256 = f.strings("signingSha256"),
    targetSdk = f.int("targetSdk"),
    firstInstall = f.long("firstInstall"),
    lastUpdate = f.long("lastUpdate"),
    sharedUserId = f.strOrNull("sharedUserId"),
    persistent = f.bool("persistent"),
)

private fun permissionState(state: PermissionState): JsonValue = Writer().apply {
    put("granted", state.granted)
    put("protection", state.protection.name)
}.build()

private fun permissionState(f: Fields): PermissionState = PermissionState(f.bool("granted"), f.enum<Protection>("protection"))

private fun appState(state: AppState): JsonValue = Writer().apply {
    put("app", appRecord(state.app))
    put("permissions", JsonValue.Obj(state.permissions.toSortedMap().mapValues { permissionState(it.value) }))
    put("specialAccess", strings(state.specialAccess.mapTo(HashSet()) { it.name }))
}.build()

private fun appState(f: Fields): AppState = AppState(
    app = appRecord(f.obj("app")),
    permissions = f.obj("permissions").all().mapValues { permissionState(Fields.of(it.value)) },
    specialAccess = f.strings("specialAccess").mapTo(LinkedHashSet()) { name ->
        SpecialAccessType.entries.firstOrNull { it.name == name } ?: throw JsonException("不认识的特殊权限: $name")
    },
)

/** 拼一个 JSON 对象。值是 null 的字段不写。 */
private class Writer {
    private val fields = LinkedHashMap<String, JsonValue>()

    fun put(name: String, value: String?) {
        if (value != null) fields[name] = JsonValue.Str(value)
    }

    fun put(name: String, value: Long?) {
        if (value != null) fields[name] = JsonValue.Num(value)
    }

    fun put(name: String, value: Boolean) {
        fields[name] = JsonValue.Bool(value)
    }

    fun put(name: String, value: JsonValue) {
        fields[name] = value
    }

    fun build(): JsonValue = JsonValue.Obj(fields)
}

/** 从一个 JSON 对象里按名字取字段。缺字段或类型不对都抛 [JsonException]。 */
private class Fields private constructor(private val fields: Map<String, JsonValue>) {

    companion object {
        fun of(value: JsonValue): Fields = Fields((value as? JsonValue.Obj ?: throw JsonException("这里应该是一个对象")).fields)
    }

    fun all(): Map<String, JsonValue> = fields

    private fun present(name: String): JsonValue? = fields[name].takeIf { it != JsonValue.Null }

    private fun required(name: String): JsonValue = present(name) ?: throw JsonException("缺字段: $name")

    private fun wrong(name: String): Nothing = throw JsonException("字段类型不对: $name")

    fun strOrNull(name: String): String? = present(name)?.let { (it as? JsonValue.Str)?.value ?: wrong(name) }

    fun str(name: String): String = strOrNull(name) ?: throw JsonException("缺字段: $name")

    fun longOrNull(name: String): Long? = present(name)?.let { (it as? JsonValue.Num)?.value ?: wrong(name) }

    fun long(name: String): Long = longOrNull(name) ?: throw JsonException("缺字段: $name")

    fun int(name: String): Int {
        val value = long(name)
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) throw JsonException("数字超出范围: $name")
        return value.toInt()
    }

    fun bool(name: String): Boolean = (required(name) as? JsonValue.Bool)?.value ?: wrong(name)

    fun objOrNull(name: String): Fields? = present(name)?.let { if (it is JsonValue.Obj) of(it) else wrong(name) }

    fun obj(name: String): Fields = objOrNull(name) ?: throw JsonException("缺字段: $name")

    fun strings(name: String): Set<String> {
        val array = required(name) as? JsonValue.Arr ?: wrong(name)
        return array.items.mapTo(LinkedHashSet()) { (it as? JsonValue.Str)?.value ?: wrong(name) }
    }

    inline fun <reified E : Enum<E>> enum(name: String): E {
        val text = str(name)
        return enumValues<E>().firstOrNull { it.name == text } ?: throw JsonException("不认识的值: $name = $text")
    }
}
