package com.purpleninjaradish.sortscan.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.purpleninjaradish.sortscan.MainViewModel
import com.purpleninjaradish.sortscan.collection.CardEntry
import com.purpleninjaradish.sortscan.collection.Condition
import com.purpleninjaradish.sortscan.collection.Finish
import com.purpleninjaradish.sortscan.collection.Languages

@Composable
fun CollectionScreen(viewModel: MainViewModel) {
    val entries by viewModel.collection.entries.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<CardEntry?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val total = entries.sumOf { it.quantity }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(
            "Scanned cards",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 16.dp).semantics { heading() },
        )
        Text("$total cards in ${entries.size} rows", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = viewModel::fillMissingDetails, enabled = entries.isNotEmpty()) { Text("Update details") }
            OutlinedButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) { Text("Clear list") }
        }
        if (entries.isEmpty()) {
            Text(
                "Nothing scanned yet. Cards you scan show up here, ready to export.",
                modifier = Modifier.padding(top = 24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries, key = { it.key }) { entry ->
                EntryRow(entry, onClick = { editing = entry })
                HorizontalDivider()
            }
        }
    }

    editing?.let { entry ->
        EditEntryDialog(
            entry = entry,
            onDismiss = { editing = null },
            onSave = {
                viewModel.collection.update(it)
                editing = null
            },
            onDelete = {
                viewModel.collection.remove(entry.key)
                editing = null
            },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear the whole list?") },
            text = { Text("This removes all $total scanned cards from SortScan. Export them first if you need them. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.collection.clear()
                    confirmClear = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EntryRow(entry: CardEntry, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("${entry.quantity}×", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val details = buildList {
                add(listOf(entry.setCode.uppercase(), entry.collectorNumber).filter { it.isNotEmpty() }.joinToString(" #"))
                if (entry.finish != Finish.NONFOIL) add(entry.finish.label)
                add(entry.condition.short)
                if (entry.language != "en") add(entry.language.uppercase())
                if (entry.priceUsd.isNotEmpty()) add("$" + entry.priceUsd)
            }.filter { it.isNotEmpty() }.joinToString("  ·  ")
            Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EditEntryDialog(
    entry: CardEntry,
    onDismiss: () -> Unit,
    onSave: (CardEntry) -> Unit,
    onDelete: () -> Unit,
) {
    var quantity by remember(entry.key) { mutableStateOf(entry.quantity) }
    var finish by remember(entry.key) { mutableStateOf(entry.finish) }
    var condition by remember(entry.key) { mutableStateOf(entry.condition) }
    var language by remember(entry.key) { mutableStateOf(entry.language) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${entry.setName.ifEmpty { entry.setCode.uppercase() }} #${entry.collectorNumber}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Quantity")
                    OutlinedButton(onClick = { if (quantity > 1) quantity-- }) { Text("−") }
                    Text("$quantity", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = { quantity++ }) { Text("+") }
                }
                ChoiceRow("Finish", Finish.entries.map { it to it.label }, finish) { finish = it }
                ChoiceRow("Condition", Condition.entries.map { it to it.short }, condition) { condition = it }
                ChoiceRow("Language", Languages.codes.map { it to it.uppercase() }, language) { language = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(entry.copy(quantity = quantity, finish = finish, condition = condition, language = language))
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
