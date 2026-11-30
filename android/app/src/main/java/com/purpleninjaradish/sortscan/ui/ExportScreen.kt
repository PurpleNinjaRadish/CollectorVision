package com.purpleninjaradish.sortscan.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.purpleninjaradish.sortscan.MainViewModel
import com.purpleninjaradish.sortscan.export.Destination
import com.purpleninjaradish.sortscan.export.Destinations
import com.purpleninjaradish.sortscan.export.ExportFormat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val entries by viewModel.collection.entries.collectAsStateWithLifecycle()
    val total = entries.sumOf { it.quantity }
    var pendingSave by remember { mutableStateOf<ExportFormat?>(null) }

    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val format = pendingSave
        pendingSave = null
        if (uri != null && format != null) writeTo(context, uri, viewModel.exportText(format), viewModel)
    }
    val saveText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val format = pendingSave
        pendingSave = null
        if (uri != null && format != null) writeTo(context, uri, viewModel.exportText(format), viewModel)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Export", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(
            if (total == 0) "Scan some cards first. Each export includes every card on the Cards tab."
            else "$total cards ready. Each export includes every card on the Cards tab.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Destinations.all.forEach { destination ->
            DestinationCard(
                destination = destination,
                enabled = total > 0,
                onShare = { share(context, destination.format, viewModel.exportText(destination.format)) },
                onSave = {
                    pendingSave = destination.format
                    val name = fileName(destination.format)
                    if (destination.format.extension == "csv") saveCsv.launch(name) else saveText.launch(name)
                },
                onCopy = {
                    clipboard.setText(AnnotatedString(viewModel.exportText(destination.format)))
                    viewModel.showMessage("Copied $total cards as a text list.")
                },
                onOpenSite = { url -> open(context, url) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DestinationCard(
    destination: Destination,
    enabled: Boolean,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
    onOpenSite: (String) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(destination.title, style = MaterialTheme.typography.titleMedium)
            Text(destination.howTo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onShare, enabled = enabled) { Text("Share") }
                OutlinedButton(onClick = onSave, enabled = enabled) { Text("Save file") }
                if (destination.format == ExportFormat.TEXT_LIST) {
                    OutlinedButton(onClick = onCopy, enabled = enabled) { Text("Copy") }
                }
                destination.siteUrl?.let { url ->
                    OutlinedButton(onClick = { onOpenSite(url) }) { Text("Open ${destination.title.substringBefore(" ")}") }
                }
            }
        }
    }
}

private fun fileName(format: ExportFormat): String {
    val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
    return "sortscan-${format.fileStem}-$stamp.${format.extension}"
}

private fun share(context: Context, format: ExportFormat, content: String) {
    val directory = File(context.cacheDir, "exports").apply { mkdirs() }
    directory.listFiles()?.forEach { it.delete() }
    val file = File(directory, fileName(format))
    file.writeText(content, Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_SEND)
        .setType(format.mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, file.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Send ${file.name}"))
}

private fun writeTo(context: Context, uri: Uri, content: String, viewModel: MainViewModel) {
    runCatching {
        context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
    }.onSuccess { viewModel.showMessage("File saved.") }
        .onFailure { viewModel.showMessage("Couldn't save the file: ${it.message}") }
}

private fun open(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (error: ActivityNotFoundException) {
        android.widget.Toast.makeText(context, "No browser found to open $url", android.widget.Toast.LENGTH_LONG).show()
    }
}
