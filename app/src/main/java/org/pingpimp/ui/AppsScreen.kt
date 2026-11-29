package org.pingpimp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.pingpimp.AppEntry
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.AppRule
import org.pingpimp.tweaks.TweakConfig

@Composable
fun AppsScreen(vm: MainViewModel, pad: PaddingValues) {
    val apps by vm.apps.collectAsState()
    val config by vm.config.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    val shown = remember(apps, query, showSystem) {
        apps.filter { (showSystem || !it.system) && (query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)) }
    }

    LazyColumn(
        contentPadding = contentPadding(pad),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenMargin)
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.apps_search)) },
                    singleLine = true,
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !showSystem,
                        onClick = { showSystem = false },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) { Text(stringResource(R.string.apps_user)) }
                    SegmentedButton(
                        selected = showSystem,
                        onClick = { showSystem = true },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) { Text(stringResource(R.string.apps_system)) }
                }
            }
        }
        itemsIndexed(shown, key = { _, app -> app.packageName }) { index, app ->
            AppRow(
                app = app,
                config = config,
                index = index,
                count = shown.size,
                onRule = { rule, pkg, on -> vm.setAppRule(rule, pkg, on) },
            )
        }
    }
}

@Composable
private fun AppRow(
    app: AppEntry,
    config: TweakConfig,
    index: Int,
    count: Int,
    onRule: (AppRule, String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin)
            .clip(groupRowShape(index, count))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        GroupedRow(
            headlineContent = { Text(app.label) },
            supportingContent = { Text(app.packageName) },
            trailingContent = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = app.packageName in config.apps(AppRule.ISOLATE),
                        onClick = { onRule(AppRule.ISOLATE, app.packageName, app.packageName !in config.isolated) },
                        label = { Text(stringResource(R.string.apps_block)) },
                    )
                    FilterChip(
                        selected = app.packageName in config.apps(AppRule.BOOST),
                        onClick = { onRule(AppRule.BOOST, app.packageName, app.packageName !in config.boosted) },
                        label = { Text(stringResource(R.string.apps_boost)) },
                    )
                }
            },
        )
    }
}
