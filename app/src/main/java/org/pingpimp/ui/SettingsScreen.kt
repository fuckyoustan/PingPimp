package org.pingpimp.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.ThemeMode

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val log by vm.log.collectAsState()
    val context = LocalContext.current

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.settings_theme) }
        item {
            FlowRow(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemeMode.entries.forEach { m ->
                    ToggleButton(checked = config.theme == m, onCheckedChange = { if (it) vm.setTheme(m) }) {
                        Text(
                            stringResource(
                                when (m) {
                                    ThemeMode.SYSTEM -> R.string.theme_system
                                    ThemeMode.LIGHT -> R.string.theme_light
                                    ThemeMode.DARK -> R.string.theme_dark
                                },
                            ),
                        )
                    }
                }
            }
        }
        item { SwitchRow(R.string.settings_dynamic, null, config.dynamicColor) { vm.setDynamicColor(it) } }
        item { SwitchRow(R.string.settings_background, R.string.settings_background_desc, config.runInBackground) { vm.setRunInBackground(it) } }

        item { SectionHeader(R.string.settings_log) }
        item {
            Row(modifier = Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, vm.exportLog().takeLast(100_000))
                    context.startActivity(Intent.createChooser(send, null))
                }) { Text(stringResource(R.string.log_export)) }
                TextButton(onClick = { vm.clearLog() }) { Text(stringResource(R.string.log_clear)) }
            }
        }
        if (log.isEmpty()) item { ListItem(headlineContent = { Text(stringResource(R.string.log_empty)) }) }
        items(log.takeLast(60).reversed()) { line ->
            Text(
                text = "${line.time.substring(11)} ${line.message}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = if (line.status == org.pingpimp.tweaks.LogStatus.FAILED) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        item { SectionHeader(R.string.settings_about) }
        item { ListItem(headlineContent = { Text(stringResource(R.string.about_text)) }) }
    }
}
