package org.pingpimp.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.pingpimp.BuildConfig
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.ThemeMode

/**
 * Settings. The log section works like the WebUI: it only lists options, and
 * pressing Save writes the log file into the Download folder (or the app's
 * external storage on old Androids) — there is no realtime log viewer.
 */
@Composable
fun SettingsScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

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
                    {
                        SwitchRow(R.string.settings_dynamic, null, config.dynamicColor, icon = R.drawable.ic_palette) {
                            vm.setDynamicColor(it)
                        }
                    },
                    {
                        SwitchRow(R.string.settings_background, R.string.settings_background_desc, config.runInBackground, icon = R.drawable.ic_power) {
                            vm.setRunInBackground(it)
                        }
                    },
                ),
            )
        }

        item { SectionHeader(R.string.settings_log) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    {
                        OptionRow(
                            title = R.string.log_save,
                            description = R.string.log_save_desc,
                            icon = R.drawable.ic_save,
                            onClick = {
                                scope.launch {
                                    val path = vm.saveLog(context)
                                    val message = path?.let { context.getString(R.string.log_saved_to, it) }
                                        ?: context.getString(R.string.log_save_failed)
                                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                }
                            },
                            trailingContent = { Chevron() },
                        )
                    },
                    {
                        OptionRow(
                            title = R.string.log_share,
                            description = R.string.log_share_desc,
                            icon = R.drawable.ic_share,
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, vm.exportLog().takeLast(100_000))
                                context.startActivity(Intent.createChooser(send, null))
                            },
                            trailingContent = { Chevron() },
                        )
                    },
                    {
                        OptionRow(
                            title = R.string.log_clear_row,
                            description = R.string.log_clear_desc,
                            icon = R.drawable.ic_delete,
                            onClick = {
                                vm.clearLog()
                                Toast.makeText(context, context.getString(R.string.log_cleared), Toast.LENGTH_SHORT).show()
                            },
                            trailingContent = { Chevron() },
                        )
                    },
                ),
            )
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
                        headlineContent = { Text(stringResource(R.string.about_text, BuildConfig.VERSION_NAME)) },
                    )
                },
            )
        }
    }
}
