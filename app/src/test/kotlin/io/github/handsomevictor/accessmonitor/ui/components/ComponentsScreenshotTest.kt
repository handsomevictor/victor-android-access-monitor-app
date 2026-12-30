package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers
import androidx.compose.material3.MaterialTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 通用组件摆在一页上的截图。例子里的名字和数字都是编的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ComponentsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun Gallery() {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = Spacing.l)) {
                Banner(text = "Usage access is off, so traffic and screen time can't be read.", actionLabel = "Set up", onAction = {}, onDismiss = {})
                SectionTitle(stringResource(R.string.tab_apps))
                ListRow(
                    title = "Example Maps",
                    summary = "Background location · 120 MB in the background over 7 days",
                    position = GroupPosition.FIRST,
                    trailing = { SeverityBadge(Severity.HIGH) },
                    onClick = {},
                )
                ListRow(
                    title = "Example Chat",
                    summary = "Microphone · Contacts",
                    position = GroupPosition.MIDDLE,
                    trailing = { SeverityBadge(Severity.MEDIUM) },
                    onClick = {},
                )
                ListRow(title = "Example Notes", position = GroupPosition.MIDDLE, trailing = { SeverityBadge(Severity.LOW) }, onClick = {})
                ListRow(
                    title = "Example Service",
                    summary = "com.example.service",
                    position = GroupPosition.LAST,
                    trailing = { Text("1.2 GB", style = MaterialTheme.typography.bodyMedium.tabularNumbers()) },
                    onClick = {},
                )
                Spacer(Modifier.height(Spacing.l))
                Row(modifier = Modifier.pageWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Severity.entries.reversed().forEach { SeverityBadge(it) }
                }
                Spacer(Modifier.height(Spacing.l))
                UnreadableNote("Can't read recent access: not authorized", modifier = Modifier.pageWidth())
                Spacer(Modifier.height(Spacing.l))
                ErrorLine(text = "Couldn't refresh.", onRetry = {})
                EmptyState(text = "No apps match.", actionLabel = "Clear filters", onAction = {})
            }
        }
    }

    private fun capture(name: String, dark: Boolean) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { Gallery() } }
        composeRule.captureScreen(name)
    }

    @Test
    fun light_en() = capture("components_light_en", dark = false)

    @Test
    fun dark_en() = capture("components_dark_en", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun light_zh() = capture("components_light_zh", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun dark_zh_font200() = capture("components_dark_zh_font200", dark = true)

    @Test
    @Config(fontScale = 2.0f)
    fun dark_en_font200() = capture("components_dark_en_font200", dark = true)
}
