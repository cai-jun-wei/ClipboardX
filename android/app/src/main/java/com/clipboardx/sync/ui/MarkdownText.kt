package com.clipboardx.sync.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.clipboardx.core.Markdown
import com.clipboardx.core.Markdown.MdBlock
import com.clipboardx.core.Markdown.MdSpan

/**
 * Renders Markdown (GitHub release notes) with the app theme: body text at normal weight,
 * only headings and `**bold**` spans bold, links clickable (open the browser).
 * Pure Compose `AnnotatedString`s over [Markdown], no third-party renderer.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    fullChangelogLabel: String? = "完整变更记录",
    bodyStyle: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    val blocks = remember(markdown, fullChangelogLabel) { Markdown.parse(markdown, fullChangelogLabel) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val linkStyles = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))
    val codeBg = colors.surfaceVariant
    val body = bodyStyle.copy(fontWeight = FontWeight.Normal, color = colors.onSurface)
    val muted = colors.onSurfaceVariant

    fun annotate(spans: List<MdSpan>): AnnotatedString = buildAnnotatedString {
        for (s in spans) {
            val style = SpanStyle(
                fontWeight = if (s.bold) FontWeight.Bold else null,
                fontStyle = if (s.italic) FontStyle.Italic else null,
                fontFamily = if (s.code) FontFamily.Monospace else null,
                background = if (s.code) codeBg else Color.Unspecified,
                textDecoration = if (s.strike) TextDecoration.LineThrough else null,
            )
            val url = s.url
            if (url != null) {
                withLink(LinkAnnotation.Url(url, linkStyles) { openUrl(context, url) }) { withStyle(style) { append(s.text) } }
            } else {
                withStyle(style) { append(s.text) }
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        blocks.forEachIndexed { index, b ->
            when (b) {
                is MdBlock.Heading -> {
                    val base = when (b.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        annotate(b.spans),
                        style = base.copy(fontWeight = FontWeight.Bold, color = colors.onSurface),
                        modifier = Modifier.padding(top = if (index == 0) 0.dp else 8.dp),
                    )
                }
                is MdBlock.Paragraph -> Text(annotate(b.spans), style = body)
                is MdBlock.Quote -> Text(
                    annotate(b.spans),
                    style = body.copy(color = muted, fontStyle = FontStyle.Italic),
                    modifier = Modifier.padding(start = 12.dp),
                )
                is MdBlock.ListItem -> Row(Modifier.fillMaxWidth().padding(start = (16 * b.depth).dp)) {
                    val bullet = b.marker ?: when (b.depth % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
                    Text(bullet, style = body, modifier = Modifier.widthIn(min = 18.dp).padding(end = 6.dp))
                    Text(annotate(b.spans), style = body, modifier = Modifier.weight(1f))
                }
                is MdBlock.CodeBlock -> Text(
                    b.text,
                    style = body.copy(fontFamily = FontFamily.Monospace),
                    softWrap = false,
                    modifier = Modifier.fillMaxWidth()
                        .background(codeBg, RoundedCornerShape(6.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(8.dp),
                )
                MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 6.dp))
            }
        }
    }
}

private fun openUrl(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
