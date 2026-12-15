package com.clipboardx.sync.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clipboardx.core.ClipKind
import com.clipboardx.core.FilterTab
import com.clipboardx.core.SmartSubtype
import com.clipboardx.sync.R
import com.clipboardx.sync.tr

/**
 * Desktop GPUI building blocks (`history/mod.rs`, `history/preview.rs`, AGENTS.md §5) on Compose.
 * Zero borders: depth comes from the bg/window → surface → elevated → code ladder only.
 * Phone sizes are the desktop px scaled ~1.2× for touch.
 */
object CxSize {
    val titleSp = 14.sp // list title (desktop 12px Medium)
    val subSp = 12.sp // subtitle / source (desktop 10px)
    val tabSp = 13.sp // filter strip (desktop 11px)
    val chipSp = 11.sp // header chips (desktop 9px Medium)
    val badgeSp = 10.sp // ^1 quick index (desktop 8.5px mono)
    val bodySp = 13.sp // preview body (desktop 11px)
    val actionSp = 13.sp // bottom actions (desktop 11px)
    val rowHeight = 56.dp // desktop 44px stride
}

/** Desktop `AppIcon` set, converted 1:1 from the SVGs in `assets/icons`. */
enum class AppIcon(@DrawableRes val res: Int) {
    Text(R.drawable.cx_ic_text), Code(R.drawable.cx_ic_code), Link(R.drawable.cx_ic_link), File(R.drawable.cx_ic_file),
    Search(R.drawable.cx_ic_search), Settings(R.drawable.cx_ic_settings), Plus(R.drawable.cx_ic_plus),
    Close(R.drawable.cx_ic_close), Copy(R.drawable.cx_ic_copy), Key(R.drawable.cx_ic_key), Back(R.drawable.cx_ic_arrow_left),
    Shield(R.drawable.cx_ic_shield), External(R.drawable.cx_ic_external), Download(R.drawable.cx_ic_download),
    Upload(R.drawable.cx_ic_upload), Eye(R.drawable.cx_ic_eye), Priv(R.drawable.cx_ic_priv), Bolt(R.drawable.cx_ic_bolt),
    CheckUpdate(R.drawable.cx_ic_check_update), NewVer(R.drawable.cx_ic_new_ver), Pause(R.drawable.cx_ic_pause),
    Clipboard(R.drawable.cx_ic_clipboard), ExpandSidebar(R.drawable.cx_ic_expand_sidebar), CollapseSidebar(R.drawable.cx_ic_collapse_sidebar),
}

@Composable
fun CxIcon(icon: AppIcon, size: Dp, tint: Color, modifier: Modifier = Modifier) {
    Icon(painterResource(icon.res), contentDescription = null, modifier = modifier.size(size), tint = tint)
}

/** Row type glyph (desktop `render_clip_row` left slot). */
fun clipIcon(kind: ClipKind, subtype: SmartSubtype): AppIcon = when (kind) {
    ClipKind.Files -> AppIcon.File
    else -> when (subtype) {
        SmartSubtype.Code, SmartSubtype.Json, SmartSubtype.Jwt -> AppIcon.Code
        SmartSubtype.Url -> AppIcon.Link
        else -> AppIcon.Text
    }
}

/** Kind label and dot color in the preview header (desktop `render_clean_top_meta`). */
@Composable
fun kindLabel(kind: ClipKind, subtype: SmartSubtype): Pair<String, Color> {
    val p = LocalCx.current
    return when (kind) {
        ClipKind.Image -> tr("filter.image") to p.purple
        ClipKind.Files -> tr("filter.files") to p.textSecondary
        ClipKind.Text, ClipKind.RichText -> when (subtype) {
            SmartSubtype.Color -> tr("filter.color") to p.blue
            SmartSubtype.Url -> tr("kind.url") to p.blue
            SmartSubtype.Jwt -> tr("kind.jwt") to p.amber
            SmartSubtype.Json -> "JSON" to p.green
            SmartSubtype.Code -> tr("filter.code") to p.purple
            SmartSubtype.Timestamp -> tr("kind.timestamp") to p.amber
            SmartSubtype.Base64 -> "Base64" to p.purple
            SmartSubtype.Plain -> tr("filter.text") to p.blue
        }
    }
}

@Composable
fun CxDot(color: Color, size: Dp = 7.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

/** Square topbar icon button (desktop `clean_topbar_icon_btn`, 26px radius 7). */
@Composable
fun CxIconButton(
    icon: AppIcon? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalCx.current.textSecondary,
    bg: Color = Color.Transparent,
    vector: ImageVector? = null,
    dot: Color? = null,
    contentDescription: String? = null,
) {
    Box(
        modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(bg).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) CxIcon(icon, 16.dp, tint)
        if (vector != null) Icon(vector, contentDescription, Modifier.size(18.dp), tint = tint)
        if (dot != null) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(7.dp).clip(CircleShape).background(dot))
    }
}

