package org.pingpimp.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import org.pingpimp.BuildConfig
import org.pingpimp.R

/* ------------------------------------------------------- About links */

private const val ABOUT_SOURCE_URL = "https://github.com/fuckyoustan/PingPimp"
private const val ABOUT_LICENSE_URL = "https://github.com/fuckyoustan/PingPimp/blob/main/LICENSE"
private const val ABOUT_MAINTAINER_GITHUB = "https://github.com/fuckyoustan"
private const val ABOUT_MAINTAINER_AVATAR = "https://github.com/fuckyoustan.png"
private const val ABOUT_GROUP_WEB = "https://t.me/EverythingAboutArchiveGroup"
private const val ABOUT_GROUP_APP = "tg://resolve?domain=EverythingAboutArchiveGroup"
private const val ABOUT_CHANNEL_WEB = "https://t.me/EverythingAboutArchive"
private const val ABOUT_CHANNEL_APP = "tg://resolve?domain=EverythingAboutArchive"

/**
 * The About sub-screen (AZenith's AboutScreen.kt, upstream subscreen flow):
 * Settings opens it with a single row, and it carries everything that used to
 * sit inline on the Settings tab — the banner card with the app's identity and
 * community buttons, the Sumber section with the license and source rows, and
 * the maintainer card — so the Settings tab itself stays a list of options. It
 * owns the whole window: opaque surface, its own top bar with the back arrow.
 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    SubScreenScaffold(
        title = stringResource(R.string.settings_about),
        onBack = onBack,
    ) { pad ->
        LazyColumn(contentPadding = contentPadding(pad)) {
            item { AboutHeaderCard() }
            item { SectionHeader(R.string.about_sources) }
            item {
                GroupedCard(
                    modifier = Modifier.padding(horizontal = ScreenMargin),
                    rows = listOf(
                        {
                            OptionRow(
                                title = R.string.about_license,
                                description = R.string.about_license_desc,
                                icon = R.drawable.ic_lock,
                                onClick = { context.openUri(ABOUT_LICENSE_URL) },
                                trailingContent = { Chevron() },
                            )
                        },
                        {
                            OptionRow(
                                title = R.string.about_source,
                                description = R.string.about_source_desc,
                                icon = R.drawable.ic_code,
                                onClick = { context.openUri(ABOUT_SOURCE_URL) },
                                trailingContent = { Chevron() },
                            )
                        },
                    ),
                )
            }

            item { SectionHeader(R.string.about_maintainer) }
            item {
                GroupedCard(
                    modifier = Modifier.padding(horizontal = ScreenMargin),
                    rows = listOf { MaintainerRow() },
                )
            }
        }
    }
}

/**
 * AZenith's About banner (upstream AboutScreen.kt): the app's own icon at
 * 96dp over the group surface, its name and version centered beneath, and
 * the two community buttons right below — the Telegram group fills with the
 * primary container, the channel outlines.
 */
@Composable
private fun AboutHeaderCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin)
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(top = 28.dp, bottom = 24.dp, start = 20.dp, end = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AsyncImage(
            model = R.mipmap.ic_launcher,
            contentDescription = stringResource(R.string.cd_app_icon),
            modifier = Modifier
                .size(96.dp)
                .clip(RoundedCornerShape(24.dp)),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.about_version_format, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(20.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = { context.openUri(ABOUT_GROUP_APP, ABOUT_GROUP_WEB) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_telegram),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.about_telegram_group))
            }
            OutlinedButton(
                onClick = { context.openUri(ABOUT_CHANNEL_APP, ABOUT_CHANNEL_WEB) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_telegram),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.about_telegram_channel))
            }
        }
    }
}

/**
 * The maintainer row, AZenith-style: the live GitHub profile photo on the
 * left (the bundled dev avatar covers the load window and offline starts),
 * the handle with its role, and GitHub / Telegram link buttons on the
 * right.
 */
@Composable
private fun MaintainerRow() {
    val context = LocalContext.current
    GroupedRow(
        headlineContent = {
            Text(
                text = stringResource(R.string.dev_username),
                fontWeight = FontWeight.SemiBold,
            )
        },
        supportingContent = { Text(stringResource(R.string.about_maintainer_role)) },
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape),
            ) {
                AsyncImage(
                    model = ABOUT_MAINTAINER_AVATAR,
                    contentDescription = stringResource(R.string.cd_maintainer_photo),
                    placeholder = painterResource(R.drawable.dev_avatar),
                    error = painterResource(R.drawable.dev_avatar),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { context.openUri(ABOUT_MAINTAINER_GITHUB) }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = stringResource(R.string.cd_github),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = { context.openUri(ABOUT_CHANNEL_APP, ABOUT_CHANNEL_WEB) }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_telegram),
                        contentDescription = stringResource(R.string.cd_telegram),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
    )
}

/** Opens [uri], falling back to [fallback] when no handler takes it. */
private fun android.content.Context.openUri(uri: String, fallback: String? = null) {
    val tryOpen: (String) -> Boolean = { target ->
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
            true
        }.getOrDefault(false)
    }
    if (!tryOpen(uri) && fallback != null) tryOpen(fallback)
}
