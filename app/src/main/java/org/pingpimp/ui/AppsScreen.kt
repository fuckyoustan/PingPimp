package org.pingpimp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.AppRule

@Composable
fun AppsScreen(vm: MainViewModel, pad: PaddingValues) {
    val apps by vm.apps.collectAsState()
    val config by vm.config.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    val shown = remember(apps, query, showSystem) {
        apps.filter { (showSystem || !it.system) && (query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)) }
    }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.apps_search)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item {
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showSystem, onClick = { showSystem = false }, label = { Text(stringResource(R.string.apps_user)) })
                FilterChip(selected = showSystem, onClick = { showSystem = true }, label = { Text(stringResource(R.string.apps_system)) })
            }
        }
        items(shown, key = { it.packageName }) { app ->
            ListItem(
                headlineContent = { Text(app.label) },
                supportingContent = { Text(app.packageName) },
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = app.packageName in config.apps(AppRule.ISOLATE),
                            onClick = { vm.setAppRule(AppRule.ISOLATE, app.packageName, app.packageName !in config.isolated) },
                            label = { Text(stringResource(R.string.apps_block)) },
                        )
                        FilterChip(
                            selected = app.packageName in config.apps(AppRule.BOOST),
                            onClick = { vm.setAppRule(AppRule.BOOST, app.packageName, app.packageName !in config.boosted) },
                            label = { Text(stringResource(R.string.apps_boost)) },
                        )
                    }
                },
            )
        }
    }
}
