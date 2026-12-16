package com.rahatai.plus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Pure Kotlin zero-dependency futuristic Cyber-Tech & Siri-style sound synthesizer.
 * Works 100% offline with crisp sci-fi harmonics.
 */
object CyberSoundEngine {

    private const val SAMPLE_RATE = 24000

    private fun isSoundEnabled(context: Context): Boolean {
        return context.getSharedPreferences("rahat_ai_prefs", Context.MODE_PRIVATE)
            .getBoolean("cyber_sounds_enabled", true)
    }

    /** Rising dual-harmonic Siri/Jarvis wake chime when "HEY AI" is detected */
    fun playWakeChime(context: Context) {
        if (!isSoundEnabled(context)) return
        playSequence(
            listOf(
                ToneSpec(587.33, 880.0, 110, 0.45),  // D5 -> A5 cyber sweep
                ToneSpec(880.0, 1318.5, 160, 0.52)   // A5 -> E6 glass shimmer
            )
        )
    }

    /** Crisp futuristic confirmation ping when a task succeeds */
    fun playSuccessPing(context: Context) {
        if (!isSoundEnabled(context)) return
        playSequence(
            listOf(
                ToneSpec(784.0, 1046.5, 95, 0.38),
                ToneSpec(1046.5, 1568.0, 130, 0.42)
            )
        )
    }

    /** Subtle neural pulse when starting an action */
    fun playCyberClick(context: Context) {
        if (!isSoundEnabled(context)) return
        playSequence(listOf(ToneSpec(920.0, 1280.0, 65, 0.28)))
    }

    /** Soft descending tone on error or unauthorized voice rejection */
    fun playRejectTone(context: Context) {
        if (!isSoundEnabled(context)) return
        playSequence(
            listOf(
                ToneSpec(420.0, 310.0, 110, 0.35),
                ToneSpec(310.0, 220.0, 130, 0.32)
            )
        )
    }

    private data class ToneSpec(val fStart: Double, val fEnd: Double, val durationMs: Int, val gain: Double)

    private fun playSequence(specs: List<ToneSpec>) {
        thread(start = true, isDaemon = true) {
            try {
                val totalSamples = specs.sumOf { (SAMPLE_RATE * it.durationMs) / 1000 }
                val pcm = ShortArray(totalSamples)
                var offset = 0

                for (spec in specs) {
                    val count = (SAMPLE_RATE * spec.durationMs) / 1000
                    var phase1 = 0.0
                    var phase2 = 0.0
                    for (i in 0 until count) {
                        val u = i.toDouble() / count.toDouble()
                        val freq = spec.fStart + (spec.fEnd - spec.fStart) * u
                        // Smooth envelope (fast attack, silky exponential glass decay)
                        val attack = if (u < 0.08) u / 0.08 else 1.0
                        val decay = exp(-3.2 * u)
                        val env = attack * decay

                        phase1 += 2.0 * PI * freq / SAMPLE_RATE
                        phase2 += 2.0 * PI * (freq * 1.5) / SAMPLE_RATE // fifth harmonic shimmer

                        val sample = (sin(phase1) * 0.72 + sin(phase2) * 0.28) * env * spec.gain
                        pcm[offset + i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                    offset += count
                }

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .build()

                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((specs.sumOf { it.durationMs } + 90).toLong())
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }
    }
}
