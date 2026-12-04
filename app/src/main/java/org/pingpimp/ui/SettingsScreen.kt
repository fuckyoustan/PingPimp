package org.pingpimp.ui

import androidx.annotation.StringRes
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import org.pingpimp.BuildConfig
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.UninstallRestoreResult
import org.pingpimp.tweaks.BannerStore
import org.pingpimp.tweaks.Language
import org.pingpimp.tweaks.ThemeMode

/**
 * Settings. Personalization groups the theme picker and the language
 * picker under one card (AZenith names the same section Personalization);
 * Appearance below it mirrors the WebUI: a custom banner with Upload/Reset
 * actions, the floating navigation bar toggle and dynamic color. The log
 * section works like the WebUI: it only lists options, and pressing Save
 * writes the log file into the Download folder (or the app's external
 * storage on old Androids) — there is no realtime log viewer. When the
 * device's media store refuses the write, the system save dialog takes
 * over so the log still lands somewhere the user can reach it. The About
 * card is a single row: tapping it pushes the About sub-screen, AZenith's
 * own pattern, where the app identity, links and maintainer live.
 */
@Composable
fun SettingsScreen(vm: MainViewModel, onOpenAbout: () -> Unit, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showUninstallConfirm by remember { mutableStateOf(false) }
    var uninstallRunning by remember { mutableStateOf(false) }

    // Last-resort save path: the system save dialog always writes wherever
    // the user points it, whatever the MediaStore thinks of direct writes.
    val savePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            scope.launch {
                val message = if (vm.writeLogTo(context, uri)) {
                    context.getString(R.string.log_saved_to, vm.savedName(context, uri))
                } else {
                    context.getString(R.string.log_save_failed)
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val message = when (vm.setCustomBanner(context, uri, resolveImageExt(context, uri))) {
                    BannerStore.Result.OK -> context.getString(R.string.banner_updated)
                    BannerStore.Result.TOO_LARGE -> context.getString(R.string.banner_too_large)
                    BannerStore.Result.BAD_FORMAT -> context.getString(R.string.banner_bad_format)
                    BannerStore.Result.FAILED -> context.getString(R.string.banner_failed)
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    if (showUninstallConfirm) {
        AlertDialog(
            onDismissRequest = { if (!uninstallRunning) showUninstallConfirm = false },
            title = { Text(stringResource(R.string.uninstall_confirm_title)) },
            text = { Text(stringResource(R.string.uninstall_confirm_message)) },
            confirmButton = {
                TextButton(
                    enabled = !uninstallRunning,
                    onClick = {
                        uninstallRunning = true
                        scope.launch {
                            when (vm.restoreBeforeUninstall()) {
                                UninstallRestoreResult.SUCCESS -> {
                                    showUninstallConfirm = false
                                    val delete = Intent(Intent.ACTION_DELETE, Uri.parse("package:${context.packageName}"))
                                    runCatching { context.startActivity(delete) }.onFailure {
                                        Toast.makeText(context, context.getString(R.string.uninstall_launch_failed), Toast.LENGTH_LONG).show()
                                    }
                                }
                                UninstallRestoreResult.ROOT_REQUIRED -> Toast.makeText(context, context.getString(R.string.uninstall_root_required), Toast.LENGTH_LONG).show()
                                UninstallRestoreResult.STOP_FAILED -> Toast.makeText(context, context.getString(R.string.uninstall_stop_failed), Toast.LENGTH_LONG).show()
                                UninstallRestoreResult.RESTORE_FAILED -> Toast.makeText(context, context.getString(R.string.uninstall_restore_failed), Toast.LENGTH_LONG).show()
                            }
                            uninstallRunning = false
                        }
                    },
                ) { Text(stringResource(if (uninstallRunning) R.string.uninstall_working else R.string.settings_uninstall)) }
            },
            dismissButton = {
                TextButton(enabled = !uninstallRunning, onClick = { showUninstallConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    LazyColumn(contentPadding = contentPadding(pad)) {
        // Personalization (AZenith's own grouping): the theme picker first,
        // the language picker directly beneath it.
        item { SectionHeader(R.string.settings_personalization) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    {
                        SheetListRow(
                            title = R.string.settings_theme,
                            icon = R.drawable.ic_palette,
                            current = config.theme,
                            entries = ThemeMode.entries.map { m ->
                                m to stringResource(
                                    when (m) {
                                        ThemeMode.SYSTEM -> R.string.theme_system
                                        ThemeMode.LIGHT -> R.string.theme_light
                                        ThemeMode.DARK -> R.string.theme_dark
                                    },
                                )
                            },
                            onPick = { vm.setTheme(it) },
                            description = R.string.settings_theme_desc,
                        )
                    },
                    {
                        SheetListRow(
                            title = R.string.settings_language,
                            icon = R.drawable.ic_translate,
                            sheetTitle = stringResource(R.string.language_title),
                            current = config.language,
                            entries = Language.OPTIONS.map { tag -> tag to stringResource(languageLabel(tag)) },
                            description = R.string.settings_language_desc,
                            onPick = { tag ->
                                if (tag != config.language) {
                                    vm.setLanguage(tag)
                                    // API 33+: the system recreates the activity itself.
                                    if (Build.VERSION.SDK_INT < 33) (context as? Activity)?.recreate()
                                }
                            },
                        )
                    },
                ),
            )
        }

        item { SectionHeader(R.string.settings_appearance) }
        item {
            GroupedCard(
                modifier = Modifier.padding(top = 8.dp, start = ScreenMargin, end = ScreenMargin),
                rows = listOf(
                    {
                        // The banner option and its Upload/Reset actions form
                        // one block: no divider between them, only a single
                        // one separating the banner section from the rows below.
                        Column {
                            OptionRow(
                                title = R.string.settings_banner,
                                description = R.string.settings_banner_desc,
                                icon = R.drawable.ic_image,
                            )
                            BannerActions(
                                onUpload = { bannerPicker.launch("image/*") },
                                onReset = {
                                    vm.resetCustomBanner(context)
                                    Toast.makeText(context, context.getString(R.string.banner_reset_done), Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    },
                    {
                        SwitchRow(
                            R.string.settings_floating_nav,
                            R.string.settings_floating_nav_desc,
                            config.floatingNav,
                            icon = R.drawable.ic_navbar,
                        ) {
                            vm.setFloatingNav(it)
                        }
                    },
                    {
                        SwitchRow(
                            R.string.settings_dynamic,
                            R.string.settings_dynamic_desc,
                            config.dynamicColor,
                            icon = R.drawable.ic_palette,
                        ) {
                            vm.setDynamicColor(it)
                        }
                    },
                    {
                        SwitchRow(
                            R.string.settings_background,
                            R.string.settings_background_desc,
                            config.runInBackground,
                            icon = R.drawable.ic_power,
                        ) {
                            vm.setRunInBackground(it)
                        }
                    },
                    {
                        SwitchRow(
                            R.string.settings_hide_notif,
                            R.string.settings_hide_notif_desc,
                            config.hideNotification,
                            icon = R.drawable.ic_close,
                        ) {
                            vm.setHideNotification(it)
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
                                    if (path != null) {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.log_saved_to, path),
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    } else {
                                        // MediaStore refused; the system save
                                        // dialog decides the destination.
                                        savePicker.launch("PingPimp.log")
                                    }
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
                                scope.launch {
                                    val file = vm.prepareSharedLog(context)
                                    if (file == null) {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.log_save_failed),
                                            Toast.LENGTH_LONG,
                                        ).show()
                                        return@launch
                                    }
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file,
                                    )
                                    val send = Intent(Intent.ACTION_SEND)
                                        .setType("text/plain")
                                        .putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    context.startActivity(
                                        Intent.createChooser(send, null)
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    )
                                }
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

        item { SectionHeader(R.string.settings_uninstall) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf({
                    OptionRow(
                        title = R.string.settings_uninstall,
                        description = R.string.settings_uninstall_desc,
                        icon = R.drawable.ic_delete,
                        onClick = { showUninstallConfirm = true },
                        trailingContent = { Chevron() },
                    )
                }),
            )
        }

        // About, AZenith-style: one row pushes the About sub-screen, which
        // carries the app identity card, the license and source links and
        // the maintainer card of its own.
        item { SectionHeader(R.string.settings_about) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    {
                        GroupedRow(
                            headlineContent = {
                                Text(
                                    text = stringResource(R.string.about_pingpimp),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            },
                            supportingContent = {
                                Text(stringResource(R.string.about_version_format, BuildConfig.VERSION_NAME))
                            },
                            leadingContent = { OptionIcon(R.drawable.ic_info) },
                            trailingContent = { Chevron() },
                            onClick = onOpenAbout,
                        )
                    }
                ),
            )
        }
    }
}

/** String resource holding each language picker entry's display name. */
@StringRes
private fun languageLabel(tag: String): Int = when (tag) {
    Language.SYSTEM -> R.string.language_system
    "en" -> R.string.language_en
    "id" -> R.string.language_id
    "ar" -> R.string.language_ar
    "ja" -> R.string.language_ja
    "ru" -> R.string.language_ru
    "ms" -> R.string.language_ms
    "th" -> R.string.language_th
    else -> R.string.language_system
}

/* --------------------------------------------------- About sub-screen */

// The About content itself (banner card, license and source rows, the
// maintainer card) lives in AboutScreen.kt, pushed as a sub-screen when
// the row above is tapped.

/** The WebUI module-tab pair (Zygisk / Native style): Upload and Reset side by side. */
@Composable
private fun BannerActions(onUpload: () -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SegmentTabButton(
            text = stringResource(R.string.banner_upload),
            selected = false,
            onClick = onUpload,
            side = SegmentSide.FIRST,
            modifier = Modifier.weight(1f),
        )
        SegmentTabButton(
            text = stringResource(R.string.banner_reset),
            selected = false,
            onClick = onReset,
            side = SegmentSide.LAST,
            modifier = Modifier.weight(1f),
        )
    }
}

/** File extension for a picked image: from the MIME type, else the file name. */
private fun resolveImageExt(context: Context, uri: Uri): String? {
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    return when (mime) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> uri.lastPathSegment
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it in BannerStore.EXTENSIONS }
    }
}
