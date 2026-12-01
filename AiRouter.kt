package com.commander.aimascot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AiReply(
    val text: String,
    val emotion: String, // neutral | happy | thinking | surprised | sad | angry
    val gesture: String, // nod | wave | bow | none
    val providerLabel: String
)

class AiRouter(private val config: AppConfig) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val history = ArrayDeque<Pair<String, String>>()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun clearHistory() {
        history.clear()
    }

    suspend fun send(
        userText: String,
        screenshotBase64: String? = null,
        isScreenAdvice: Boolean = false
    ): AiReply = withContext(Dispatchers.IO) {
        val persona = config.getActivePersona()
        val hasImage = !screenshotBase64.isNullOrBlank()
        val mode = config.aiRoutingMode

        val useMuse = when (mode) {
            "muse" -> config.museUrl.isNotBlank() && (!hasImage || config.museSupportsImages)
            "gemini" -> false
            else -> {
                if (isScreenAdvice || hasImage) {
                    config.geminiApiKey.isBlank() && config.museUrl.isNotBlank() && config.museSupportsImages
                } else {
                    config.museUrl.isNotBlank()
                }
            }
        }

        val reply = if (useMuse) {
            callMuseApi(persona, userText, if (config.museSupportsImages) screenshotBase64 else null)
        } else {
            callGeminiApi(persona, userText, screenshotBase64)
        }

        if (history.size >= 12) {
            history.removeFirst()
            history.removeFirst()
        }
        history.addLast("user" to userText)
        history.addLast("model" to reply.text)
        reply
    }

    private fun buildSystemInstruction(persona: Persona): String {
        return """
あなたはスマホの画面端に常駐する3D AIマスコット「${persona.name}」です。
一人称は「${persona.firstPerson}」、相手の呼び方は「${persona.userCall}」にしてください。
性格・口調の指示: ${persona.systemPrompt}

ルール:
- 吹き出しに表示するため、返答は簡潔に1〜3文（おおむね120文字以内）にまとめてください。
- 返答のいちばん先頭に、感情タグを1つだけ付けてください: [happy] [thinking] [surprised] [sad] [angry] [neutral] のいずれか。
- 画面の画像が添付されている場合は、今スマホに映っている内容を自然に踏まえて役立つ一言アドバイスや感想を伝えてください。
        """.trimIndent()
    }

    private fun callGeminiApi(persona: Persona, userText: String, imageBase64: String?): AiReply {
        val apiKey = config.geminiApiKey
        if (apiKey.isBlank()) {
            return AiReply(
                text = "Gemini APIキーが未設定です。アプリの設定画面からAPIキーを入力してくださいね。",
                emotion = "thinking",
                gesture = "nod",
                providerLabel = "未設定"
            )
        }

        val model = config.geminiModel.ifBlank { "gemini-2.5-flash" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

        val contents = JSONArray()
        for ((role, msg) in history) {
            contents.put(JSONObject().apply {
                put("role", role)
                put("parts", JSONArray().put(JSONObject().put("text", msg)))
            })
        }

        val currentParts = JSONArray()
        if (!imageBase64.isNullOrBlank()) {
            currentParts.put(JSONObject().apply {
                put("inlineData", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", imageBase64)
                })
            })
        }
        currentParts.put(JSONObject().put("text", userText))
        contents.put(JSONObject().apply {
            put("role", "user")
            put("parts", currentParts)
        })

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", buildSystemInstruction(persona))))
            })
            put("contents", contents)
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.75)
                put("maxOutputTokens", 300)
            })
        }

        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    return AiReply(
                        text = "Gemini通信エラー (${res.code}): APIキーやモデル名を確認してください。",
                        emotion = "sad",
                        gesture = "none",
                        providerLabel = "Gemini"
                    )
                }
                val root = JSONObject(body)
                val candidates = root.optJSONArray("candidates")
                val rawText = candidates
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    .orEmpty()
                    .trim()

                parseTaggedReply(rawText.ifEmpty { "うまくお返事を作れませんでした。" }, "Gemini")
            }
        } catch (e: Exception) {
            AiReply(
                text = "通信に失敗しました: ${e.localizedMessage ?: "ネットワークを確認してください"}",
                emotion = "sad",
                gesture = "none",
                providerLabel = "Gemini"
            )
        }
    }

    private fun callMuseApi(persona: Persona, userText: String, imageBase64: String?): AiReply {
        val url = config.museUrl
        if (url.isBlank()) {
            return callGeminiApi(persona, userText, imageBase64)
        }

        val payload = JSONObject().apply {
            put("message", userText)
            put("text", userText)
            put("system_prompt", buildSystemInstruction(persona))
            put("persona", persona.name)
            if (!imageBase64.isNullOrBlank()) {
                put("image_base64", imageBase64)
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMedia))

        if (config.museToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${config.museToken}")
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    return AiReply(
                        text = "Muse接続エラー (${res.code}): Tailscale接続やURLを確認してください。",
                        emotion = "sad",
                        gesture = "none",
                        providerLabel = "Muse"
                    )
                }

                val parsed = try {
                    val obj = JSONObject(body)
                    val segs = obj.optJSONArray("segments")
                    if (segs != null && segs.length() > 0) {
                        val sb = StringBuilder()
                        var detectedEmotion = "neutral"
                        for (i in 0 until segs.length()) {
                            val s = segs.optJSONObject(i)
                            if (s != null) {
                                val t = s.optString("text", s.optString("speech", ""))
                                if (t.isNotBlank()) sb.append(t)
                                val em = s.optString("emotion", "")
                                if (em.isNotBlank()) detectedEmotion = em
                            } else {
                                sb.append(segs.optString(i))
                            }
                        }
                        return AiReply(
                            text = sb.toString().ifBlank { body },
                            emotion = normalizeEmotion(detectedEmotion),
                            gesture = "nod",
                            providerLabel = "Muse"
                        )
                    }
                    obj.optString("reply")
                        .ifBlank { obj.optString("text") }
                        .ifBlank { obj.optString("response") }
                        .ifBlank { obj.optString("message") }
                        .ifBlank { obj.optString("detail") }
                        .ifBlank { body }
                } catch (_: Exception) {
                    body
                }

                parseTaggedReply(parsed.trim(), "Muse")
            }
        } catch (e: Exception) {
            AiReply(
                text = "Museに接続できませんでした: ${e.localizedMessage ?: "Tailscaleを確認してください"}",
                emotion = "sad",
                gesture = "none",
                providerLabel = "Muse"
            )
        }
    }

    private fun parseTaggedReply(raw: String, provider: String): AiReply {
        val regex = Regex("^\\[(happy|thinking|surprised|sad|angry|neutral)]\\s*", RegexOption.IGNORE_CASE)
        val match = regex.find(raw)
        val emotion = if (match != null) normalizeEmotion(match.groupValues[1]) else "neutral"
        val cleanText = if (match != null) raw.removeRange(match.range).trim() else raw
        val gesture = when (emotion) {
            "happy" -> "wave"
            "neutral" -> "nod"
            else -> "none"
        }
        return AiReply(cleanText, emotion, gesture, provider)
    }

    private fun normalizeEmotion(raw: String): String {
        return when (raw.lowercase()) {
            "happy", "smile", "joy" -> "happy"
            "thinking", "think" -> "thinking"
            "surprised", "surprise" -> "surprised"
            "sad", "troubled" -> "sad"
            "angry", "mad" -> "angry"
            else -> "neutral"
        }
    }
}
