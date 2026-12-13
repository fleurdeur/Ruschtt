package app.absentmotion.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.ui.theme.Am

internal enum class MarkdownBlock { Paragraph, Heading1, Heading2, Heading3, Quote, ListItem, Code, Divider }

/** Splits post text into markdown blocks (line-based, forgiving). */
internal fun markdownBlocks(text: String): List<Pair<MarkdownBlock, String>> {
    val out = ArrayList<Pair<MarkdownBlock, String>>()
    val lines = text.replace("\r\n", "\n").split("\n")
    var code: StringBuilder? = null
    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            val current = code
            if (current != null) {
                out += MarkdownBlock.Code to current.toString().trimEnd('\n')
                code = null
            } else {
                code = StringBuilder()
            }
            continue
        }
        code?.let { it.append(line).append('\n'); continue }
        when {
            trimmed.isEmpty() -> Unit
            trimmed == "---" || trimmed == "***" -> out += MarkdownBlock.Divider to ""
            trimmed.startsWith("### ") -> out += MarkdownBlock.Heading3 to trimmed.drop(4)
            trimmed.startsWith("## ") -> out += MarkdownBlock.Heading2 to trimmed.drop(3)
            trimmed.startsWith("# ") -> out += MarkdownBlock.Heading1 to trimmed.drop(2)
            trimmed.startsWith("> ") -> out += MarkdownBlock.Quote to trimmed.drop(2)
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") ->
                out += MarkdownBlock.ListItem to trimmed.drop(2)
            else -> out += MarkdownBlock.Paragraph to trimmed
        }
    }
    code?.let { out += MarkdownBlock.Code to it.toString().trimEnd('\n') }
    return out
}

/** Inline markdown (**bold**, *italic*, `code`, ~~strike~~, [link](url)) as spans. */
internal fun inlineMarkdown(text: String): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val patterns = listOf(
        Regex("""\[([^\]]+)]\((https?://[^\s)]+)\)""") to 1,
        Regex("""\*\*([^*]+)\*\*""") to 2,
        Regex("""__([^_]+)__""") to 2,
        Regex("""~~([^~]+)~~""") to 3,
        Regex("""`([^`]+)`""") to 4,
        Regex("""\*([^*]+)\*""") to 5,
        Regex("""_([^_]+)_""") to 5,
    )
    var index = 0
    while (index < text.length) {
        var matched: Pair<IntRange, Int>? = null
        var matchedMatch: MatchResult? = null
        for ((regex, kind) in patterns) {
            val m = regex.find(text, index) ?: continue
            if (matched == null || m.range.first < matched.first.first) {
                matched = m.range to kind
                matchedMatch = m
            }
        }
        val match = matched ?: break
        val (range, kind) = match
        val m = matchedMatch!!
        if (range.first > index) builder.append(text.substring(index, range.first))
        val inner = m.groupValues[1]
        val start = builder.length
        builder.append(inner)
        val end = builder.length
        when (kind) {
            1 -> {
                builder.addStyle(SpanStyle(color = Am.Accent, textDecoration = TextDecoration.Underline), start, end)
                builder.addStringAnnotation("URL", m.groupValues[2], start, end)
            }
            2 -> builder.addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, end)
            3 -> builder.addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, end)
            4 -> builder.addStyle(SpanStyle(fontFamily = FontFamily.Monospace), start, end)
            5 -> builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, end)
        }
        index = range.last + 1
    }
    if (index < text.length) builder.append(text.substring(index))
    return builder.toAnnotatedString()
}

@Suppress("DEPRECATION")
@Composable
internal fun SocialMarkdown(text: String, baseColor: Color, fontSize: Int = 15) {
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((kind, content) in markdownBlocks(text)) {
            when (kind) {
                MarkdownBlock.Divider -> Box(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Am.FieldHi),
                )
                MarkdownBlock.Code -> Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Am.HomeBg).padding(10.dp),
                ) {
                    Text(content, color = baseColor, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 17.sp)
                }
                MarkdownBlock.Quote -> Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Box(Modifier.width(3.dp).height(20.dp).background(Am.Accent))
                    val annotated = inlineMarkdown(content)
                    ClickableText(
                        annotated,
                        style = TextStyle(color = baseColor.copy(alpha = 0.85f), fontSize = fontSize.sp, fontStyle = FontStyle.Italic, lineHeight = (fontSize + 6).sp),
                        modifier = Modifier.padding(start = 8.dp),
                    ) { offset ->
                        annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.item?.let(uriHandler::openUri)
                    }
                }
                MarkdownBlock.ListItem -> Row(Modifier.fillMaxWidth().padding(start = 4.dp)) {
                    Text("•  ", color = Am.Accent, fontSize = fontSize.sp)
                    val annotated = inlineMarkdown(content.trim())
                    ClickableText(
                        annotated,
                        style = TextStyle(color = baseColor, fontSize = fontSize.sp, lineHeight = (fontSize + 6).sp),
                        modifier = Modifier.weight(1f),
                    ) { offset ->
                        annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.item?.let(uriHandler::openUri)
                    }
                }
                else -> {
                    val (size, bold) = when (kind) {
                        MarkdownBlock.Heading1 -> 19 to true
                        MarkdownBlock.Heading2 -> 17 to true
                        MarkdownBlock.Heading3 -> 15 to true
                        else -> fontSize to false
                    }
                    val annotated = inlineMarkdown(content)
                    val styled = if (bold) {
                        AnnotatedString.Builder(annotated).apply {
                            addStyle(SpanStyle(fontWeight = FontWeight.Bold), 0, annotated.length)
                        }.toAnnotatedString()
                    } else annotated
                    ClickableText(
                        styled,
                        style = TextStyle(color = baseColor, fontSize = size.sp, lineHeight = (size + 6).sp),
                        modifier = Modifier.padding(top = if (kind == MarkdownBlock.Paragraph) 0.dp else 4.dp),
                    ) { offset ->
                        styled.getStringAnnotations("URL", offset, offset).firstOrNull()?.item?.let(uriHandler::openUri)
                    }
                }
            }
        }
    }
}

