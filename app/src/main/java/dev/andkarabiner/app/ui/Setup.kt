package dev.andkarabiner.app.ui

import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.andkarabiner.app.R
import dev.andkarabiner.app.RemapService
import dev.andkarabiner.app.Store
import dev.andkarabiner.engine.ConfigParser

private val TITLES = listOf(
    R.string.setup_keyboard_title, R.string.setup_access_title, R.string.setup_rules_title,
    R.string.setup_caps_title, R.string.setup_try_title,
)

/** First-run setup, one step per screen. Every step can be skipped; its state is read from the system, not remembered. */
@Composable
fun SetupScreen() {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val keyboards = rememberConnectedKeyboards()
    val profiles = Store.settings.profiles
    val hasRules = remember(profiles) { profiles.values.any { ConfigParser.parse(it).manipulators.isNotEmpty() } }
    val done = when (step) {
        0 -> keyboards.isNotEmpty()
        1 -> RemapService.running
        2 -> hasRules
        3 -> keyboards.any { it.capsLockIsCtrl }
        else -> false
    }
    val last = step == TITLES.lastIndex
    BackHandler(enabled = step > 0) { step-- }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.setup_step, step + 1, TITLES.size), style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(progress = { (step + 1f) / TITLES.size }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(TITLES[step]), style = MaterialTheme.typography.headlineMedium)
            if (done) Text(stringResource(R.string.setup_done_mark), color = MaterialTheme.colorScheme.primary)
        }
        Box(Modifier.weight(1f)) {
            if (step == 2) {
                Column {
                    Text(stringResource(R.string.setup_rules_body), Modifier.padding(horizontal = 16.dp))
                    ProfilesScreen()
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (step) {
                        0 -> {
                            Text(stringResource(R.string.setup_keyboard_body))
                            for (k in keyboards) Section { Text(k.name, style = MaterialTheme.typography.titleMedium) }
                        }
                        1 -> {
                            Text(stringResource(R.string.setup_access_body))
                            if (!done) AccessibilityHelp()
                        }
                        3 -> CapsStep()
                        else -> TryStep()
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            if (step > 0) TextButton(onClick = { step-- }) { Text(stringResource(R.string.setup_back)) }
            Spacer(Modifier.weight(1f))
            val next: () -> Unit = { if (last) Store.update { it.copy(setupDone = true) } else step++ }
            if (done || last) {
                Button(onClick = next) { Text(stringResource(if (last) R.string.setup_finish else R.string.setup_next)) }
            } else {
                OutlinedButton(onClick = next) { Text(stringResource(R.string.setup_skip)) }
            }
        }
    }
}

/** How to turn the service on, including the block Android puts on apps installed from a file. */
@Composable
internal fun AccessibilityHelp() {
    val context = LocalContext.current
    Button(onClick = { open(context, Settings.ACTION_ACCESSIBILITY_SETTINGS) }) { Text(stringResource(R.string.open_accessibility)) }
    Text(stringResource(R.string.access_denied_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.access_denied_body))
    OutlinedButton(onClick = {
        open(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }) { Text(stringResource(R.string.open_app_info)) }
}

@Composable
private fun CapsStep() {
    val context = LocalContext.current
    Text(stringResource(R.string.setup_caps_body))
    Button(onClick = { open(context, Settings.ACTION_HARD_KEYBOARD_SETTINGS) }) { Text(stringResource(R.string.open_keyboard_settings)) }
}

@Composable
private fun TryStep() {
    var sample by rememberSaveable { mutableStateOf("") }
    Text(stringResource(R.string.setup_try_body))
    OutlinedTextField(sample, { sample = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.try_it)) }, minLines = 3)
}
