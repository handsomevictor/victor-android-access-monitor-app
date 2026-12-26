package io.github.handsomevictor.accessmonitor.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** 系统记着的语言代码对应设置页里的哪一项。 */
class AppLanguageTest {

    @Test
    fun `没有单独选过 - 跟随系统`() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.of(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.of("  "))
    }

    @Test
    fun `各种写法的中文都算中文`() {
        for (tags in listOf("zh-CN", "zh", "zh-Hans-CN", "ZH-cn", "zh-CN,en-US")) {
            assertEquals(tags, AppLanguage.CHINESE, AppLanguage.of(tags))
        }
    }

    @Test
    fun `英文，以及本 App 没有的语言（界面显示的是英文）`() {
        for (tags in listOf("en", "en-US", "en-GB,zh-CN", "fr-FR")) {
            assertEquals(tags, AppLanguage.ENGLISH, AppLanguage.of(tags))
        }
    }

    @Test
    fun `每一项交给系统的代码，系统再给回来时还是这一项`() {
        for (language in AppLanguage.entries) {
            assertEquals(language, AppLanguage.of(language.tag.orEmpty()))
        }
    }
}
