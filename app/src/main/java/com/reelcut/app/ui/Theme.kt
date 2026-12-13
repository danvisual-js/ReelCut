package com.reelcut.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Neutral, square-cornered editor look with an evergreen accent. */
object C {
    val Bg = Color(0xFF0B0B0C)
    val Panel = Color(0xFF141416)
    val Raised = Color(0xFF1C1C1F)
    val Line = Color(0xFF2A2A2E)
    val Divider = Color(0xFF1C1C1F)
    val Text = Color(0xFFF5F5F5)
    val Muted = Color(0xFF9B9BA1)
    val Faint = Color(0xFF6E6E75)
    val Green = Color(0xFF1F7A58)
    val GreenBright = Color(0xFF3DBE8B)
    val GreenDim = Color(0xFF14231D)
    val GreenLine = Color(0xFF2E8F68)
    val Danger = Color(0xFFFF8A80)
    val Tints = listOf(0xFF2F3B36, 0xFF3B3430, 0xFF2E3442, 0xFF3A3040, 0xFF33382A, 0xFF3F3A2C, 0xFF2C3A3E, 0xFF3A2E33).map { Color(it) }
}

val Square = RoundedCornerShape(4.dp)

@Composable
fun ReelCutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Green,
            onPrimary = Color.White,
            secondary = C.GreenBright,
            background = C.Bg,
            surface = C.Bg,
            surfaceVariant = C.Raised,
            surfaceContainer = C.Panel,
            surfaceContainerHigh = C.Raised,
            surfaceContainerHighest = C.Raised,
            onSurface = C.Text,
            onSurfaceVariant = C.Muted,
            outline = C.Line,
        ),
    ) {
        // Nothing sits on a Material Surface, so set the default text/icon colour explicitly.
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides C.Text,
            content = content,
        )
    }
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.Text) }
        } else Box(Modifier.width(12.dp))
        Text(title, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
}

/** A square selectable chip: white when chosen, outlined otherwise. */
@Composable
fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = 34.dp)
            .clip(Square)
            .background(if (selected) C.Text else C.Panel)
            .border(1.dp, if (selected) C.Text else C.Line, Square)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) C.Bg else C.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** A tappable row card, green-tinted when on. */
@Composable
fun OptionRow(title: String, detail: String?, on: Boolean, tag: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(Square)
            .background(if (on) C.GreenDim else C.Panel)
            .border(1.dp, if (on) C.GreenLine else C.Divider, Square)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            if (!detail.isNullOrBlank()) Text(detail, color = C.Muted, fontSize = 11.sp)
        }
        if (tag != null) Text(tag, color = if (on) C.GreenBright else C.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.height(48.dp), shape = Square,
        colors = ButtonDefaults.buttonColors(containerColor = C.Green, contentColor = Color.White, disabledContainerColor = C.Raised, disabledContentColor = C.Faint),
    ) { Text(label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
}

@Composable
fun SecondaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, modifier = modifier.height(44.dp), shape = Square,
        border = BorderStroke(1.dp, C.Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = C.Text),
    ) { Text(label, fontWeight = FontWeight.Medium) }
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float> = 0f..1f, onChange: (Float) -> Unit) {
    Column {
        Text(label, color = C.Muted, fontSize = 12.sp)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range,
            colors = SliderDefaults.colors(thumbColor = C.Text, activeTrackColor = C.GreenBright, inactiveTrackColor = C.Line),
        )
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), color = C.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp)
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
    else "%d:%02d".format(total / 60, total % 60)
}

fun formatPrecise(ms: Long): String = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)

fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%d MB".format(bytes / 1_000_000)
    bytes > 0 -> "%d KB".format(bytes / 1000)
    else -> ""
}
