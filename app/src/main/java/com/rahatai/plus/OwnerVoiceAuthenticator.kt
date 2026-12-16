package com.rahatai.plus

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Lightweight on-device speaker voiceprint authenticator.
 * Extracts a 15-feature vocal biometric signature (fundamental pitch F0, spectral centroid,
 * zero-crossing rate, and 12 Mel-spaced sub-band log energies) to distinguish the owner's voice
 * from other people's voices completely offline.
 */
class OwnerVoiceAuthenticator(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val PREFS_NAME = "rahat_ai_prefs"
        private const val KEY_VOICEPRINT = "owner_voiceprint_vec"
        private const val KEY_SAMPLE_COUNT = "owner_voice_samples_count"
        private const val KEY_RAW_SAMPLES = "owner_voice_raw_samples"
        const val REQUIRED_SAMPLES = 3
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isVoiceLockEnabled(): Boolean = prefs.getBoolean("owner_voice_lock", false)
    fun isEnrolled(): Boolean = getSampleCount() >= REQUIRED_SAMPLES && loadVoiceprint() != null
    fun getSampleCount(): Int = prefs.getInt(KEY_SAMPLE_COUNT, 0)

    fun getThresholdPercent(): Int = prefs.getInt("owner_voice_threshold", 68)

    fun resetEnrollment() {
        prefs.edit()
            .remove(KEY_VOICEPRINT)
            .remove(KEY_SAMPLE_COUNT)
            .remove(KEY_RAW_SAMPLES)
            .apply()
    }

    /** Records a 2.0 second enrollment sample of the owner speaking "Hey AI" */
    suspend fun recordEnrollmentSample(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val pcm = capturePcm(durationMs = 2000)
            ?: return@withContext false to "Mic permission বা অডিও চালু করা যায়নি।"

        val features = extractVoiceFeatures(pcm)
            ?: return@withContext false to "কণ্ঠস্বর স্পষ্ট শোনা যায়নি, একটু জোরে 'Hey AI' বলো।"

        val existing = loadRawSamples().toMutableList()
        if (existing.size >= REQUIRED_SAMPLES) existing.clear()
        existing.add(features)

        saveRawSamples(existing)
        prefs.edit().putInt(KEY_SAMPLE_COUNT, existing.size).apply()

        if (existing.size >= REQUIRED_SAMPLES) {
            val avg = averageVectors(existing)
            saveVoiceprint(avg)
            true to "Voice ID সেটআপ সম্পন্ন! এখন তোমার কণ্ঠস্বর চেনা হয়ে গেছে।"
        } else {
            true to "স্যাম্পল ${existing.size}/$REQUIRED_SAMPLES সেভ হয়েছে! আবার 'Hey AI' বলো।"
        }
    }

    /** Records a 1.8s test clip and returns (matched, scorePercent) */
    suspend fun testLiveVoiceMatch(): Pair<Boolean, Int> = withContext(Dispatchers.IO) {
        val template = loadVoiceprint() ?: return@withContext false to 0
        val pcm = capturePcm(durationMs = 1800) ?: return@withContext false to 0
        val liveVec = extractVoiceFeatures(pcm) ?: return@withContext false to 0
        val score = computeSimilarityPercent(template, liveVec)
        val ok = score >= getThresholdPercent()
        ok to score
    }

    /**
     * Non-blocking probe helper used during live hands-free recognition.
     * Captures a short PCM buffer if the device permits concurrent mic access;
     * returns null if OEM hardware blocks concurrent capture so the app never crashes or falsely locks out.
     */
    fun captureShortConcurrentProbe(durationMs: Int = 1100): FloatArray? {
        val pcm = capturePcm(durationMs) ?: return null
        return extractVoiceFeatures(pcm)
    }

    fun verifyFeatureVector(liveVec: FloatArray): Pair<Boolean, Int> {
        val template = loadVoiceprint() ?: return true to 100
        val score = computeSimilarityPercent(template, liveVec)
        return (score >= getThresholdPercent()) to score
    }

    private fun capturePcm(durationMs: Int): ShortArray? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null

        var recorder: AudioRecord? = null
        return try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, totalSamples * 2)
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return null
            }
            val buffer = ShortArray(totalSamples)
            recorder.startRecording()
            var readTotal = 0
            val deadline = System.currentTimeMillis() + durationMs + 500L
            while (readTotal < totalSamples && System.currentTimeMillis() < deadline) {
                val n = recorder.read(buffer, readTotal, minOf(1024, totalSamples - readTotal))
                if (n <= 0) break
                readTotal += n
            }
            recorder.stop()
            recorder.release()
            recorder = null

            if (readTotal < SAMPLE_RATE / 4) return null
            // Check if OEM muted concurrent stream (all zeros)
            var peak = 0
            for (i in 0 until readTotal) {
                val a = abs(buffer[i].toInt())
                if (a > peak) peak = a
            }
            if (peak < 220) return null
            buffer.copyOf(readTotal)
        } catch (_: Exception) {
            try { recorder?.release() } catch (_: Exception) {}
            null
        }
    }

    /**
     * Extracts 15-dimensional speaker timbre + pitch signature from voiced frames only (skips silence).
     */
    private fun extractVoiceFeatures(pcm: ShortArray): FloatArray? {
        val frameSize = 512
        val hop = 256
        if (pcm.size < frameSize * 2) return null

        // Mel-like frequency bands between 120Hz and 4200Hz (human voice formant range)
        val bandFreqs = doubleArrayOf(
            140.0, 210.0, 300.0, 430.0, 600.0, 820.0,
            1100.0, 1450.0, 1900.0, 2450.0, 3100.0, 3900.0
        )

        val accum = DoubleArray(15)
        var voicedFrames = 0

        var start = 0
        while (start + frameSize <= pcm.size) {
            var energy = 0.0
            var zcr = 0
            for (i in 0 until frameSize) {
                val s = pcm[start + i] / 32768.0
                energy += s * s
                if (i > 0 && ((pcm[start + i] >= 0) != (pcm[start + i - 1] >= 0))) {
                    zcr++
                }
            }
            val rms = sqrt(energy / frameSize)
            if (rms > 0.018) { // Voiced speech frame
                voicedFrames++

                // 1. Estimate Pitch F0 (75Hz - 340Hz) via autocorrelation
                val f0 = estimatePitchHz(pcm, start, frameSize)
                accum[0] += (f0 / 350.0).coerceIn(0.0, 1.0)

                // 2. Zero-Crossing Rate (voice brightness)
                accum[1] += (zcr.toDouble() / frameSize.toDouble())

                // 3. 12-band Goertzel spectral energy profile + Spectral Centroid
                var weightedFreq = 0.0
                var totalBandPower = 1e-9
                val bandVals = DoubleArray(bandFreqs.size)
                for (b in bandFreqs.indices) {
                    val pwr = goertzelPower(pcm, start, frameSize, bandFreqs[b])
                    bandVals[b] = ln(1.0 + pwr * 50.0)
                    weightedFreq += bandFreqs[b] * pwr
                    totalBandPower += pwr
                }
                val centroid = (weightedFreq / totalBandPower) / 4000.0
                accum[2] += centroid.coerceIn(0.0, 1.0)

                // Normalize band shape per frame so volume changes don't affect identity
                val bandNorm = sqrt(bandVals.sumOf { it * it }).coerceAtLeast(1e-6)
                for (b in bandFreqs.indices) {
                    accum[3 + b] += bandVals[b] / bandNorm
                }
            }
            start += hop
        }

        if (voicedFrames < 4) return null
        return FloatArray(15) { i -> (accum[i] / voicedFrames).toFloat() }
    }

    private fun estimatePitchHz(pcm: ShortArray, offset: Int, len: Int): Double {
        val minLag = SAMPLE_RATE / 340 // ~47
        val maxLag = minOf(len / 2, SAMPLE_RATE / 75) // ~213
        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..maxLag step 2) {
            var corr = 0.0
            for (i in 0 until len - lag step 2) {
                corr += (pcm[offset + i].toDouble() * pcm[offset + i + lag].toDouble())
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        return SAMPLE_RATE.toDouble() / bestLag.toDouble()
    }

    private fun goertzelPower(pcm: ShortArray, offset: Int, len: Int, targetFreq: Double): Double {
        val omega = 2.0 * PI * targetFreq / SAMPLE_RATE
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (i in 0 until len) {
            val x = pcm[offset + i] / 32768.0
            val s = x + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        return (sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2).coerceAtLeast(0.0) / len
    }

    private fun computeSimilarityPercent(a: FloatArray, b: FloatArray): Int {
        // Combine pitch proximity (strong male vs female / speaker cue) + spectral cosine similarity
        val pitchDiff = abs(a[0] - b[0]) // normalized 0..1
        val pitchScore = (1.0 - (pitchDiff * 3.0)).coerceIn(0.0, 1.0)

        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 1 until minOf(a.size, b.size)) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val cosine = if (normA > 0 && normB > 0) (dot / (sqrt(normA) * sqrt(normB))).coerceIn(0.0, 1.0) else 0.0

        // Stretch typical cosine band [0.70..1.0] into intuitive percentage + blend pitch
        val spectralNorm = ((cosine - 0.65) / 0.35).coerceIn(0.0, 1.0)
        val combined = (spectralNorm * 0.65 + pitchScore * 0.35) * 100.0
        return combined.toInt().coerceIn(0, 100)
    }

    private fun averageVectors(list: List<FloatArray>): FloatArray {
        val out = FloatArray(15)
        for (v in list) {
            for (i in out.indices) out[i] += v[i]
        }
        for (i in out.indices) out[i] /= list.size.toFloat()
        return out
    }

    private fun saveVoiceprint(vec: FloatArray) {
        val arr = JSONArray()
        vec.forEach { arr.put(it.toDouble()) }
        prefs.edit().putString(KEY_VOICEPRINT, arr.toString()).apply()
    }

    private fun loadVoiceprint(): FloatArray? {
        val str = prefs.getString(KEY_VOICEPRINT, null) ?: return null
        return try {
            val arr = JSONArray(str)
            FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveRawSamples(samples: List<FloatArray>) {
        val outer = JSONArray()
        for (vec in samples) {
            val inner = JSONArray()
            vec.forEach { inner.put(it.toDouble()) }
            outer.put(inner)
        }
        prefs.edit().putString(KEY_RAW_SAMPLES, outer.toString()).apply()
    }

    private fun loadRawSamples(): List<FloatArray> {
        val str = prefs.getString(KEY_RAW_SAMPLES, null) ?: return emptyList()
        return try {
            val outer = JSONArray(str)
            List(outer.length()) { i ->
                val inner = outer.getJSONArray(i)
                FloatArray(inner.length()) { j -> inner.getDouble(j).toFloat() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
