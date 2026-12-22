package ru.skycare.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ru.skycare.app.ui.theme.LocalStatusColors

/** Карточка раздела: заголовок-надпись и содержимое. */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScopeAlias.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (title.isNotEmpty()) Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

typealias ColumnScopeAlias = androidx.compose.foundation.layout.ColumnScope

enum class StatusTone { OK, WARN, CRIT, NEUTRAL }

@Composable
fun StatusChip(text: String, tone: StatusTone, modifier: Modifier = Modifier) {
    val status = LocalStatusColors.current
    val (fg: Color, bg: Color) = when (tone) {
        StatusTone.OK -> status.ok to status.okContainer
        StatusTone.WARN -> status.warn to status.warnContainer
        StatusTone.CRIT -> status.crit to status.critContainer
        StatusTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceVariant
    }
    Box(
        modifier = modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(text = text, style = MaterialTheme.typography.labelSmall, color = fg)
    }
}

/** Строка «подпись — значение» с выравниванием по правому краю. */
@Composable
fun LabeledRow(label: String, value: String, mono: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = if (mono) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            modifier = Modifier.weight(1.4f),
        )
    }
}

@Composable
fun LoadingRow(text: String = "Запрос к SkyCare API…") {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.padding(2.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Человеческие названия статусов услуги. */
fun statusTitle(status: String): String = when (status) {
    "issued" -> "назначена"
    "redeemed" -> "оказана"
    "completed" -> "закрыта"
    "cancelled" -> "снята"
    "manual_required" -> "Уточните на стойке авиакомпании"
    else -> status
}

fun statusTone(status: String): StatusTone = when (status) {
    "issued" -> StatusTone.OK
    "redeemed" -> StatusTone.OK
    "completed" -> StatusTone.NEUTRAL
    "cancelled" -> StatusTone.CRIT
    "manual_required" -> StatusTone.WARN
    else -> StatusTone.NEUTRAL
}

fun shortTime(iso: String?): String = iso?.substringAfter('T')?.take(5) ?: "—"
