package dev.andkarabiner.app.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.andkarabiner.app.R
import dev.andkarabiner.app.Store
import dev.andkarabiner.engine.Config
import dev.andkarabiner.engine.ConfigParser
import dev.andkarabiner.engine.Severity

/** [original] is null for a profile that has not been saved yet. */
private data class Draft(val original: String?, val name: String, val json: String)

@Composable
fun ProfilesScreen() {
    var draft by remember { mutableStateOf<Draft?>(null) }
    val current = draft
    if (current == null) ProfileList { draft = it } else ProfileEditor(current) { draft = null }
}

private fun freeName(wanted: String): String {
    val taken = Store.settings.profiles.keys
    return if (wanted !in taken) wanted else generateSequence(2) { it + 1 }.map { "$wanted $it" }.first { it !in taken }
}

private fun read(context: Context, uri: Uri): Draft? = runCatching {
    val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
    val file = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    Draft(null, freeName(file?.removeSuffix(".json") ?: "Imported"), text)
}.getOrNull()

@Composable
private fun ProfileList(onEdit: (Draft) -> Unit) {
    val context = LocalContext.current
    val profiles = Store.settings.profiles
    var deleting by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val imported = read(context, uri)
            if (imported != null) onEdit(imported) else Toast.makeText(context, R.string.import_failed, Toast.LENGTH_LONG).show()
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Files saved by browsers often lose the JSON type, so every type is accepted and the content is checked.
            Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.import_file)) }
            OutlinedButton(onClick = { onEdit(Draft(null, freeName("Profile"), Store.EMPTY_PROFILE)) }) {
                Text(stringResource(R.string.new_profile))
            }
        }
        for ((name, json) in profiles) {
            val config = remember(json) { ConfigParser.parse(json) }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Summary(config)
                    Row {
                        TextButton(onClick = { onEdit(Draft(name, name, json)) }) { Text(stringResource(R.string.edit)) }
                        if (profiles.size > 1) {
                            TextButton(onClick = { deleting = name }) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text(stringResource(R.string.delete_question, name)) },
            confirmButton = {
                TextButton(onClick = {
                    Store.deleteProfile(name)
                    deleting = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Summary(config: Config) {
    if (config.manipulators.isEmpty() && config.issues.isEmpty()) {
        Text(stringResource(R.string.no_rules), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text(stringResource(R.string.rules_summary, config.rules.size, config.manipulators.size), style = MaterialTheme.typography.bodyMedium)
    if (config.issues.isEmpty()) {
        Text(stringResource(R.string.no_issues), style = MaterialTheme.typography.bodySmall)
        return
    }
    if (config.hasErrors) Text(stringResource(R.string.issues_left_out), color = MaterialTheme.colorScheme.error)
    for (issue in config.issues.take(20)) {
        Text(
            issue.toString(),
            style = MaterialTheme.typography.bodySmall,
            color = if (issue.severity == Severity.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
    if (config.issues.size > 20) Text("… +${config.issues.size - 20}")
}

@Composable
private fun ProfileEditor(draft: Draft, onClose: () -> Unit) {
    var name by remember { mutableStateOf(draft.name) }
    var json by remember { mutableStateOf(draft.json) }
    val config = remember(json) { ConfigParser.parse(json) }
    val taken = name.trim() != draft.original && name.trim() in Store.settings.profiles
    BackHandler(onBack = onClose)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            name, { name = it }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.name)) },
            singleLine = true,
            isError = taken,
            supportingText = if (taken) ({ Text(stringResource(R.string.name_taken)) }) else null,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = name.isNotBlank() && !taken,
                onClick = {
                    Store.saveProfile(draft.original, name.trim(), json)
                    onClose()
                },
            ) { Text(stringResource(R.string.save)) }
            OutlinedButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
        }
        Summary(config)
        OutlinedTextField(
            json, { json = it }, Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
    }
}
