package io.github.handsomevictor.accessmonitor.ui.settings

import android.app.LocaleManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真正调用系统的那一半: 选了什么交给系统的"应用语言"记着，再从系统读回来。
 *
 * 这里的"系统"是 Robolectric 模拟的。真机上的效果（界面当场换语言、系统设置里同步）由用户看过。
 */
@RunWith(AndroidJUnit4::class)
class SystemLanguageSwitchTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val switch = SystemLanguageSwitch(context)

    private fun stored(): String = context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()

    @Test
    fun `没有选过 - 跟随系统，系统那边是空的`() {
        assertEquals(AppLanguage.SYSTEM, switch.current())
        assertEquals("", stored())
    }

    @Test
    fun `选了中文 - 系统记下 zh-CN，读回来是中文`() {
        switch.select(AppLanguage.CHINESE)
        assertEquals("zh-CN", stored())
        assertEquals(AppLanguage.CHINESE, switch.current())
        assertEquals("另建一个也读得到: 是系统记着的，不是自己记的", AppLanguage.CHINESE, SystemLanguageSwitch(context).current())
    }

    @Test
    fun `选了英文再选回跟随系统 - 系统那边清空`() {
        switch.select(AppLanguage.ENGLISH)
        assertEquals("en", stored())
        assertEquals(AppLanguage.ENGLISH, switch.current())
        switch.select(AppLanguage.SYSTEM)
        assertEquals("", stored())
        assertEquals(AppLanguage.SYSTEM, switch.current())
    }
}
