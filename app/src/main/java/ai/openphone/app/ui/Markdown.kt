package ai.openphone.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Minimal markdown renderer for chat messages: fenced code blocks, headings,
 * bullets, blockquotes and inline `code` / **bold** / *italic*.
 * Not a full CommonMark implementation — deliberately small.
 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val blocks = splitBlocks(text)
    androidx.compose.foundation.layout.Column(modifier = modifier.fillMaxWidth()) {
        for (block in blocks) {
            when (block) {
                is Block.Code -> CodeBlock(block.code, block.language)
                is Block.Text -> TextBlock(block.text)
            }
        }
    }
}

private sealed interface Block {
    data class Code(val code: String, val language: String?) : Block
    data class Text(val text: String) : Block
}

private fun splitBlocks(md: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = md.lines()
    var i = 0
    val textBuf = StringBuilder()
    fun flushText() {
        if (textBuf.isNotBlank()) out += Block.Text(textBuf.toString().trimEnd())
        textBuf.setLength(0)
    }
    while (i < lines.size) {
        val line = lines[i]
        val fence = Regex("^```(\\w*)\\s*$").find(line)
        if (fence != null) {
            flushText()
            val lang = fence.groupValues[1].ifBlank { null }
            val code = StringBuilder()
            i++
            while (i < lines.size && !Regex("^```\\s*$").matches(lines[i])) {
                code.append(lines[i]).append('\n')
                i++
            }
            out += Block.Code(code.toString().trimEnd(), lang)
            i++ // skip closing fence
            continue
        }
        textBuf.append(line).append('\n')
        i++
    }
    flushText()
    return out
}

@Composable
private fun CodeBlock(code: String, language: String?) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(MaterialTheme.shapes.medium),
        // mobile-agent code-block: bg-secondary (#2E3135 dark) with border
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        SelectionContainer {
            Text(
                text = code,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun TextBlock(text: String) {
    for (rawLine in text.lines()) {
        val line = rawLine.trimEnd()
        when {
            line.isBlank() -> androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 4.dp))
            line.startsWith("### ") -> Line(line.removePrefix("### "), 15, FontWeight.SemiBold)
            line.startsWith("## ") -> Line(line.removePrefix("## "), 17, FontWeight.Bold)
            line.startsWith("# ") -> Line(line.removePrefix("# "), 20, FontWeight.Bold)
            line.startsWith("> ") -> Line(line.removePrefix("> "), 14, FontWeight.Normal, italic = true, color = MaterialTheme.colorScheme.onSurfaceVariant)
            line.startsWith("- ") || line.startsWith("* ") -> BulletLine(line.drop(2))
            Regex("^\\d+\\. ").containsMatchIn(line) -> {
                val idx = line.indexOf(". ")
                Line("${line.take(idx + 1)} ${line.drop(idx + 2)}", 14, FontWeight.Normal)
            }
            else -> Line(line, 14, FontWeight.Normal)
        }
    }
}

@Composable
private fun BulletLine(text: String) {
    androidx.compose.foundation.layout.Row(modifier = Modifier.padding(start = 4.dp)) {
        Text("•  ", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
        Line(text, 14, FontWeight.Normal)
    }
}

@Composable
private fun Line(
    text: String,
    size: Int,
    weight: FontWeight,
    italic: Boolean = false,
    color: Color = Color.Unspecified,
) {
    SelectionContainer {
        Text(
            text = renderInline(text),
            fontSize = size.sp,
            fontWeight = weight,
            fontStyle = if (italic) androidx.compose.ui.text.font.FontStyle.Italic else null,
            color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else color,
            lineHeight = (size + 6).sp,
        )
    }
}

private val inlinePattern = Regex("(`[^`]+`)|(\\*\\*[^*]+\\*\\*)|(\\*[^*]+\\*)|(__[^_]+__)|(_[^_]+_)")

private fun renderInline(text: String) = buildAnnotatedString {
    var last = 0
    for (m in inlinePattern.findAll(text)) {
        append(text.substring(last, m.range.first))
        val token = m.value
        when {
            token.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = Color(0xFFFFC078))) {
                append(token.removePrefix("`").removeSuffix("`"))
            }
            token.startsWith("**") || token.startsWith("__") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                append(token.drop(2).dropLast(2))
            }
            else -> withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) {
                append(token.drop(1).dropLast(1))
            }
        }
        last = m.range.last + 1
    }
    append(text.substring(last))
}
