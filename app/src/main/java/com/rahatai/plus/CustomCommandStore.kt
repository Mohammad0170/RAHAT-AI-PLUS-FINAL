package com.rahatai.plus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CustomRoutine(
    val trigger: String,
    val actions: List<String>
)

/**
 * Lets the user (or Gemini AI) teach Rahat AI+ brand-new custom voice commands and multi-step routines
 * anytime without ever rebuilding the APK!
 */
class CustomCommandStore(context: Context) {

    private val file = File(context.filesDir, "rahat_custom_routines.json")

    private val builtInRoutines = listOf(
        CustomRoutine("good night", listOf("wifi off", "data off", "brightness low", "silent mode")),
        CustomRoutine("ঘুমাতে যাচ্ছি", listOf("wifi off", "data off", "brightness low", "silent mode")),
        CustomRoutine("good morning", listOf("wifi on", "normal mode", "time", "battery")),
        CustomRoutine("সকাল হয়েছে", listOf("wifi on", "normal mode", "time", "battery")),
        CustomRoutine("meeting mode", listOf("silent mode", "dnd on")),
        CustomRoutine("ক্লাস মোড", listOf("silent mode", "dnd on"))
    )

    @Synchronized
    fun saveRoutine(trigger: String, rawActions: String) {
        val cleanTrigger = trigger.trim().lowercase()
        val steps = rawActions.split(";", "।", " এবং ", " then ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (cleanTrigger.isEmpty() || steps.isEmpty()) return

        val list = loadUserRoutines().filterNot { it.trigger.equals(cleanTrigger, ignoreCase = true) }.toMutableList()
        list.add(CustomRoutine(cleanTrigger, steps))

        val arr = JSONArray()
        for (r in list) {
            val stepsArr = JSONArray()
            r.actions.forEach { stepsArr.put(it) }
            arr.put(JSONObject().apply {
                put("trigger", r.trigger)
                put("actions", stepsArr)
            })
        }
        file.writeText(arr.toString())
        AgentLogBus.log("New Command Learned: '$cleanTrigger' -> ${steps.joinToString(" + ")}")
    }

    @Synchronized
    fun findMatchingRoutine(spoken: String): CustomRoutine? {
        val clean = spoken.lowercase()
            .removePrefix("hey ai ")
            .removePrefix("হেই এআই ")
            .removePrefix("rahat ")
            .trim()
        val all = loadUserRoutines() + builtInRoutines
        return all.firstOrNull { r ->
            clean == r.trigger || (r.trigger.length >= 4 && clean.contains(r.trigger))
        }
    }

    @Synchronized
    fun loadUserRoutines(): List<CustomRoutine> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                val trig = obj.optString("trigger").trim().lowercase()
                val actsArr = obj.optJSONArray("actions") ?: JSONArray()
                val acts = List(actsArr.length()) { j -> actsArr.optString(j) }.filter { it.isNotBlank() }
                CustomRoutine(trig, acts)
            }.filter { it.trigger.isNotEmpty() && it.actions.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun getUiSummary(): String {
        val user = loadUserRoutines()
        val sb = StringBuilder()
        if (user.isNotEmpty()) {
            sb.appendLine("Your Learned Commands (${user.size}):")
            user.forEach { r ->
                sb.appendLine("⚡ \"${r.trigger}\" → ${r.actions.joinToString(" → ")}")
            }
            sb.appendLine()
        }
        sb.append("Built-in Routines: good night, good morning, meeting mode")
        return sb.toString().trim()
    }
}
