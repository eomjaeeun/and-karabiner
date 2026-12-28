package dev.andkarabiner.engine

object DefaultProfile {
    val json: String by lazy {
        DefaultProfile::class.java.getResourceAsStream("/default_profile.json")!!.use { it.readBytes().decodeToString() }
    }
}
