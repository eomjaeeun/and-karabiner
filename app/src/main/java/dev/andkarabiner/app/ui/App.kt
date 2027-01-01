package dev.andkarabiner.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.andkarabiner.app.BuildConfig
import dev.andkarabiner.app.EventLog
import dev.andkarabiner.app.Keyboard
import dev.andkarabiner.app.Keyboards
import dev.andkarabiner.app.R
import dev.andkarabiner.app.RemapService
import dev.andkarabiner.app.Store
import dev.andkarabiner.app.direct.Direct

@Composable
fun App() {
    MaterialTheme(colorScheme = appColors()) {
        if (!Store.settings.setupDone) {
            Scaffold { padding ->
                Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) { SetupScreen() }
            }
            return@MaterialTheme
        }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        val tabs = listOf("⌨" to R.string.tab_keyboards, "{ }" to R.string.tab_profiles, "≡" to R.string.tab_log)
        Scaffold(
            bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { i, (icon, label) ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Text(icon) },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
                when (tab) {
                    0 -> KeyboardsScreen()
                    1 -> ProfilesScreen()
                    else -> LogScreen()
                }
            }
        }
    }
}

internal fun open(context: Context, action: String, data: Uri? = null) {
    try {
        context.startActivity(Intent(action, data))
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

@Composable
internal fun rememberConnectedKeyboards(): List<Keyboard> {
    val context = LocalContext.current
    var keyboards by remember { mutableStateOf(Keyboards.connected()) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { keyboards = Keyboards.connected() }
            override fun onInputDeviceRemoved(deviceId: Int) { keyboards = Keyboards.connected() }
            override fun onInputDeviceChanged(deviceId: Int) { keyboards = Keyboards.connected() }
        }
        manager.registerInputDeviceListener(listener, null)
        keyboards = Keyboards.connected()
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return keyboards
}

@Composable
internal fun Section(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(checked, onChange)
    }
}

@Composable
private fun KeyboardsScreen() {
    val context = LocalContext.current
    val settings = Store.settings
    val keyboards = rememberConnectedKeyboards()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        if (!RemapService.running && Direct.status != Direct.Status.ON) {
            Section {
                Text(stringResource(R.string.service_off_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.service_off_body))
                AccessibilityHelp()
            }
        }
        Section {
            SwitchRow(stringResource(R.string.remapping), settings.enabled) { on -> Store.update { it.copy(enabled = on) } }
        }
        DirectSection()
        Text(stringResource(R.string.connected), style = MaterialTheme.typography.titleSmall)
        if (keyboards.isEmpty()) Text(stringResource(R.string.none_connected))
        for (k in keyboards) {
            Section {
                SwitchRow(k.name, settings.keyboard(k.descriptor).enabled) { on ->
                    Store.setKeyboard(k.descriptor) { it.copy(enabled = on) }
                }
                Text("vendor_id ${k.vendorId}, product_id ${k.productId}", style = MaterialTheme.typography.bodySmall)
                ProfilePicker(settings.profileFor(k.descriptor), settings.profiles.keys.toList()) { name ->
                    Store.setKeyboard(k.descriptor) { it.copy(profile = name) }
                }
            }
        }
        Section {
            Text(stringResource(R.string.caps_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.caps_body))
            OutlinedButton(onClick = { open(context, Settings.ACTION_HARD_KEYBOARD_SETTINGS) }) {
                Text(stringResource(R.string.open_keyboard_settings))
            }
        }
        var sample by rememberSaveable { mutableStateOf("") }
        OutlinedTextField(sample, { sample = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.try_it)) }, minLines = 3)
        TextButton(onClick = { Store.update { it.copy(setupDone = false) } }) { Text(stringResource(R.string.setup_again)) }
    }
}

@Composable
private fun ProfilePicker(selected: String, names: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.profile_for, selected) + " ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            for (name in names) {
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    expanded = false
                    onSelect(name)
                })
            }
        }
    }
}

@Composable
private fun LogScreen() {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SwitchRow(stringResource(R.string.record), EventLog.recording) { on ->
            EventLog.recording = on
            Direct.setLogging(on)
            if (on) {
                Keyboards.describeAll().forEach(EventLog::append)
                EventLog.append("${Build.MANUFACTURER} ${Build.MODEL}, API ${Build.VERSION.SDK_INT}, ${BuildConfig.VERSION_NAME}, display ${context.display?.displayId}")
                EventLog.append("accessibility service: ${if (RemapService.running) "connected" else "NOT connected"}")
            }
        }
        Text(stringResource(R.string.record_note), style = MaterialTheme.typography.bodySmall)
        if (EventLog.undelivered > 0) {
            Text(stringResource(R.string.undelivered, EventLog.undelivered), color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(onClick = { EventLog.clear() }) { Text(stringResource(R.string.clear)) }
        LazyColumn(Modifier.fillMaxSize()) {
            items(EventLog.lines) { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
