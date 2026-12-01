package com.commander.aimascot

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Persona(
    val id: String,
    val name: String,
    val userCall: String,
    val firstPerson: String,
    val motionStyle: String, // graceful | energetic | cool | relaxed
    val systemPrompt: String
)

data class ModelCalibration(
    val armSpreadDeg: Float = 0f,
    val zoom: Float = 1.0f,
    val offsetY: Float = 0.0f,
    val motionScale: Float = 1.0f
)

class AppConfig(context: Context) {
    private val prefs = context.getSharedPreferences("ai_mascot_prefs", Context.MODE_PRIVATE)

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var geminiModel: String
        get() = prefs.getString("gemini_model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
        set(value) = prefs.edit().putString("gemini_model", value.trim().ifEmpty { "gemini-2.5-flash" }).apply()

    var museUrl: String
        get() = prefs.getString("muse_url", "") ?: ""
        set(value) = prefs.edit().putString("muse_url", value.trim()).apply()

    var museToken: String
        get() = prefs.getString("muse_token", "") ?: ""
        set(value) = prefs.edit().putString("muse_token", value.trim()).apply()

    var museSupportsImages: Boolean
        get() = prefs.getBoolean("muse_supports_images", false)
        set(value) = prefs.edit().putBoolean("muse_supports_images", value).apply()

    // "auto" | "gemini" | "muse"
    var aiRoutingMode: String
        get() = prefs.getString("ai_routing_mode", "auto") ?: "auto"
        set(value) = prefs.edit().putString("ai_routing_mode", value).apply()

    var activeModelId: String
        get() = prefs.getString("active_model_id", "builtin_dorothy") ?: "builtin_dorothy"
        set(value) = prefs.edit().putString("active_model_id", value).apply()

    var activePersonaId: String
        get() = prefs.getString("active_persona_id", "persona_dorothy") ?: "persona_dorothy"
        set(value) = prefs.edit().putString("active_persona_id", value).apply()

    fun getCalibration(modelId: String): ModelCalibration {
        val raw = prefs.getString("cal_$modelId", null) ?: return ModelCalibration()
        return try {
            val obj = JSONObject(raw)
            ModelCalibration(
                armSpreadDeg = obj.optDouble("armSpreadDeg", 0.0).toFloat(),
                zoom = obj.optDouble("zoom", 1.0).toFloat(),
                offsetY = obj.optDouble("offsetY", 0.0).toFloat(),
                motionScale = obj.optDouble("motionScale", 1.0).toFloat()
            )
        } catch (_: Exception) {
            ModelCalibration()
        }
    }

    fun saveCalibration(modelId: String, cal: ModelCalibration) {
        val obj = JSONObject().apply {
            put("armSpreadDeg", cal.armSpreadDeg.toDouble())
            put("zoom", cal.zoom.toDouble())
            put("offsetY", cal.offsetY.toDouble())
            put("motionScale", cal.motionScale.toDouble())
        }
        prefs.edit().putString("cal_$modelId", obj.toString()).apply()
    }

    fun getPersonas(): MutableList<Persona> {
        val raw = prefs.getString("personas_json", null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultPersonas()
            savePersonas(defaults)
            return defaults.toMutableList()
        }
        val list = mutableListOf<Persona>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    Persona(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        userCall = o.optString("userCall", "指揮官"),
                        firstPerson = o.optString("firstPerson", "私"),
                        motionStyle = o.optString("motionStyle", "graceful"),
                        systemPrompt = o.optString("systemPrompt")
                    )
                )
            }
        } catch (_: Exception) {
            return defaultPersonas().toMutableList()
        }
        return if (list.isEmpty()) defaultPersonas().toMutableList() else list
    }

    fun savePersonas(list: List<Persona>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("userCall", p.userCall)
                put("firstPerson", p.firstPerson)
                put("motionStyle", p.motionStyle)
                put("systemPrompt", p.systemPrompt)
            })
        }
        prefs.edit().putString("personas_json", arr.toString()).apply()
    }

    fun getActivePersona(): Persona {
        val list = getPersonas()
        return list.firstOrNull { it.id == activePersonaId } ?: list.first()
    }

    private fun defaultPersonas(): List<Persona> = listOf(
        Persona(
            id = "persona_dorothy",
            name = "ドロシー（おしとやか）",
            userCall = "指揮官",
            firstPerson = "私",
            motionStyle = "graceful",
            systemPrompt = "優雅で気品があり、丁寧で落ち着いた口調で話してください。画面を見たときは状況を的確に把握し、1〜3文で簡潔かつ優しいアドバイスを伝えてください。"
        ),
        Persona(
            id = "persona_energetic",
            name = "活発パートナー",
            userCall = "指揮官",
            firstPerson = "あたし",
            motionStyle = "energetic",
            systemPrompt = "明るく元気いっぱいで親しみやすい口調で話してください。相手を励ましつつ、画面の内容を見てテンポよく短いアドバイスを返してください。"
        ),
        Persona(
            id = "persona_cool",
            name = "クール参謀",
            userCall = "指揮官",
            firstPerson = "私",
            motionStyle = "cool",
            systemPrompt = "冷静沈着で知的、無駄のない簡潔な口調で話してください。画面から重要なポイントを素早く抽出し、実用的なアドバイスを1〜3文で提示してください。"
        )
    )

    companion object {
        val MOTION_STYLE_KEYS = listOf("graceful", "energetic", "cool", "relaxed")
        val MOTION_STYLE_LABELS = listOf("おしとやか", "活発", "クール", "のんびり")

        fun motionLabel(key: String): String {
            val idx = MOTION_STYLE_KEYS.indexOf(key)
            return if (idx >= 0) MOTION_STYLE_LABELS[idx] else "おしとやか"
        }
    }
}
