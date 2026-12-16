package com.rahatai.plus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RahatMemoryStore(context: Context) {

    private val historyFile = File(context.filesDir, "rahat_voice_history.json")
    private val memoriesFile = File(context.filesDir, "rahat_long_term_memories.json")
    private val moodsFile = File(context.filesDir, "rahat_mood_journal.json")
    private val dateFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

    init {
        refreshPreview()
    }

    @Synchronized
    fun recordTurn(role: String, text: String) {
        if (text.isBlank()) return
        val arr = readJsonArray(historyFile)
        arr.put(JSONObject().apply {
            put("time", dateFmt.format(Date()))
            put("role", role)
            put("text", text.trim())
        })
        val trimmed = JSONArray()
        val start = maxOf(0, arr.length() - 60)
        for (i in start until arr.length()) {
            trimmed.put(arr.get(i))
        }
        historyFile.writeText(trimmed.toString())
        refreshPreview()
    }

    @Synchronized
    fun saveMemoryFact(fact: String) {
        val clean = fact.trim()
        if (clean.isEmpty()) return
        val arr = readJsonArray(memoriesFile)
        for (i in 0 until arr.length()) {
            if (arr.getJSONObject(i).optString("fact").equals(clean, ignoreCase = true)) {
                return
            }
        }
        arr.put(JSONObject().apply {
            put("time", dateFmt.format(Date()))
            put("fact", clean)
        })
        memoriesFile.writeText(arr.toString())
        AgentLogBus.log("Memory Saved: $clean")
        refreshPreview()
    }

    @Synchronized
    fun recordMood(mood: String, note: String) {
        val cleanMood = mood.trim()
        if (cleanMood.isEmpty() || cleanMood.equals("neutral", ignoreCase = true)) return
        val arr = readJsonArray(moodsFile)
        arr.put(JSONObject().apply {
            put("time", dateFmt.format(Date()))
            put("mood", cleanMood)
            put("note", note.trim().take(100))
        })
        val trimmed = JSONArray()
        val start = maxOf(0, arr.length() - 25)
        for (i in start until arr.length()) {
            trimmed.put(arr.get(i))
        }
        moodsFile.writeText(trimmed.toString())
        refreshPreview()
    }

    @Synchronized
    fun buildContextForAI(): String {
        val sb = StringBuilder()

        val memArr = readJsonArray(memoriesFile)
        sb.appendLine("PERMANENT SAVED MEMORIES ABOUT USER:")
        if (memArr.length() == 0) sb.appendLine("None yet.")
        else {
            for (i in 0 until memArr.length()) {
                val obj = memArr.getJSONObject(i)
                sb.appendLine("- [${obj.optString("time")}] ${obj.optString("fact")}")
            }
        }

        val moodArr = readJsonArray(moodsFile)
        if (moodArr.length() > 0) {
            sb.appendLine("\nRECENT EMOTIONAL / MOOD CONTEXT:")
            val start = maxOf(0, moodArr.length() - 5)
            for (i in start until moodArr.length()) {
                val obj = moodArr.getJSONObject(i)
                sb.appendLine("- [${obj.optString("time")}] Mood=${obj.optString("mood")} (${obj.optString("note")})")
            }
        }

        val histArr = readJsonArray(historyFile)
        sb.appendLine("\nRECENT CONVERSATION HISTORY (LAST 14 TURNS):")
        if (histArr.length() == 0) sb.appendLine("None yet.")
        else {
            val start = maxOf(0, histArr.length() - 14)
            for (i in start until histArr.length()) {
                val obj = histArr.getJSONObject(i)
                sb.appendLine("[${obj.optString("time")}] ${obj.optString("role")}: ${obj.optString("text")}")
            }
        }

        return sb.toString()
    }

    @Synchronized
    fun getUiSummary(): String {
        val memArr = readJsonArray(memoriesFile)
        val moodArr = readJsonArray(moodsFile)
        val histArr = readJsonArray(historyFile)
        val sb = StringBuilder()

        if (memArr.length() > 0) {
            sb.appendLine("SAVED PERSONAL FACTS (${memArr.length()}):")
            val start = maxOf(0, memArr.length() - 10)
            for (i in memArr.length() - 1 downTo start) {
                val obj = memArr.getJSONObject(i)
                sb.appendLine("★ [${obj.optString("time")}] ${obj.optString("fact")}")
            }
            sb.appendLine()
        }

        if (moodArr.length() > 0) {
            sb.appendLine("EMOTIONAL / MOOD LOG:")
            val start = maxOf(0, moodArr.length() - 5)
            for (i in moodArr.length() - 1 downTo start) {
                val obj = moodArr.getJSONObject(i)
                sb.appendLine("♦ [${obj.optString("time")}] ${obj.optString("mood")}: ${obj.optString("note")}")
            }
            sb.appendLine()
        }

        if (histArr.length() > 0) {
            sb.appendLine("RECENT VOICE LOG (${histArr.length()} saved):")
            val start = maxOf(0, histArr.length() - 8)
            for (i in histArr.length() - 1 downTo start) {
                val obj = histArr.getJSONObject(i)
                sb.appendLine("• [${obj.optString("time")}] ${obj.optString("role")}: ${obj.optString("text")}")
            }
        }

        return sb.toString().trim().ifEmpty {
            "No memories saved yet. Everything you share is automatically remembered here."
        }
    }

    @Synchronized
    fun clearAll() {
        if (historyFile.exists()) historyFile.delete()
        if (memoriesFile.exists()) memoriesFile.delete()
        if (moodsFile.exists()) moodsFile.delete()
        refreshPreview()
    }

    private fun refreshPreview() {
        AgentLogBus.updateMemoryPreview(getUiSummary())
    }

    private fun readJsonArray(file: File): JSONArray {
        return try {
            if (file.exists()) JSONArray(file.readText()) else JSONArray()
        } catch (_: Exception) {
            JSONArray()
        }
    }
}