/** Rounded search well (desktop topbar input: bg/input, radius 8, search glyph). */
@Composable
fun CxSearchField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val p = LocalCx.current
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(10.dp)).background(p.bgInput).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CxIcon(AppIcon.Search, 16.dp, p.textMuted)
        Spacer(Modifier.width(9.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, color = p.textMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = p.textPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(p.blue),
                modifier = Modifier.fillMaxWidth().testTag("search"),
            )
        }
        if (value.isNotEmpty()) {
            Icon(Icons.Default.Close, null, Modifier.size(18.dp).clip(CircleShape).clickable { onChange("") }, tint = p.textMuted)
        }
    }
}

/** Filter strip pill: active = bg/selected + accent blue text (desktop tab, radius 7). */
@Composable
fun CxTab(label: String, active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalCx.current
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(if (active) p.bgSelected else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            label,
            fontSize = CxSize.tabSp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            color = if (active) p.blue else p.textMuted,
            maxLines = 1,
        )
    }
}

@Composable
fun CxTabStrip(
    tabs: List<FilterTab>,
    active: FilterTab,
    onPick: (FilterTab) -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (t in tabs) CxTab(tr(t.i18nKey), t == active, { onPick(t) }, Modifier.testTag("tab-${t.key}"))
        }
        trailing()
    }
}

/** Small header chip (desktop `top-*-chip`: px 7 py 2, radius 5, 9px Medium on bg/elevated). */
@Composable
fun CxChip(
    label: String,
    onClick: (() -> Unit)? = null,
    done: Boolean = false,
    bg: Color? = null,
    fg: Color? = null,
    mono: Boolean = false,
    bold: Boolean = false,
) {
    val p = LocalCx.current
    val m = Modifier.clip(RoundedCornerShape(6.dp)).background(bg ?: if (done) p.greenSoft else p.bgElevated)
    Box((if (onClick != null) m.clickable(onClick = onClick) else m).padding(horizontal = 8.dp, vertical = 3.dp)) {
        Text(
            if (done) "$label ✓" else label,
            fontSize = CxSize.chipSp,
            lineHeight = 14.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
            fontFamily = if (mono) MonoFont else null,
            color = fg ?: if (done) p.green else p.textSecondary,
            maxLines = 1,
        )
    }
}

/** `^1`…`^9` quick-index key cap (desktop row badge). */
@Composable
fun QuickIndexBadge(ix: Int) {
    val p = LocalCx.current
    Box(Modifier.clip(RoundedCornerShape(4.dp)).background(p.bgElevated).padding(horizontal = 4.dp, vertical = 1.dp)) {
        Text("^${ix + 1}", fontFamily = MonoFont, fontSize = CxSize.badgeSp, lineHeight = 12.sp, color = p.textMuted)
    }
}

/** Bottom bar text action (desktop `preview-act-*`: px 7 py 4, radius 6). */
@Composable
fun CxTextAction(label: String, color: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(7.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 7.dp)) {
        Text(label, fontSize = CxSize.actionSp, color = color, maxLines = 1)
    }
}

/** Secondary button on bg/elevated (desktop 纯文本 / 打开链接, radius 7). */
@Composable
fun CxSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color? = null,
) {
    val p = LocalCx.current
    Box(
        modifier.alpha(if (enabled) 1f else 0.5f).heightIn(min = 36.dp).clip(RoundedCornerShape(8.dp)).background(p.bgElevated)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = CxSize.actionSp, color = color ?: p.textSecondary, maxLines = 1)
    }
}

/** Primary accent button (desktop 直接粘贴: accent/blue, radius 7, Medium). */
@Composable
fun CxPrimaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = LocalCx.current
    Box(
        modifier.alpha(if (enabled) 1f else 0.5f).heightIn(min = 36.dp).clip(RoundedCornerShape(8.dp)).background(p.blue)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 15.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = CxSize.actionSp, fontWeight = FontWeight.Medium, color = p.onPrimary, maxLines = 1)
    }
}

/** Surface card (desktop preview card / settings content: bg/surface, radius 10–12). */
@Composable
fun CxCard(
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    color: Color = LocalCx.current.bgSurface,
    padding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.clip(RoundedCornerShape(radius)).background(color).padding(padding), content = content)
}

/** Footer strip: hint on the left, status dot + label on the right (desktop bottom bar, 27px). */
@Composable
fun CxFooter(hint: String, status: String, statusColor: Color, modifier: Modifier = Modifier) {
    val p = LocalCx.current
    Row(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(hint, fontSize = 11.sp, color = p.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        CxDot(statusColor, 6.dp)
        Spacer(Modifier.width(5.dp))
        Text(status, fontSize = 11.sp, color = p.textMuted, maxLines = 1, modifier = Modifier.testTag("footer-status"))
    }
}

/** Plain text with the desktop's muted / secondary tones. */
@Composable
fun CxText(text: String, size: TextUnit, color: Color, modifier: Modifier = Modifier, weight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE) {
    Text(text, fontSize = size, color = color, fontWeight = weight, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier)
}
