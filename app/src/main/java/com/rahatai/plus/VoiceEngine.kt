package com.rahatai.plus

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

data class VoiceOption(
    val id: String,
    val label: String,
    val localeTag: String
)

class VoiceEngine(
    private val context: Context,
    private val onSpeakStart: () -> Unit = {},
    private val onSpeakDone: () -> Unit = {},
    private val onReady: () -> Unit = {}
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context, this)
    private var ready = false

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    onSpeakStart()
                }

                override fun onDone(utteranceId: String?) {
                    onSpeakDone()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    onSpeakDone()
                }
            })
            onReady()
        }
    }

    /** Returns all installed Bangla (bn-BD / bn-IN) voices on this phone for manual selection */
    fun getAvailableBanglaVoices(): List<VoiceOption> {
        if (!ready) return emptyList()
        val voices = try {
            tts?.voices.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val bnVoices = voices.filter { v ->
            val lang = v.locale?.language.orEmpty()
            lang.equals("bn", ignoreCase = true)
        }.sortedWith(
            compareByDescending<Voice> { it.locale?.country.equals("BD", ignoreCase = true) }
                .thenBy { it.isNetworkConnectionRequired }
                .thenBy { it.name }
        )

        val result = mutableListOf(VoiceOption("AUTO", "Auto (Best Bangladeshi Voice)", "bn-BD"))
        bnVoices.forEachIndexed { idx, v ->
            val country = if (v.locale?.country.equals("BD", ignoreCase = true)) "BD" else "IN"
            val mode = if (v.isNetworkConnectionRequired) "HD Online" else "Offline"
            val guess = guessGenderTag(v.name)
            result.add(VoiceOption(v.name, "Bangla $country #${idx + 1} ($guess, $mode)", v.locale?.toLanguageTag() ?: "bn-BD"))
        }
        return result
    }

    fun openInstallTtsData() {
        try {
            val intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                val fallback = Intent("com.android.settings.TTS_SETTINGS").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            } catch (_: Exception) {}
        }
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        val prefs = context.getSharedPreferences("rahat_ai_prefs", Context.MODE_PRIVATE)
        val gender = prefs.getString("voice_gender", "MALE") ?: "MALE"
        val userPitch = prefs.getFloat("voice_pitch", 1.0f)
        val userSpeed = prefs.getFloat("voice_speed", 1.0f)
        val customVoiceId = prefs.getString("custom_voice_id", "AUTO") ?: "AUTO"

        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        val targetLocale = if (hasBangla) Locale("bn", "BD") else Locale.US

        val (selectedVoice, isVerifiedGenderMatch) = pickVoice(targetLocale, gender, customVoiceId)

        if (selectedVoice != null) {
            tts?.voice = selectedVoice
        } else {
            val bdAvail = tts?.isLanguageAvailable(Locale("bn", "BD")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            val inAvail = tts?.isLanguageAvailable(Locale("bn", "IN")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            when {
                hasBangla && bdAvail >= TextToSpeech.LANG_AVAILABLE -> tts?.language = Locale("bn", "BD")
                hasBangla && inAvail >= TextToSpeech.LANG_AVAILABLE -> tts?.language = Locale("bn", "IN")
                else -> tts?.language = Locale.US
            }
        }

        // True deep male voice shaping:
        // If phone already has a genuine male voice pack, keep natural pitch (0.94x * slider).
        // If phone only has a female/default Bangla voice pack, shift pitch to deep natural male register (0.74x * slider)
        // and slightly steady speech rate so it genuinely sounds like a confident Bangladeshi male voice!
        val effectivePitch = when {
            customVoiceId != "AUTO" && selectedVoice != null -> {
                if (gender == "MALE" && !isVerifiedGenderMatch) (userPitch * 0.78f).coerceIn(0.58f, 1.35f)
                else userPitch.coerceIn(0.60f, 1.55f)
            }
            gender == "MALE" && isVerifiedGenderMatch -> (userPitch * 0.94f).coerceIn(0.65f, 1.35f)
            gender == "MALE" -> (userPitch * 0.74f).coerceIn(0.56f, 1.25f)
            isVerifiedGenderMatch -> (userPitch * 1.02f).coerceIn(0.75f, 1.55f)
            else -> (userPitch * 1.08f).coerceIn(0.80f, 1.60f)
        }

        val effectiveSpeed = if (gender == "MALE") {
            (userSpeed * 0.96f).coerceIn(0.65f, 1.50f)
        } else {
            userSpeed.coerceIn(0.65f, 1.55f)
        }

        tts?.setPitch(effectivePitch)
        tts?.setSpeechRate(effectiveSpeed)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rahat_voice_${System.currentTimeMillis()}")
    }

    private fun pickVoice(targetLocale: Locale, gender: String, customVoiceId: String): Pair<Voice?, Boolean> {
        val allVoices = try {
            tts?.voices.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        if (allVoices.isEmpty()) return null to false

        // 1. Respect user's explicitly picked voice if it matches language
        if (customVoiceId != "AUTO" && targetLocale.language.equals("bn", ignoreCase = true)) {
            val exact = allVoices.firstOrNull { it.name == customVoiceId }
            if (exact != null) {
                val matched = (gender == "MALE" && isLikelyMale(exact.name)) ||
                    (gender == "FEMALE" && isLikelyFemale(exact.name))
                return exact to matched
            }
        }

        // 2. Build language pool (strongly prioritize bn-BD over bn-IN for Bangladeshi accent!)
        val langCode = targetLocale.language
        val langPool = allVoices.filter { it.locale?.language.equals(langCode, ignoreCase = true) }
        if (langPool.isEmpty()) return null to false

        val preferredPool = if (langCode.equals("bn", ignoreCase = true)) {
            val bdOnly = langPool.filter { it.locale?.country.equals("BD", ignoreCase = true) }
            if (bdOnly.isNotEmpty()) bdOnly else langPool
        } else {
            langPool
        }

        // Prefer offline-ready voices so TTS NEVER fails without Wi-Fi/Data!
        val sortedPool = preferredPool.sortedWith(
            compareBy<Voice> { it.isNetworkConnectionRequired }
                .thenBy { it.name }
        )

        val genderMatch = sortedPool.firstOrNull { v ->
            if (gender == "MALE") isLikelyMale(v.name) else isLikelyFemale(v.name)
        }
        if (genderMatch != null) return genderMatch to true

        // Check broader bn pool (e.g. bn-IN male voice if bn-BD only has female)
        if (langCode.equals("bn", ignoreCase = true)) {
            val anyBnMatch = langPool.sortedBy { it.isNetworkConnectionRequired }.firstOrNull { v ->
                if (gender == "MALE") isLikelyMale(v.name) else isLikelyFemale(v.name)
            }
            if (anyBnMatch != null) return anyBnMatch to true
        }

        // Fallback to best Bangladeshi voice (and let pitch shaping make it male/female)
        return sortedPool.firstOrNull() to false
    }

    private fun isLikelyMale(voiceName: String): Boolean {
        val n = voiceName.lowercase()
        // Known Google Android TTS Male voice codes for Bangla (bn-BD / bn-IN) & English (en-US / en-GB)
        val malePatterns = listOf(
            "male", "-bab-", "-bnm-", "-bne-", "-bng-", "-iom-", "-iol-",
            "-tpd-", "-sfg-", "-rjs-", "-gba-", "-gbd-", "-wavenet-b", "-wavenet-d",
            "man", "boy"
        )
        return malePatterns.any { n.contains(it) } && !n.contains("female")
    }

    private fun isLikelyFemale(voiceName: String): Boolean {
        val n = voiceName.lowercase()
        val femalePatterns = listOf(
            "female", "-ban-", "-baa-", "-bad-", "-bnf-", "-bnc-", "-iob-",
            "-tpf-", "-sfb-", "-sfh-", "-wavenet-a", "-wavenet-c",
            "woman", "girl"
        )
        return femalePatterns.any { n.contains(it) }
    }

    private fun guessGenderTag(voiceName: String): String {
        return when {
            isLikelyMale(voiceName) -> "Male"
            isLikelyFemale(voiceName) -> "Female"
            else -> "Standard"
        }
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
