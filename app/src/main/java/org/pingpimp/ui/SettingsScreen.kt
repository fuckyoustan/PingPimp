package org.pingpimp.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import org.pingpimp.tweaks.LogStatus
import org.pingpimp.tweaks.ThemeMode

@Composable
fun SettingsScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val log by vm.log.collectAsState()
    val context = LocalContext.current

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.settings_theme) }
        item {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenMargin),
            ) {
                ThemeMode.entries.forEachIndexed { index, m ->
                    SegmentedButton(
                        selected = config.theme == m,
                        onClick = { vm.setTheme(m) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                    ) {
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
        item {
            GroupedCard(
                modifier = Modifier.padding(top = 8.dp, start = ScreenMargin, end = ScreenMargin),
                rows = listOf(
                    { SwitchRow(R.string.settings_dynamic, null, config.dynamicColor) { vm.setDynamicColor(it) } },
                    { SwitchRow(R.string.settings_background, R.string.settings_background_desc, config.runInBackground) { vm.setRunInBackground(it) } },
                ),
            )
        }

        item { SectionHeader(R.string.settings_log) }
        item {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, vm.exportLog().takeLast(100_000))
                    context.startActivity(Intent.createChooser(send, null))
                }) { Text(stringResource(R.string.log_export)) }
                TextButton(onClick = { vm.clearLog() }) { Text(stringResource(R.string.log_clear)) }
            }
        }
        if (log.isEmpty()) {
            item {
                GroupedCard(
                    modifier = Modifier.padding(horizontal = ScreenMargin),
                    rows = listOf { GroupedRow(headlineContent = { Text(stringResource(R.string.log_empty)) }) },
                )
            }
        } else {
            items(log.takeLast(60).reversed()) { line ->
                Text(
                    text = "${line.time.substring(11)} ${line.message}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (line.status == LogStatus.FAILED) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
                )
            }
        }

        item { SectionHeader(R.string.settings_about) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf {
                    GroupedRow(
                        leadingContent = {
                            TonalIcon(
                                R.drawable.ic_launcher_foreground,
                                container = MaterialTheme.colorScheme.primaryContainer,
                                content = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.about_text)) },
                    )
                },
            )
        }
    }
}
