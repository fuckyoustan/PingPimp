package org.pingpimp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.AppRule

/**
 * The per-app sub-screen (AZenith's AppSettingsScreen pattern): the app's
 * icon, name and package lead, and the boost and block rules follow as whole
 * rows with short, to-the-point descriptions. The list rows stay clean
 * indicators; this is where the rules are actually switched. It owns the whole
 * window: opaque surface, its own large top bar titled with the app's name.
 */
@Composable
fun AppDetailScreen(vm: MainViewModel, pkg: String, onBack: () -> Unit) {
    val apps by vm.apps.collectAsState()
    val appsLoaded by vm.appsLoaded.collectAsState()
    val config by vm.config.collectAsState()
    val status by vm.status.collectAsState()
    val app = remember(pkg, apps) { apps.find { it.packageName == pkg } }
    // Process recreation can land directly on this route, and the list is also
    // dropped when the app goes to the background: reload whenever it is missing.
    LaunchedEffect(pkg, appsLoaded) { if (!appsLoaded) vm.ensureAppsLoaded() }
    val blocked = pkg in config.isolated
    val boosted = pkg in config.boosted

    SubScreenScaffold(
        title = app?.label ?: stringResource(R.string.nav_apps),
        onBack = onBack,
    ) { pad ->
        LazyColumn(contentPadding = contentPadding(pad)) {
            item { AppHeaderCard(app, pkg, blocked, boosted) }
            item {
                GroupedCard(
                    modifier = Modifier.padding(top = CardGap, start = ScreenMargin, end = ScreenMargin),
                    rows = listOf(
                        {
                            SwitchRow(
                                title = R.string.apps_block,
                                description = R.string.apps_block_desc,
                                checked = blocked,
                                enabled = status.ready,
                                icon = R.drawable.ic_close,
                            ) { on ->
                                vm.setAppRule(AppRule.ISOLATE, pkg, on)
                            }
                        },
                        {
                            SwitchRow(
                                title = R.string.apps_boost,
                                description = R.string.apps_boost_desc,
                                checked = boosted,
                                enabled = status.ready,
                                icon = R.drawable.ic_bolt,
                            ) { on ->
                                vm.setAppRule(AppRule.BOOST, pkg, on)
                            }
                        },
                    ),
                )
            }
        }
    }
}

/**
 * The app's identity card: a 72dp icon over the group surface with the label,
 * the package and the same status chips the list rows carry, so what the
 * list promised is what this screen confirms.
 */
@Composable
private fun AppHeaderCard(
    app: org.pingpimp.AppEntry?,
    pkg: String,
    blocked: Boolean,
    boosted: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin)
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(top = 28.dp, bottom = 24.dp, start = 20.dp, end = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (app != null) {
            AppIconImage(app, size = 72.dp)
        } else {
            // Uninstalled or not yet enumerated: a plain tonal placeholder
            // keeps the card's shape until the entry shows up.
            Spacer(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = app?.label ?: pkg,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = pkg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(modifier = Modifier.padding(top = 8.dp)) {
            if (app?.system == true) {
                LabelText(stringResource(R.string.apps_label_system), MaterialTheme.colorScheme.secondary)
            }
            if (blocked) {
                LabelText(stringResource(R.string.apps_label_blocked), MaterialTheme.colorScheme.error)
            }
            if (boosted) {
                LabelText(stringResource(R.string.apps_label_boosted), MaterialTheme.colorScheme.primary)
            }
        }
    }
}
