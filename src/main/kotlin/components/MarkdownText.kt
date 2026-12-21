// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)

package components

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCodeFence
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.elements.MarkdownCheckBox
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownState
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import com.mikepenz.markdown.model.rememberMarkdownState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.LinkedHashMap

/**
 * 渲染 Markdown 文本（标题、列表、引用、表格、代码块、链接、任务清单等）。
 *
 * 底层用 `com.mikepenz:multiplatform-markdown-renderer`：桌面端由 JetBrains Markdown 解析、
 * Compose 原生绘制，不依赖 WebView 与 Android 组件。
 *
 * 性能约定：
 * - **流式中**用库的 retainState 增量解析（内容每几十毫秒变一次，显示上一版，避免闪烁）；
 * - **已完成**的消息走进程级 AST 缓存。切页回来时不再把所有历史回答重新解析一遍
 *   （以前每次进入 AI 页都会重新 parse 全部 Markdown，长对话会明显卡顿）。
 *
 * 配色全部取自当前主题（正文色继承 [LocalContentColor]），因此放在任何 Surface 里都能自适应。
 *
 * @param text Markdown 源文本
 * @param modifier 布局修饰符
 * @param textStyle 正文字号样式，默认 bodyMedium
 * @param streaming 这段文本是否还在流式增长
 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    streaming: Boolean = false
) {
    var cached by remember(text) { mutableStateOf(MarkdownCache.peek(text)) }
    LaunchedEffect(text, streaming) {
        if (!streaming && cached == null && text.isNotBlank()) {
            cached = withContext(Dispatchers.Default) { MarkdownCache.getOrParse(text) }
        }
    }

    // 主题底色亮度决定深/浅配色（应用内可手动切换深浅色，不能依赖 isSystemInDarkTheme）
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val content = LocalContentColor.current

    val colors = markdownColor(
        text = content,
        codeBackground = content.copy(alpha = 0.08f),
        inlineCodeBackground = content.copy(alpha = 0.08f),
        dividerColor = MaterialTheme.colorScheme.outlineVariant,
        tableBackground = content.copy(alpha = 0.04f),
        darkTheme = darkTheme
    )

    val typography = markdownTypography(
        h1 = MaterialTheme.typography.titleLarge,
        h2 = MaterialTheme.typography.titleMedium,
        h3 = MaterialTheme.typography.titleSmall,
        h4 = textStyle.copy(fontWeight = FontWeight.SemiBold),
        h5 = textStyle.copy(fontWeight = FontWeight.SemiBold),
        h6 = textStyle.copy(fontWeight = FontWeight.SemiBold),
        text = textStyle,
        paragraph = textStyle,
        list = textStyle,
        ordered = textStyle,
        bullet = textStyle,
        quote = textStyle.copy(fontStyle = FontStyle.Italic),
        code = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        inlineCode = textStyle.copy(fontFamily = FontFamily.Monospace),
        textLink = TextLinkStyles(
            style = SpanStyle(
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline
            )
        ),
        table = MaterialTheme.typography.bodySmall
    )

    // 代码块同步高亮；表头由库自带的代码块顶栏提供（语言 + 复制按钮）
    val components = remember(typography) {
        markdownComponents(
            checkbox = { MarkdownCheckBox(it.content, it.node, it.typography.text) },
            codeFence = { model ->
                MarkdownHighlightedCodeFence(
                    content = model.content,
                    node = model.node,
                    style = model.typography.code,
                    showHeader = true
                )
            },
            codeBlock = { model ->
                MarkdownHighlightedCodeBlock(
                    content = model.content,
                    node = model.node,
                    style = model.typography.code,
                    showHeader = true
                )
            }
        )
    }

    SelectionContainer {
        val ready = cached
        if (!streaming && ready != null) {
            val state = remember(ready) { CachedMarkdownState(ready) }
            Markdown(
                markdownState = state,
                colors = colors,
                typography = typography,
                components = components,
                modifier = modifier
            )
        } else {
            val state = rememberMarkdownState(content = text, retainState = true)
            Markdown(
                markdownState = state,
                colors = colors,
                typography = typography,
                components = components,
                modifier = modifier
            )
        }
    }
}

/**
 * 进程级 Markdown AST 缓存。
 *
 * 只缓存解析结果（与主题无关），不缓存 Compose 状态；主题切换/窗口重建后仍可复用。
 * 64 条上限足够覆盖一屏历史消息，超出后按 LRU 淘汰。
 */
private object MarkdownCache {
    private const val MAX_ENTRIES = 64

    private val entries = object : LinkedHashMap<String, State>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, State>?): Boolean =
            size > MAX_ENTRIES
    }

    fun peek(text: String): State? = synchronized(entries) { entries[text] }

    fun getOrParse(text: String): State {
        synchronized(entries) { entries[text] }?.let { return it }
        val parsed = parseMarkdown(text)
        synchronized(entries) { entries[text] = parsed }
        return parsed
    }
}

/** 把已经解析好的 AST 包成库需要的 [MarkdownState]，不再触发异步解析 */
private class CachedMarkdownState(private val parsed: State) : MarkdownState {
    private val stateFlow = MutableStateFlow(parsed)
    private val linkFlow = MutableStateFlow<Map<String, String?>>(emptyMap())

    override val state: StateFlow<State> = stateFlow.asStateFlow()
    override val links: StateFlow<Map<String, String?>> = linkFlow.asStateFlow()

    override suspend fun parse(): State = parsed
}
