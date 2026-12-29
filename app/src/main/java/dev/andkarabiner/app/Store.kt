package dev.andkarabiner.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

data class KeyboardSetting(val enabled: Boolean = true, val profile: String? = null)

data class Settings(
    val enabled: Boolean = true,
    /** Name to Karabiner JSON, exactly as written or imported. Never empty. */
    val profiles: Map<String, String>,
    /** By [android.view.InputDevice.getDescriptor], which survives reconnecting, unlike the device id. */
    val keyboards: Map<String, KeyboardSetting> = emptyMap(),
    /** Whether the first-run setup was finished or left. */
    val setupDone: Boolean = false,
) {
    fun keyboard(descriptor: String) = keyboards[descriptor] ?: KeyboardSetting()

    /** Keyboards without a (still existing) choice use the first profile. */
    fun profileFor(descriptor: String): String =
        keyboard(descriptor).profile?.takeIf { it in profiles } ?: profiles.keys.first()
}

object Store {
    /** A new installation remaps nothing until the user adds rules. */
    const val EMPTY_PROFILE = "{\n  \"rules\": [\n  ]\n}\n"
    private val initial = Settings(profiles = mapOf("Default" to EMPTY_PROFILE))
    private lateinit var prefs: SharedPreferences
    private val listeners = LinkedHashSet<() -> Unit>()

    var settings by mutableStateOf(initial)
        private set

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        settings = prefs.getString("settings", null)?.let { runCatching { decode(JSONObject(it)) }.getOrNull() }
            ?: initial
    }

    fun update(change: (Settings) -> Settings) {
        settings = change(settings)
        prefs.edit().putString("settings", encode(settings).toString()).apply()
        listeners.forEach { it() }
    }

    fun setKeyboard(descriptor: String, change: (KeyboardSetting) -> KeyboardSetting) =
        update { it.copy(keyboards = it.keyboards + (descriptor to change(it.keyboard(descriptor)))) }

    /** Saves a profile, replacing [oldName] in place and keeping keyboards assigned to it. */
    fun saveProfile(oldName: String?, name: String, json: String) = update { s ->
        val profiles = if (oldName != null && oldName in s.profiles) {
            s.profiles.entries.associate { (k, v) -> if (k == oldName) name to json else k to v }
        } else {
            // The first real profile takes the place of the untouched empty one, so that keyboards start using it.
            s.profiles.filterValues { it != EMPTY_PROFILE } + (name to json)
        }
        s.copy(profiles = profiles, keyboards = s.keyboards.mapValues { (_, k) -> if (k.profile == oldName && oldName != null) k.copy(profile = name) else k })
    }

    fun deleteProfile(name: String) = update { if (it.profiles.size > 1) it.copy(profiles = it.profiles - name) else it }

    fun addListener(listener: () -> Unit) { listeners += listener }
    fun removeListener(listener: () -> Unit) { listeners -= listener }

    private fun encode(s: Settings) = JSONObject().apply {
        put("enabled", s.enabled)
        put("setupDone", s.setupDone)
        put("profiles", org.json.JSONArray().apply {
            for ((name, json) in s.profiles) put(JSONObject().put("name", name).put("json", json))
        })
        put("keyboards", JSONObject().apply {
            for ((id, k) in s.keyboards) put(id, JSONObject().put("enabled", k.enabled).apply { k.profile?.let { put("profile", it) } })
        })
    }

    private fun decode(o: JSONObject): Settings {
        val list = o.getJSONArray("profiles")
        val profiles = LinkedHashMap<String, String>()
        for (i in 0 until list.length()) list.getJSONObject(i).let { profiles[it.getString("name")] = it.getString("json") }
        require(profiles.isNotEmpty())
        val keyboards = o.getJSONObject("keyboards")
        return Settings(
            enabled = o.getBoolean("enabled"),
            setupDone = o.optBoolean("setupDone", true),
            profiles = profiles,
            keyboards = keyboards.keys().asSequence().associateWith { id ->
                val k = keyboards.getJSONObject(id)
                KeyboardSetting(k.getBoolean("enabled"), if (k.has("profile")) k.getString("profile") else null)
            },
        )
    }
}
