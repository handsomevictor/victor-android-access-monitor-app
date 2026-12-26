package io.github.handsomevictor.accessmonitor.core.update

/**
 * 本 App 的版本号，格式是 `主.次.修订`（见 docs/RELEASE.md）。
 *
 * 次版本和修订号最大是 99，这样版本号和 `versionCode` 一一对应，大小顺序也一致。
 */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {

    init {
        require(major in 0..MAX_MAJOR) { "主版本号超出范围: $major" }
        require(minor in 0..MAX_PART) { "次版本号超出范围: $minor" }
        require(patch in 0..MAX_PART) { "修订号超出范围: $patch" }
    }

    /** 安装包里的 `versionCode`: `主 × 10000 + 次 × 100 + 修订`。 */
    val versionCode: Long get() = major * 10_000L + minor * 100L + patch

    override fun compareTo(other: AppVersion): Int = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        const val MAX_MAJOR: Int = 99_999
        const val MAX_PART: Int = 99

        private val PATTERN = Regex("""v?(\d{1,5})\.(\d{1,2})\.(\d{1,2})""")

        /** 从安装包里的 `versionCode` 还原版本号。不在范围里的（负数、太大）返回 null。 */
        fun ofVersionCode(code: Long): AppVersion? {
            if (code < 0 || code > MAX_MAJOR * 10_000L + MAX_PART * 100L + MAX_PART) return null
            return AppVersion((code / 10_000).toInt(), (code / 100 % 100).toInt(), (code % 100).toInt())
        }

        /**
         * 解析 `0.3.1` 或 `v0.3.1`（git tag 的写法）。
         * 其他任何写法（带后缀、少一段、有空格）都返回 null。
         */
        fun parse(text: String): AppVersion? {
            val match = PATTERN.matchEntire(text) ?: return null
            val (major, minor, patch) = match.destructured
            return AppVersion(major.toInt(), minor.toInt(), patch.toInt())
        }
    }
}
