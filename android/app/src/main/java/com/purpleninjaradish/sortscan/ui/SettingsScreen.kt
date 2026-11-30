package com.purpleninjaradish.sortscan.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.purpleninjaradish.sortscan.CatalogState
import com.purpleninjaradish.sortscan.MainViewModel
import com.purpleninjaradish.sortscan.collection.Condition
import com.purpleninjaradish.sortscan.collection.Finish
import com.purpleninjaradish.sortscan.collection.Languages

@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val catalog by viewModel.catalog.collectAsStateWithLifecycle()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })

        Text("Batch defaults", style = MaterialTheme.typography.titleMedium)
        Text(
            "Every card scanned gets these values. Sort a stack by condition first, then set it here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChoiceRow("Finish", Finish.entries.map { it to it.label }, settings.finish) { value ->
            viewModel.updateSettings { it.copy(finish = value) }
        }
        ChoiceRow("Condition", Condition.entries.map { it to it.label }, settings.condition) { value ->
            viewModel.updateSettings { it.copy(condition = value) }
        }
        ChoiceRow("Language", Languages.codes.map { it to Languages.name(it) }, settings.language) { value ->
            viewModel.updateSettings { it.copy(language = value) }
        }

        HorizontalDivider()
        Text("Auto-add confidence: ${(settings.threshold * 100).toInt()}%", style = MaterialTheme.typography.titleMedium)
        Text(
            "Cards scoring below this show as \"Not sure\" and wait for you to tap the right printing.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = settings.threshold,
            onValueChange = { value -> viewModel.updateSettings { it.copy(threshold = value) } },
            valueRange = 0.5f..0.95f,
            modifier = Modifier.semantics { contentDescription = "Auto-add confidence" },
        )

        HorizontalDivider()
        Text("Card catalog", style = MaterialTheme.typography.titleMedium)
        val ready = catalog as? CatalogState.Ready
        Text(
            if (ready != null) "Version ${ready.version}, ${ready.rows} card images, data from ${ready.updatedAt.take(10)}."
            else "Catalog is updating...",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = viewModel::checkForCatalogUpdate, enabled = ready != null) { Text("Check for new cards") }
        Text(
            "Recognition: CollectorVision (Cornelius + Milo models), running on this phone. Card data: Scryfall.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
