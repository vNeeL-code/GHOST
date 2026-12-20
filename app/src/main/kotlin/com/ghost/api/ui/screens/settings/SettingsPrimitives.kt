package com.ghost.api.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun SettingsSectionHeader(
    title: String,
    isExpanded: Boolean = true,
    onToggle: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onToggle != null) {
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggle)
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                } else {
                    Modifier.padding(top = 8.dp, bottom = 4.dp)
                }
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF8BB4F6),
            letterSpacing = 1.sp
        )
        if (onToggle != null) {
            Text(
                text = if (isExpanded) "▾" else "▸",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF8BB4F6)
            )
        }
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val alpha = if (enabled) 1f else 0.4f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF141418))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = alpha)
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = Color(0x99FFFFFF).copy(alpha = alpha),
                lineHeight = 15.sp
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF8BB4F6),
                checkedTrackColor = Color(0xFF334B77),
                uncheckedThumbColor = Color(0xFF666666),
                uncheckedTrackColor = Color(0xFF222222),
                disabledCheckedThumbColor = Color(0xFF8BB4F6).copy(alpha = 0.4f),
                disabledCheckedTrackColor = Color(0xFF334B77).copy(alpha = 0.4f),
                disabledUncheckedThumbColor = Color(0xFF666666).copy(alpha = 0.4f),
                disabledUncheckedTrackColor = Color(0xFF222222).copy(alpha = 0.4f)
            )
        )
    }
}

@Composable
internal fun SettingsActionCard(
    title: String,
    subtitle: String,
    isWarning: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val alpha = if (enabled) 1f else 0.4f
    val borderColor = if (isWarning) Color(0xFFF59E0B) else Color(0x1AFFFFFF)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF141418))
            .border(1.dp, borderColor.copy(alpha = alpha), RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = (if (isWarning) Color(0xFFF59E0B) else Color.White).copy(alpha = alpha)
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = Color(0x99FFFFFF).copy(alpha = alpha),
                lineHeight = 15.sp
            )
        }
        Text(
            text = "›",
            fontSize = 20.sp,
            color = (if (isWarning) Color(0xFFF59E0B) else Color(0x66FFFFFF)).copy(alpha = alpha),
            fontWeight = FontWeight.Light
        )
    }
}

@Composable
internal fun SettingsSubmenuToggle(
    icon: String,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1C1C22))
            .clickable { onCheckedChange(!checked) }
            .padding(10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text = icon, fontSize = 16.sp, modifier = Modifier.padding(end = 10.dp))
            Column {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White
                )
                Text(
                    text = subtitle,
                    fontSize = 10.sp,
                    color = Color(0x99FFFFFF),
                    lineHeight = 13.sp
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF8BB4F6),
                checkedTrackColor = Color(0xFF334B77),
                uncheckedThumbColor = Color(0xFF666666),
                uncheckedTrackColor = Color(0xFF222222)
            )
        )
    }
}
