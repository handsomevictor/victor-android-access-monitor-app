package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonException
import io.github.handsomevictor.accessmonitor.core.json.JsonValue

/** 一次发布里的一个文件。[apiUrl] 是 GitHub 的"下载这个文件"的接口地址，一定在 `api.github.com` 上。 */
data class ReleaseAsset(val name: String, val apiUrl: String, val size: Long)

/** GitHub 上最新的一次发布，只留更新要用的东西。 */
data class Release(
    val version: AppVersion,

    /** 发布说明（`CHANGELOG.md` 里这个版本的一段）。可能是空的。 */
    val notes: String,
    val apk: ReleaseAsset,

    /** 和 [apk] 配对的校验文件: 文件名是 APK 的文件名加 `.sha256`。 */
    val checksum: ReleaseAsset,
)

/** 解析发布信息的结果。 */
sealed interface ParsedRelease {
    data class Ok(val release: Release) : ParsedRelease

    /** 读不懂，或者内容不是一次能用来更新的发布。[reason] 只用于诊断，不显示给用户。 */
    data class Bad(val reason: String) : ParsedRelease
}

/**
 * 解析 `https://api.github.com/repos/<owner>/<repo>/releases/latest` 返回的 JSON。
 *
 * 这段 JSON 来自网络，一个字都不能信:
 * - 任何输入都只返回 [ParsedRelease]，不抛异常。
 * - 下载地址必须在 `api.github.com` 上（[HostAllowlist.isApiHost]），不然整个发布都不认。
 * - 文件名、大小、发布说明的长度都有上限。
 * - 不取 JSON 里的网页地址: "在浏览器中打开发布页"用写死的地址。
 */
object ReleaseParser {

    /** APK 最大这么大（T-SIZE 的上限是 60 MB，这里留一点余量）。更大的直接不认，也不会去下载。 */
    const val MAX_APK_BYTES: Long = 80L * 1024 * 1024

    /** `.sha256` 文件最大这么大。正常是 64 个字符加一个文件名。 */
    const val MAX_CHECKSUM_BYTES: Long = 1024

    /** 发布说明最多留这么多个字符，多的截掉。 */
    const val MAX_NOTES_CHARS: Int = 20_000

    const val APK_SUFFIX: String = ".apk"
    const val CHECKSUM_SUFFIX: String = ".sha256"

    private const val MAX_NAME_CHARS = 120
    private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

    fun parse(json: String): ParsedRelease {
        val root = try {
            Json.parse(json)
        } catch (e: JsonException) {
            return ParsedRelease.Bad("不是合法的 JSON: ${e.message}")
        }
        if (root !is JsonValue.Obj) return ParsedRelease.Bad("最外层不是对象")
        val fields = root.fields

        if (fields["draft"] == JsonValue.Bool(true)) return ParsedRelease.Bad("是草稿")
        if (fields["prerelease"] == JsonValue.Bool(true)) return ParsedRelease.Bad("是预发布")

        val tag = (fields["tag_name"] as? JsonValue.Str)?.value ?: return ParsedRelease.Bad("没有 tag_name")
        // 发布的 tag 一定带 v（docs/RELEASE.md）。不带的不认: 别的 tag 不是发布。
        val version = (if (tag.startsWith("v")) AppVersion.parse(tag) else null)
            ?: return ParsedRelease.Bad("tag 不是 v 加版本号")

        val notes = when (val body = fields["body"]) {
            null, JsonValue.Null -> ""
            is JsonValue.Str -> body.value.take(MAX_NOTES_CHARS)
            else -> return ParsedRelease.Bad("body 不是文字")
        }

        val list = (fields["assets"] as? JsonValue.Arr)?.items ?: return ParsedRelease.Bad("没有 assets")
        val assets = mutableListOf<ReleaseAsset>()
        for (item in list) {
            assets += asset(item) ?: return ParsedRelease.Bad("assets 里有一项读不懂或者不合规矩")
        }
        if (assets.map { it.name }.toSet().size != assets.size) return ParsedRelease.Bad("assets 里有重名的文件")

        val apks = assets.filter { it.name.endsWith(APK_SUFFIX) }
        if (apks.size != 1) return ParsedRelease.Bad("APK 应该正好一个，现在有 ${apks.size} 个")
        val apk = apks.single()
        if (apk.size > MAX_APK_BYTES) return ParsedRelease.Bad("APK 太大")

        val checksum = assets.firstOrNull { it.name == apk.name + CHECKSUM_SUFFIX }
            ?: return ParsedRelease.Bad("没有和 APK 配对的 .sha256 文件")
        if (checksum.size > MAX_CHECKSUM_BYTES) return ParsedRelease.Bad(".sha256 文件太大")

        return ParsedRelease.Ok(Release(version, notes, apk, checksum))
    }

    private fun asset(value: JsonValue): ReleaseAsset? {
        val fields = (value as? JsonValue.Obj)?.fields ?: return null
        val name = (fields["name"] as? JsonValue.Str)?.value ?: return null
        val url = (fields["url"] as? JsonValue.Str)?.value ?: return null
        val size = (fields["size"] as? JsonValue.Num)?.value ?: return null
        if (name.length > MAX_NAME_CHARS || !NAME.matches(name)) return null
        if (size <= 0) return null
        // 下载只走 api.github.com 的接口: 起点固定在接口主机上，之后去哪由它的跳转决定，每一跳都查白名单。
        if (!HostAllowlist.isApiHost(url)) return null
        return ReleaseAsset(name, url, size)
    }
}

/** 检查更新的结论。 */
sealed interface UpdateCheck {
    /** 已经是最新的。[latest] 是 GitHub 上最新发布的版本（可能比现在装的还旧）。 */
    data class UpToDate(val latest: AppVersion) : UpdateCheck

    data class Available(val release: Release) : UpdateCheck

    companion object {
        /** 只有比现在装的新才算有更新。一样的、更旧的都不算。 */
        fun of(installed: AppVersion, release: Release): UpdateCheck =
            if (release.version > installed) Available(release) else UpToDate(release.version)
    }
}
