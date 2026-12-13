package app.absentmotion.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.ui.theme.Am

/**
 * Settings-matching building blocks for tool screens: the same 7dp panel
 * cards, 44dp rows, compact type and Lucide-style section captions. Tools
 * migrate to these one at a time; nothing here changes a tool's behaviour.
 */

internal val ToolShape = RoundedCornerShape(7.dp)

@Composable
internal fun ToolCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.padding(horizontal = 6.dp).fillMaxWidth().clip(ToolShape).background(Am.HomePanel), content = content)
}

/** Flat identity card: icon, title and one line about the tool. */
@Composable
internal fun ToolHero(icon: ImageVector, title: String, about: String) {
    ToolCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Am.HomeAccent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(20.dp), tint = Am.HomeAccent) }
            Column(Modifier.padding(start = 12.dp)) {
                Text(title, color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(about, color = Am.HomeDim, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}

/** Small section caption, optionally with a Lucide outline icon. */
@Composable
internal fun ToolCaption(text: String, icon: ImageVector? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 9.dp, end = 9.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(13.dp), tint = Am.HomeAccent)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun ToolRow(title: String, value: String? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 15.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = Am.HomeInk, fontSize = 13.sp)
        if (value != null) Text(value, color = Am.HomeMid, fontSize = 13.sp, maxLines = 1)
    }
}

/** Single-choice row with the settings' radio dot on the right. */
@Composable
internal fun ToolRadioRow(title: String, about: String? = null, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (about == null) 44.dp else 56.dp).alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 15.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Am.HomeInk, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            if (about != null) Text(about, color = Am.HomeDim, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Box(
            Modifier.size(20.dp).clip(CircleShape).then(
                if (selected) Modifier.background(Am.HomeAccent) else Modifier.border(1.5.dp, Am.HomeLine, CircleShape),
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).clip(CircleShape).background(Am.OnAccent))
        }
    }
}

/** Segmented choice in the settings row language (one selected pill). */
@Composable
internal fun ToolSegments(options: List<String>, selected: Int, enabled: Boolean, onPick: (Int) -> Unit) {
    ToolCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEachIndexed { i, option ->
                val on = i == selected
                Box(
                    Modifier.weight(1f).height(34.dp).alpha(if (enabled) 1f else 0.45f)
                        .clip(RoundedCornerShape(6.dp)).background(if (on) Am.HomeAccent else Am.HomeLine)
                        .clickable(enabled = enabled) { onPick(i) },
                    contentAlignment = Alignment.Center,
                ) { Text(option, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
            }
        }
    }
}

/** Label + inline text field, sized like the settings Discord token row. */
@Composable
internal fun ToolFieldRow(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 15.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.width(170.dp).clip(RoundedCornerShape(8.dp)).background(Am.PanelInset).padding(horizontal = 10.dp, vertical = 8.dp)) {
            BasicTextField(
                value, onChange, enabled = enabled, singleLine = true,
                textStyle = TextStyle(color = Am.OnDark, fontSize = 13.sp),
                cursorBrush = SolidColor(Am.Accent), modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** A tappable row that runs an action (settings "Link" row style). */
@Composable
internal fun ToolActionRow(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 15.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = Am.HomeAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun ToolNote(text: String) {
    ToolCard {
        Text(text, Modifier.padding(horizontal = 15.dp, vertical = 10.dp), color = Am.HomeDim, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

@Composable
internal fun ToolGap(height: androidx.compose.ui.unit.Dp = 10.dp) = Spacer(Modifier.height(height))
