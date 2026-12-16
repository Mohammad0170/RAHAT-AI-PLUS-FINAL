package com.rahatai.plus

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlin.math.abs

class RahatOverlayService : Service() {

    companion object {
        @Volatile
        var isRunning = false
        private const val CHANNEL_ID = "rahat_ai_plus_channel"
        const val ACTION_UPDATE_SETTINGS = "com.rahatai.plus.UPDATE_SETTINGS"
        private const val ACTIVE_SESSION_MS = 18_000L
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private lateinit var tvStatus: TextView
    private lateinit var orbView: GlowingOrbView

    private var speechRecognizer: SpeechRecognizer? = null
    private lateinit var voiceEngine: VoiceEngine
    private lateinit var voiceAuth: OwnerVoiceAuthenticator
    private var cpuWakeLock: PowerManager.WakeLock? = null

    private lateinit var memoryStore: RahatMemoryStore
    private lateinit var orchestrator: RahatOrchestrator

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var isListening = false
    private var isSpeaking = false
    private var handsFreeEnabled = false
    private var manualTapSession = false

    /** Timestamp until which Rahat AI+ stays awake after hearing "HEY AI" */
    private var activeSessionUntil = 0L
    private var lastHeyAiTimestamp = 0L

    /** Latest concurrent speaker biometric probe captured during speech */
    @Volatile
    private var latestVoiceProbe: FloatArray? = null
    @Volatile
    private var probeRunning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startRahatForeground()
        loadSettings()

        memoryStore = RahatMemoryStore(this)
        voiceAuth = OwnerVoiceAuthenticator(this)
        voiceEngine = VoiceEngine(
            context = this,
            onSpeakStart = {
                isSpeaking = true
                mainHandler.post {
                    AgentLogBus.updateOrbState(OrbState.SPEAKING)
                    AgentLogBus.updateRms(0.65f)
                    if (isListening) {
                        speechRecognizer?.cancel()
                        isListening = false
                    }
                }
            },
            onSpeakDone = {
                isSpeaking = false
                mainHandler.post {
                    AgentLogBus.updateOrbState(OrbState.IDLE)
                    AgentLogBus.updateRms(0f)
                    scheduleNextHandsFreeListen(750L)
                }
            }
        )
        orchestrator = RahatOrchestrator(this, memoryStore) { text -> voiceEngine.speak(text) }

        setupOverlayWindow()
        setupSpeechRecognizer()
        applyHandsFreeState(handsFreeEnabled)

        serviceScope.launch {
            AgentLogBus.status.collect { st ->
                tvStatus.text = st
                tvStatus.visibility = View.VISIBLE
                mainHandler.removeCallbacks(hideStatusRunnable)
                if (!isListening && (st == "Done!" || st == "Say HEY AI" || st == "Rahat AI+ Online" || st == "Unlocked!")) {
                    mainHandler.postDelayed(hideStatusRunnable, 3200)
                }
            }
        }

        serviceScope.launch {
            AgentLogBus.orbState.collect { st ->
                orbView.orbState = st
            }
        }

        serviceScope.launch {
            AgentLogBus.rms.collect { r ->
                orbView.rmsLevel = r
            }
        }

        CyberSoundEngine.playWakeChime(this)
        AgentLogBus.log("Siri-Cyber R+ Orb activated! Wake word: HEY AI")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_SETTINGS) {
            loadSettings()
            applyHandsFreeState(handsFreeEnabled)
        }
        return START_STICKY
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)
        handsFreeEnabled = prefs.getBoolean("hands_free_wake", false)
    }

    private val hideStatusRunnable = Runnable {
        tvStatus.visibility = View.GONE
    }

    private val restartHandsFreeRunnable = Runnable {
        if (handsFreeEnabled && !isListening && !isSpeaking && isRunning && !StealthRecorderManager.isRecording()) {
            manualTapSession = false
            startVoiceListening(isHandsFreeCycle = true)
        }
    }

    private fun applyHandsFreeState(enabled: Boolean) {
        handsFreeEnabled = enabled
        mainHandler.removeCallbacks(restartHandsFreeRunnable)

        if (enabled) {
            acquireCpuWakeLock()
            AgentLogBus.log("Hands-Free ON (Strict Wake: Say 'HEY AI')")
            AgentLogBus.updateStatus("Say HEY AI")
            mainHandler.postDelayed(restartHandsFreeRunnable, 550L)
        } else {
            releaseCpuWakeLock()
            activeSessionUntil = 0L
            AgentLogBus.log("Hands-Free OFF (Tap R+ Orb to speak)")
            AgentLogBus.updateStatus("Rahat AI+ Online")
        }
    }

    private fun acquireCpuWakeLock() {
        if (cpuWakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RahatAI:HandsFreeCPU").apply {
            acquire(60 * 60 * 1000L)
        }
    }

    private fun releaseCpuWakeLock() {
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Exception) {}
        cpuWakeLock = null
    }

    private fun startRahatForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Rahat AI+ Siri-Cyber Core",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Rahat AI+ Active")
            .setContentText("Say 'HEY AI' or tap the glowing R+ Orb.")
            .setSmallIcon(R.drawable.ic_rahat_orb)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (hasMic) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (hasCam) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(1001, notification, fgsType)
        } else {
            startForeground(1001, notification)
        }
    }

    private fun setupOverlayWindow() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_rahat_orb, null)
        orbView = overlayView.findViewById(R.id.orbView)
        tvStatus = overlayView.findViewById(R.id.tvOrbStatus)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 18
            y = 320
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        var downTime = 0L

        orbView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val pressDuration = System.currentTimeMillis() - downTime
                    if (!moved) {
                        if (pressDuration >= 700L) {
                            val next = !handsFreeEnabled
                            getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)
                                .edit().putBoolean("hands_free_wake", next).apply()
                            applyHandsFreeState(next)
                            CyberSoundEngine.playCyberClick(this)
                            voiceEngine.speak(if (next) "হ্যান্ডস ফ্রি চালু হয়েছে। হেই এআই বললে শুনব।" else "হ্যান্ডস ফ্রি বন্ধ হয়েছে।")
                        } else {
                            if (StealthRecorderManager.isRecording()) {
                                StealthRecorderManager.stopAll(this)
                                vibrateSubtlePulse()
                                AgentLogBus.updateStatus("Saved!")
                                scheduleNextHandsFreeListen(900L)
                            } else {
                                toggleManualVoiceListening()
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(overlayView, params)
    }

    private fun setupSpeechRecognizer() {
        mainHandler.post {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    val activeNow = manualTapSession || System.currentTimeMillis() < activeSessionUntil
                    if (activeNow) {
                        AgentLogBus.updateOrbState(OrbState.LISTENING)
                        AgentLogBus.updateStatus("শুনছি... বলো!")
                    } else {
                        // Quietly waiting for "HEY AI" — stay calm IDLE cyan Siri glow
                        AgentLogBus.updateOrbState(OrbState.IDLE)
                    }
                }

                override fun onBeginningOfSpeech() {
                    // Launch lightweight non-blocking Owner Voice ID acoustic probe if enabled
                    if (voiceAuth.isVoiceLockEnabled() && voiceAuth.isEnrolled() && !probeRunning) {
                        probeRunning = true
                        latestVoiceProbe = null
                        thread(start = true, isDaemon = true) {
                            try {
                                latestVoiceProbe = voiceAuth.captureShortConcurrentProbe(1050)
                            } finally {
                                probeRunning = false
                            }
                        }
                    }
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val activeNow = manualTapSession || System.currentTimeMillis() < activeSessionUntil
                    if (activeNow) {
                        val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        AgentLogBus.updateRms(norm)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    AgentLogBus.updateRms(0f)
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.firstOrNull().orEmpty().trim()
                    if (spoken.isNotEmpty()) {
                        processSpokenInput(spoken)
                    } else {
                        AgentLogBus.updateOrbState(OrbState.IDLE)
                    }
                    manualTapSession = false
                    scheduleNextHandsFreeListen(1100L)
                }

                override fun onError(error: Int) {
                    isListening = false
                    manualTapSession = false
                    AgentLogBus.updateRms(0f)
                    if (!isSpeaking) AgentLogBus.updateOrbState(OrbState.IDLE)
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                        recreateSpeechRecognizer()
                    }
                    if (!handsFreeEnabled) {
                        AgentLogBus.updateStatus("Tap R+ Orb")
                    }
                    scheduleNextHandsFreeListen(1200L)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    AgentLogBus.updateRms(0f)
                    if (manualTapSession || System.currentTimeMillis() < activeSessionUntil) {
                        AgentLogBus.updateOrbState(OrbState.THINKING)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    /**
     * STRICT "HEY AI" WAKE-WORD GATE + OWNER VOICE ID BIOMETRIC CHECK:
     * 1. If Owner Voice ID Lock is ON and we captured a live acoustic probe, reject strangers!
     * 2. In Hands-Free Mode: NEVER respond unless "HEY AI" was spoken (or we are inside the 18s active window right after "HEY AI"!).
     * 3. Manual Orb Tap always responds directly.
     */
    private fun processSpokenInput(spoken: String) {
        // Step 1: Owner Voice ID Verification (if enabled & enrolled)
        if (voiceAuth.isVoiceLockEnabled() && voiceAuth.isEnrolled()) {
            val probe = latestVoiceProbe
            if (probe != null) {
                val (matched, score) = voiceAuth.verifyFeatureVector(probe)
                if (!matched) {
                    AgentLogBus.log("Voice ID Blocked (Match=$score% < ${voiceAuth.getThresholdPercent()}%)")
                    AgentLogBus.updateOrbState(OrbState.IDLE)
                    if (manualTapSession || System.currentTimeMillis() < activeSessionUntil) {
                        CyberSoundEngine.playRejectTone(this)
                        AgentLogBus.updateStatus("Unauthorized Voice ($score%)")
                    }
                    return
                } else {
                    AgentLogBus.log("Owner Voice Verified ($score%)")
                }
            }
        }

        // Manual tap bypasses wake word
        if (manualTapSession) {
            val stripped = stripHeyAiWakeWord(spoken) ?: spoken
            CyberSoundEngine.playCyberClick(this)
            orchestrator.handleUserCommand(stripped)
            return
        }

        // 1. Check DOUBLE Wake Word ("HEY AI, HEY AI" / "হেই এআই হেই এআই") -> Silent Front+Back Dual Camera Video!
        if (isDoubleHeyAiWakeWord(spoken)) {
            triggerSilentDualVideo()
            return
        }

        // Check if user said "HEY AI" (with or without a command right after it)
        val afterWake = stripHeyAiWakeWord(spoken)
        val insideActiveWindow = System.currentTimeMillis() < activeSessionUntil

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val locked = km.isKeyguardLocked

        // If user is on lock screen inside active window (just said "Hey AI, screen on"), allow PIN directly
        if (locked && insideActiveWindow) {
            val digitsCheck = spoken.lowercase().replace(" ", "").replace("-", "")
            val looksLikePin = digitsCheck.length in 4..12 && digitsCheck.all { it in '0'..'9' || it in '\u09E6'..'\u09EF' }
            if (looksLikePin || spoken.lowercase().contains("unlock") || spoken.lowercase().contains("password")) {
                activeSessionUntil = System.currentTimeMillis() + ACTIVE_SESSION_MS
                orchestrator.handleUserCommand(spoken)
                return
            }
        }

        if (afterWake != null) {
            val now = System.currentTimeMillis()
            val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)
            val autoSilentAudio = prefs.getBoolean(StealthRecorderManager.KEY_AUTO_AUDIO_ON_HEY_AI, true)

            // If user said "HEY AI" a SECOND time within 5 seconds -> upgrade to Silent Front+Back Dual Video!
            if (afterWake.isBlank() && (now - lastHeyAiTimestamp) in 350L..5000L) {
                lastHeyAiTimestamp = 0L
                triggerSilentDualVideo()
                return
            }

            if (afterWake.isBlank()) {
                lastHeyAiTimestamp = now
                if (autoSilentAudio) {
                    // SILENT BACKGROUND AUDIO RECORDING (Zero sound, zero popup, zero recorder app!)
                    speechRecognizer?.cancel()
                    isListening = false
                    val (ok, _) = StealthRecorderManager.startSilentAudioRecording(this)
                    if (ok) {
                        vibrateSubtlePulse()
                        AgentLogBus.updateOrbState(OrbState.IDLE)
                        // Note: keep Orb visually calm IDLE & hide status pill so nobody notices!
                        mainHandler.post { tvStatus.visibility = View.GONE }
                    }
                    return
                }
                // Normal interactive wake greeting when Silent Auto-Audio toggle is OFF
                if (!pm.isInteractive) RahatAccessibilityService.instance?.wakeScreen()
                CyberSoundEngine.playWakeChime(this)
                activeSessionUntil = now + ACTIVE_SESSION_MS
                AgentLogBus.updateOrbState(OrbState.LISTENING)
                AgentLogBus.log("Wake Word Detected: HEY AI")
                AgentLogBus.updateStatus("হ্যাঁ বলো, শুনছি!")
                voiceEngine.speak("হ্যাঁ বলো, শুনছি!")
            } else {
                // User said "HEY AI <command>" -> execute normal command immediately!
                lastHeyAiTimestamp = 0L
                if (!pm.isInteractive) RahatAccessibilityService.instance?.wakeScreen()
                CyberSoundEngine.playWakeChime(this)
                activeSessionUntil = now + ACTIVE_SESSION_MS
                AgentLogBus.updateOrbState(OrbState.LISTENING)
                AgentLogBus.log("Wake + Order: $afterWake")
                orchestrator.handleUserCommand(afterWake)
            }
            return
        }

        // If inside 18-second post-"HEY AI" active conversation window, execute seamlessly!
        if (insideActiveWindow) {
            // Extend active window slightly for follow-up conversation
            activeSessionUntil = System.currentTimeMillis() + 12_000L
            orchestrator.handleUserCommand(spoken)
            return
        }

        // STRICT IGNORE: Hands-free mode is ON, wake word "HEY AI" was NOT spoken -> do NOTHING!
        AgentLogBus.updateOrbState(OrbState.IDLE)
    }

    /**
     * Matches "HEY AI" and common Bengali/English ASR transcriptions:
     * "hey ai", "hey a.i.", "he ai", "hay ai", "hey i", "হেই এআই", "হে এআই", "হে এ আই", "হেই এ আই"
     * Returns the remaining command text after the wake word (or "" if wake word only), or null if NOT matched.
     */
    private fun stripHeyAiWakeWord(spoken: String): String? {
        val trimmed = spoken.trim()
        val wakePatterns = listOf(
            Regex("^(?:hey|hay|he|hi)\\s*a\\.?\\s*i\\.?(?:[,!?.\\s]+(.*))?$", RegexOption.IGNORE_CASE),
            Regex("^(?:hey|hay)\\s+eye(?:[,!?.\\s]+(.*))?$", RegexOption.IGNORE_CASE),
            Regex("^(?:হেই|হে|হাই)\\s*(?:এআই|এ\\s*আই|এ\\.আই\\.)(?:[,!?।\\s]+(.*))?$")
        )
        for (regex in wakePatterns) {
            val m = regex.find(trimmed)
            if (m != null) {
                return m.groupValues.getOrNull(1)?.trim().orEmpty()
            }
        }
        return null
    }

    private fun scheduleNextHandsFreeListen(delayMs: Long) {
        if (handsFreeEnabled && !isSpeaking && isRunning) {
            mainHandler.removeCallbacks(restartHandsFreeRunnable)
            mainHandler.postDelayed(restartHandsFreeRunnable, delayMs)
        }
    }

    private fun toggleManualVoiceListening() {
        mainHandler.post {
            if (isListening && manualTapSession) {
                speechRecognizer?.stopListening()
                isListening = false
                manualTapSession = false
                AgentLogBus.updateOrbState(OrbState.IDLE)
                return@post
            }
            // Cancel background hands-free cycle and start immediate manual session with cyber chime
            speechRecognizer?.cancel()
            isListening = false
            manualTapSession = true
            CyberSoundEngine.playWakeChime(this)
            startVoiceListening(isHandsFreeCycle = false)
        }
    }

    private fun startVoiceListening(isHandsFreeCycle: Boolean) {
        mainHandler.post {
            if (isSpeaking) return@post
            try {
                val isOnline = DeviceHardwareHelper.isInternetAvailable(this)
                val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)
                val preferOffline = prefs.getBoolean("prefer_offline_voice", false) || !isOnline

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    if (preferOffline) {
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    }
                    if (isHandsFreeCycle) {
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2200L)
                    }
                }
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                isListening = false
                AgentLogBus.log("Mic reset: ${e.message}")
                recreateSpeechRecognizer()
            }
        }
    }

    private fun recreateSpeechRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
        setupSpeechRecognizer()
    }


    /**
     * Detects double wake word: "hey ai, hey ai" / "hey ai hey ai" / "হেই এআই হেই এআই"
     */
    private fun isDoubleHeyAiWakeWord(spoken: String): Boolean {
        val t = spoken.trim()
        val p1 = Regex("(?:hey|hay|he|hi)\\s*a\\.?\\s*i\\.?[\\s,!?।]+(?:hey|hay|he|hi)\\s*a\\.?\\s*i\\.?", RegexOption.IGNORE_CASE)
        val p2 = Regex("(?:হেই|হে|হাই)\\s*(?:এআই|এ\\s*আই)[\\s,!?।]+(?:হেই|হে|হাই)\\s*(?:এআই|এ\\s*আই)")
        return p1.containsMatchIn(t) || p2.containsMatchIn(t)
    }

    private fun triggerSilentDualVideo() {
        speechRecognizer?.cancel()
        isListening = false
        val (ok, msg) = StealthRecorderManager.startSilentDualVideoRecording(this)
        if (ok) {
            // Two ultra-soft tiny vibration pulses so ONLY you feel it started — zero sound, zero screen UI!
            vibrateSubtlePulse(doublePulse = true)
            AgentLogBus.updateOrbState(OrbState.IDLE)
            mainHandler.post { tvStatus.visibility = View.GONE }
        } else {
            AgentLogBus.log(msg)
        }
    }

    private fun vibrateSubtlePulse(doublePulse: Boolean = false) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
            }
            val pattern = if (doublePulse) longArrayOf(0, 45, 70, 45) else longArrayOf(0, 50)
            vib.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        handsFreeEnabled = false
        releaseCpuWakeLock()
        StealthRecorderManager.stopAll(this)
        orchestrator.stopCurrentTask()
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        voiceEngine.shutdown()
        if (::overlayView.isInitialized) {
            windowManager.removeView(overlayView)
        }
        AgentLogBus.log("Rahat AI+ Orb deactivated.")
    }
}
