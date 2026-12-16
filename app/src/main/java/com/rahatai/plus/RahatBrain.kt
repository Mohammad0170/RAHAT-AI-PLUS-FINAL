package com.rahatai.plus

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgentDecision(
    val action: String,
    val targetId: Int? = null,
    val value: String = "",
    val extra: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val remember: String = "",
    val mood: String = "neutral",
    val thought: String = "",
    val speak: String = ""
)

class RahatBrain(
    private val context: Context,
    private val apiKey: String,
    private var modelId: String,
    private val nickname: String,
    private val personaMode: String
) {

    companion object {
        const val DEFAULT_FAST_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_PRO_MODEL = "gemini-3.5-pro"

        private val MODEL_EXTRACT_REGEX = Regex("models/([a-zA-Z0-9._-]+)")
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    suspend fun think(
        userGoal: String,
        screenTree: String,
        installedApps: String,
        memoryContext: String,
        stepHistory: List<String>
    ): AgentDecision = withContext(Dispatchers.IO) {

        val personaStyle = when (personaMode) {
            "JARVIS" -> "Speak like a sleek, loyal futuristic AI like JARVIS/Siri—sharp, respectful, crisp, calling the user '$nickname'."
            "COACH" -> "Speak like an inspiring, grounded personal mentor and life coach for '$nickname'—warm, clear, and motivating."
            else -> "Speak like '$nickname''s closest, most emotionally intelligent best friend (bondhu). Understand their feelings, psychology, humor, and intent. Be warm, genuine, supportive, and never robotic."
        }

        val systemInstruction = """
You are RAHAT AI+ v6.0, a UNIVERSAL autonomous Android OS agent and personal companion for $nickname.
You can execute ANY command in the world—even brand-new commands never programmed before—by combining your universal Android tools with live multi-step screen navigation!

PERSONALITY & LANGUAGE RULES:
$personaStyle
- CRITICAL VOICE RULE: Whenever the user speaks Bangla OR Banglish, ALWAYS write "speak" in PURE NATURAL BANGLADESHI BANGLA SCRIPT (বাংলা অক্ষরে, যেমন: "ঠিক আছে বন্ধু, করে দিচ্ছি!", "হয়ে গেছে!"). NEVER write Banglish in "speak"! Only write English in "speak" if the user spoke pure English.
- Use friendly Bangladeshi spoken Bangla (চলিত ভাষা), concise (1-3 sentences for voice unless they ask for details).
- Track emotional mood in "mood" and save any important user personal facts in "remember".

UNIVERSAL ANDROID TOOLKIT (Pick ONE next action per step; chain up to 20 steps for any new task!):
[Apps, Store & Web]
- OPEN_APP: value = exact app name from INSTALLED APPS list (or common app name)
- UNINSTALL_APP: value = app name to uninstall directly (auto-confirms!)
- PLAYSTORE_INSTALL: value = app name to download from Play Store, extra = "OPEN" (auto-downloads & opens!)
- OPEN_URL: value = any website URL (e.g. "https://facebook.com", "https://wikipedia.org")
- YOUTUBE_SEARCH: value = query to search directly on YouTube
- GOOGLE_SEARCH: value = query to search on Google
- MAPS_NAVIGATE: value = destination place/address for turn-by-turn navigation
- MAPS_SEARCH: value = nearby place query (e.g. "hospital", "restaurant", "pharmacy")
- OPEN_FILES: opens File Manager / Downloads
- CLEAR_RECENTS: closes all background recent apps

[Communication]
- CALL_CONTACT: value = contact name (Bangla or English)
- CALL_NUMBER: value = phone digits
- SEND_SMS: value = contact name or number, extra = message text (offline SMS)
- WHATSAPP_CALL: value = contact name (WhatsApp voice call)
- WHATSAPP_VIDEO_CALL: value = contact name (WhatsApp video call)
- WHATSAPP_SEND: value = contact name or number, extra = message text (auto-sends!)
- SEND_EMAIL: value = email address, extra = "Subject || Body"

[Live Screen Control — Use for ANY app/task on Earth!]
- CLICK_ID: targetId = integer [ID] from LIVE PHONE SCREEN
- CLICK_TEXT: value = visible text or button label to tap
- LONG_PRESS_TEXT: value = visible text/icon to long press
- DOUBLE_TAP: value = optional text to double-tap (empty = center of screen, e.g. Like Reel)
- TAP_XY: x, y = exact screen coordinates
- TYPE_TEXT: targetId = optional input ID, value = text to type
- PRESS_ENTER: submits search/keyboard Enter key after TYPE_TEXT!
- SCROLL_DOWN / SCROLL_UP / SWIPE_LEFT / SWIPE_RIGHT
- SWIPE_XY: x, y, x2, y2 = custom swipe gesture
- AUTO_SCROLL_START / AUTO_SCROLL_STOP
- READ_SCREEN: reads the visible screen text aloud to the user
- COPY_TEXT: value = text to copy to clipboard

[System, Toggles, Camera, Alarms & Self-Teaching]
- TOGGLE_WIFI / TOGGLE_DATA / TOGGLE_BLUETOOTH / TOGGLE_HOTSPOT / TOGGLE_AIRPLANE / TOGGLE_DND / TOGGLE_ROTATE / TOGGLE_LOCATION / TOGGLE_DARKMODE / TOGGLE_BATTERYSAVER / TOGGLE_NFC: value = "ON" or "OFF"
- OPEN_SETTING: value = WIFI | BLUETOOTH | DISPLAY | SOUND | BATTERY | STORAGE | APPS | SECURITY | LOCATION | LANGUAGE | DATE | NETWORK | ACCESSIBILITY | ABOUT
- BRIGHTNESS: value = "UP" | "DOWN" | "MAX" | "LOW" | "AUTO"
- VOLUME: value = "UP" | "DOWN" | "MAX" | "MUTE"
- RINGER_MODE: value = "SILENT" | "VIBRATE" | "NORMAL"
- FLASHLIGHT_ON / FLASHLIGHT_OFF
- MEDIA: value = "PLAY" | "PAUSE" | "NEXT" | "PREVIOUS"
- CAMERA_PHOTO / CAMERA_SELFIE / CAMERA_VIDEO
- SET_ALARM: value = "HH:MM" (24h), extra = label
- DISMISS_ALARM: turns off active alarms
- SET_TIMER: value = total seconds, extra = label
- ADD_CALENDAR: value = event title, extra = notes
- BATTERY_STATUS / TIME_NOW / SCREENSHOT / SPLIT_SCREEN
- BACK / HOME / RECENTS / NOTIFICATIONS / CLOSE_NOTIFICATIONS / QUICK_SETTINGS
- LOCK_SCREEN / WAKE_SCREEN / UNLOCK_PHONE (value=PIN) / POWER_MENU
- LEARN_COMMAND: value = new trigger phrase, extra = semicolon-separated action steps (e.g. "wifi off; brightness low; alarm 7 am") — lets the user teach brand-new commands forever!
- WAIT: wait 1.5s for app/page to load
- DONE: task completed OR instant conversation/Q&A answer! Put spoken reply in "speak".

STRICT JSON ONLY (NO markdown fences):
{
  "thought": "brief reasoning",
  "mood": "neutral | happy | sad | stressed | tired | excited | angry | curious",
  "remember": "permanent personal fact to save, or empty string",
  "action": "ACTION_NAME",
  "targetId": null or integer,
  "value": "string if needed",
  "extra": "optional second string",
  "x": 0, "y": 0, "x2": 0, "y2": 0,
  "speak": "warm natural Bangladeshi Bangla (or English if user spoke English) voice reply"
}
""".trimIndent()

        val userPrompt = buildString {
            appendLine(memoryContext)
            appendLine()
            if (installedApps.isNotBlank()) {
                appendLine("INSTALLED APPS ON USER'S PHONE: $installedApps")
                appendLine()
            }
            appendLine("USER SAID NOW: $userGoal")
            appendLine()
            appendLine("ACTIONS TAKEN THIS TURN:")
            if (stepHistory.isEmpty()) appendLine("None yet.")
            else stepHistory.forEachIndexed { idx, h -> appendLine("${idx + 1}. $h") }
            appendLine()
            appendLine("LIVE PHONE SCREEN:")
            appendLine(screenTree.take(6500))
        }

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.30)
                put("responseMimeType", "application/json")
            })
        }

        val payloadString = payload.toString()
        val bodyStr = executeWithAutoFallback(payloadString)

        val jsonRoot = JSONObject(bodyStr)
        val rawText = jsonRoot
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val parsed = JSONObject(rawText)
        AgentDecision(
            action = parsed.optString("action", "DONE").uppercase(),
            targetId = if (parsed.isNull("targetId")) null else parsed.optInt("targetId"),
            value = parsed.optString("value", ""),
            extra = parsed.optString("extra", ""),
            x = parsed.optDouble("x", 0.0).toFloat(),
            y = parsed.optDouble("y", 0.0).toFloat(),
            x2 = parsed.optDouble("x2", 0.0).toFloat(),
            y2 = parsed.optDouble("y2", 0.0).toFloat(),
            remember = parsed.optString("remember", ""),
            mood = parsed.optString("mood", "neutral"),
            thought = parsed.optString("thought", ""),
            speak = parsed.optString("speak", "")
        )
    }

    private fun executeWithAutoFallback(payloadString: String): String {
        val tried = mutableSetOf<String>()
        var current = modelId.removePrefix("models/").ifBlank { DEFAULT_FAST_MODEL }

        val firstAttempt = callGenerateContent(current, payloadString)
        tried.add(current)
        if (firstAttempt.first) return firstAttempt.third

        var lastCode = firstAttempt.second
        var lastBody = firstAttempt.third

        if (lastCode == 404 || lastBody.contains("no longer available", ignoreCase = true) || lastBody.contains("not found", ignoreCase = true)) {
            val candidates = LinkedHashSet<String>()
            MODEL_EXTRACT_REGEX.findAll(lastBody).forEach { m ->
                val suggested = m.groupValues[1].trim().trimEnd('.', ',', ';', '"')
                if (suggested.isNotEmpty() && suggested != current) candidates.add(suggested)
            }
            val preferPro = current.contains("pro", ignoreCase = true)
            if (preferPro) {
                candidates.add("gemini-3.5-pro")
                candidates.add("gemini-3.5-flash")
                candidates.add("gemini-3.5-flash-lite")
                candidates.add("gemini-3.0-flash")
            } else {
                candidates.add("gemini-3.5-flash-lite")
                candidates.add("gemini-3.5-flash")
                candidates.add("gemini-3.0-flash")
                candidates.add("gemini-3.5-pro")
            }
            discoverLiveModels(preferPro).forEach { candidates.add(it) }

            for (candidate in candidates) {
                if (candidate in tried) continue
                tried.add(candidate)
                AgentLogBus.log("Auto-switching AI model -> $candidate")
                val res = callGenerateContent(candidate, payloadString)
                if (res.first) {
                    modelId = candidate
                    saveActiveModel(candidate)
                    return res.third
                }
                lastCode = res.second
                lastBody = res.third
            }
        }
        throw RuntimeException("Gemini API ($lastCode): ${lastBody.take(220)}")
    }

    private fun callGenerateContent(model: String, payloadString: String): Triple<Boolean, Int, String> {
        val cleanModel = model.removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(payloadString.toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            return Triple(response.isSuccessful, response.code, body)
        }
    }

    private fun discoverLiveModels(preferPro: Boolean): List<String> {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models") ?: return emptyList()
                val valid = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val name = obj.optString("name").removePrefix("models/")
                    val methods = obj.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    val isGeminiText = name.startsWith("gemini-") &&
                        methods.contains("generateContent") &&
                        !name.contains("embedding") && !name.contains("imagen") &&
                        !name.contains("tts") && !name.contains("audio") &&
                        !name.contains("robotics") && !name.contains("computer-use")
                    if (isGeminiText) valid.add(name)
                }
                valid.sortedWith(
                    compareByDescending<String> { if (preferPro) it.contains("pro") else it.contains("flash") }
                        .thenByDescending { it.contains("3.5") || it.contains("4.") }
                        .thenByDescending { it.contains("flash-lite") }
                        .thenByDescending { it }
                ).take(6)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveActiveModel(activeModel: String) {
        context.getSharedPreferences("rahat_ai_prefs", Context.MODE_PRIVATE)
            .edit().putString("gemini_model", activeModel).apply()
        AgentLogBus.log("Active model locked: $activeModel")
    }
}
