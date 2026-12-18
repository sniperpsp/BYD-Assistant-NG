package com.bydassistantng.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bydassistantng.R
import com.bydassistantng.service.WakeNames

/**
 * The name the assistant answers to: one of the presets the offline speech model writes reliably, or one typed in. Shared
 * by the first-time setup and Settings.
 */
@Composable
fun WakeNameSetting(selected: String, onSelect: (String) -> Unit) {
    val custom = WakeNames.PRESETS.keys.none { it.equals(selected, ignoreCase = true) }
    var typed by remember(selected) { mutableStateOf(if (custom) selected else "") }
    SettingRow(
        title = stringResource(R.string.wake_name_title),
        subtitle = stringResource(R.string.wake_name_desc, selected),
        below = {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WakeNames.PRESETS.keys.forEach { name ->
                    FilterChip(
                        selected = name.equals(selected, ignoreCase = true),
                        onClick = { onSelect(name) },
                        label = { Text(name) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(30) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.wake_name_custom)) },
                    modifier = Modifier.weight(1f),
                )
                SettingButton(
                    label = stringResource(R.string.wake_name_use),
                    enabled = typed.isNotBlank() && !typed.trim().equals(selected, ignoreCase = true),
                    onClick = { onSelect(typed.trim()) },
                )
            }
        },
    )
}
