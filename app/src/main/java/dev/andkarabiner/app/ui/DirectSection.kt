package dev.andkarabiner.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.andkarabiner.app.R
import dev.andkarabiner.app.direct.Direct
import dev.andkarabiner.app.direct.PairingReceiver
import dev.andkarabiner.app.direct.problemText

/** Direct mode: its state, and how to set it up. */
@Composable
internal fun DirectSection() {
    val context = LocalContext.current
    var settingUp by rememberSaveable { mutableStateOf(false) }
    Section {
        Text(stringResource(R.string.direct_title), style = MaterialTheme.typography.titleMedium)
        when (Direct.status) {
            Direct.Status.ON -> {
                Text(stringResource(R.string.direct_on), color = MaterialTheme.colorScheme.primary)
                for (k in Direct.keyboards) {
                    val problem = k.problem
                    Text(
                        when {
                            problem != null -> stringResource(R.string.direct_failed, k.name, problem)
                            k.active -> stringResource(R.string.direct_taken, k.name)
                            else -> stringResource(R.string.direct_waiting, k.name)
                        },
                    )
                }
                Text(stringResource(R.string.direct_keep), style = MaterialTheme.typography.bodySmall)
                SwitchRow(stringResource(R.string.direct_reboot), Direct.startsAfterReboot) { Direct.allowRestart(it) }
                Text(stringResource(R.string.direct_reboot_note), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { Direct.stop() }) { Text(stringResource(R.string.direct_stop)) }
            }
            Direct.Status.WORKING -> Text(stringResource(R.string.direct_working))
            Direct.Status.OFF -> {
                Text(stringResource(R.string.direct_about))
                Direct.problem?.let { Text(context.problemText(it), color = MaterialTheme.colorScheme.error) }
                Direct.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (Direct.paired) Button(onClick = { Direct.start() }) { Text(stringResource(R.string.direct_start)) }
                    if (settingUp) {
                        TextButton(onClick = { settingUp = false }) { Text(stringResource(R.string.direct_close)) }
                    } else {
                        OutlinedButton(onClick = { settingUp = true }) { Text(stringResource(R.string.direct_set_up)) }
                    }
                }
                if (settingUp) PairingSteps()
            }
        }
    }
}

@Composable
private fun PairingSteps() {
    val context = LocalContext.current
    var allowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    Text(stringResource(R.string.direct_step_notify))
    if (allowed) {
        Text(stringResource(R.string.setup_done_mark), color = MaterialTheme.colorScheme.primary)
    } else {
        OutlinedButton(onClick = { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text(stringResource(R.string.direct_allow_notifications)) }
    }
    Text(stringResource(R.string.direct_step_debugging))
    Button(onClick = {
        PairingReceiver.ask(context)
        openWirelessDebugging(context)
    }) { Text(stringResource(R.string.direct_open_debugging)) }
    Text(stringResource(R.string.direct_step_pair))
    Text(stringResource(R.string.direct_code_here), style = MaterialTheme.typography.bodySmall)
    var code by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(R.string.pairing_enter)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    OutlinedButton(onClick = { Direct.pair(code) }, enabled = code.length == 6) { Text(stringResource(R.string.direct_pair)) }
    Text(stringResource(R.string.direct_keep), style = MaterialTheme.typography.bodySmall)
}

private fun openWirelessDebugging(context: Context) {
    // The extras make stock Android's settings scroll to the entry; others ignore them.
    val key = "toggle_adb_wireless"
    val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(":settings:fragment_args_key", key)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
