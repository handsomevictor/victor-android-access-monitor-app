package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher

/**
 * 界面上的文字里有几种看不出来的字符: 时间里的窄空格、数字和单位之间的不换行空格、域名里加的断行位置。
 * 比较之前统一掉，测试里就能照着看到的样子写。
 */
internal fun String.plain(): String = replace('\u202f', ' ').replace('\u00A0', ' ').replace("\u200B", "")

/** 一个节点上写着的每一段文字和读屏念的文字，都按 [plain] 统一过。 */
internal fun spoken(config: androidx.compose.ui.semantics.SemanticsConfiguration): List<String> =
    (config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
        .map { it.plain() }

/** 节点上有一段文字包含 [text]（[exact] 时要一字不差）。 */
internal fun says(text: String, exact: Boolean = false): SemanticsMatcher =
    SemanticsMatcher("写着 '$text'") { node -> spoken(node.config).any { if (exact) it == text else text in it } }
