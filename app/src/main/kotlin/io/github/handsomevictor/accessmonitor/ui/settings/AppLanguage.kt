package io.github.handsomevictor.accessmonitor.ui.settings

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList

/**
 * 界面用哪种语言。
 *
 * @property tag 交给系统的语言代码。null 是跟随系统。
 */
enum class AppLanguage(val tag: String?) {
    SYSTEM(null),
    ENGLISH("en"),
    CHINESE("zh-CN"),
    ;

    companion object {
        /**
         * 系统记着的"本 App 的语言"是哪一个。
         *
         * @param tags 系统给的语言代码，逗号分隔（`LocaleList.toLanguageTags()`）。空的是没有单独选过。
         */
        fun of(tags: String): AppLanguage {
            val first = tags.substringBefore(',').trim()
            return when {
                first.isEmpty() -> SYSTEM
                first.substringBefore('-').equals("zh", ignoreCase = true) -> CHINESE
                // 选了本 App 没有的语言时，界面显示的是英文。
                else -> ENGLISH
            }
        }
    }
}

/** 读、改"本 App 的语言"。真的那个交给系统；测试里用假的。 */
interface LanguageSwitch {
    fun current(): AppLanguage

    fun select(language: AppLanguage)
}

/**
 * 用系统自带的"应用语言"功能（Android 13 起）: 选了什么由系统记着，重装以前一直有效；
 * 和系统设置里"应用语言"是同一个开关。改了以后系统会让页面用新语言重新显示。
 *
 * 只改本 App 自己的语言，不改系统的语言，不影响别的 App。
 */
class SystemLanguageSwitch(context: Context) : LanguageSwitch {
    private val manager: LocaleManager? = context.getSystemService(LocaleManager::class.java)

    override fun current(): AppLanguage = AppLanguage.of(manager?.applicationLocales?.toLanguageTags().orEmpty())

    override fun select(language: AppLanguage) {
        val tag = language.tag
        manager?.applicationLocales = if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }
}
