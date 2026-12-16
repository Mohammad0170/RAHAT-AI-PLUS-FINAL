package com.rahatai.plus

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var headerOrbView: GlowingOrbView
    private lateinit var tvHeroStatus: TextView
    private lateinit var tvOnlineBadge: TextView
    private lateinit var tvStatModel: TextView
    private lateinit var tvStatVoiceId: TextView
    private lateinit var tvStatBattery: TextView

    // Tabs & Panels
    private lateinit var tabHud: TextView
    private lateinit var tabMind: TextView
    private lateinit var tabSystem: TextView
    private lateinit var tabMemory: TextView
    private lateinit var panelHud: View
    private lateinit var panelMind: View
    private lateinit var panelSystem: View
    private lateinit var panelMemory: View

    // HUD
    private lateinit var btnToggleRahat: TextView
    private lateinit var btnStopStealthRec: TextView
    private lateinit var etTestCommand: EditText
    private lateinit var tvAgentLog: TextView

    // Voice & ID
    private lateinit var swOwnerVoiceLock: SwitchCompat
    private lateinit var tvVoiceIdStatus: TextView
    private lateinit var pbVoiceEnroll: ProgressBar
    private lateinit var btnEnrollVoice: TextView
    private lateinit var sbVoiceSensitivity: SeekBar
    private lateinit var tvVoiceSensLabel: TextView
    private lateinit var rbMaleVoice: RadioButton
    private lateinit var rbFemaleVoice: RadioButton
    private lateinit var sbPitch: SeekBar
    private lateinit var sbSpeed: SeekBar
    private lateinit var tvPitchLabel: TextView
    private lateinit var tvSpeedLabel: TextView
    private lateinit var spBanglaVoice: Spinner
    private lateinit var etNickname: EditText
    private lateinit var rbPersonaFriend: RadioButton
    private lateinit var rbPersonaJarvis: RadioButton
    private lateinit var rbPersonaCoach: RadioButton
    private lateinit var etApiKey: EditText
    private lateinit var rbFlash: RadioButton
    private lateinit var rbPro: RadioButton

    // Control & System
    private lateinit var tvPermStatus: TextView
    private lateinit var swAutoAudioHeyAi: SwitchCompat
    private lateinit var tvRecFolderLabel: TextView
    private lateinit var swHandsFree: SwitchCompat
    private lateinit var swCyberSounds: SwitchCompat
    private lateinit var swVoiceUnlock: SwitchCompat
    private lateinit var swOfflineVoice: SwitchCompat
    private lateinit var swAutoSpeaker: SwitchCompat
    private lateinit var sbScrollInterval: SeekBar
    private lateinit var tvScrollSpeedLabel: TextView

    // Memory
    private lateinit var etCustomTrigger: EditText
    private lateinit var etCustomActions: EditText
    private lateinit var tvCustomCmdList: TextView
    private lateinit var etAddMemory: EditText
    private lateinit var tvMemoryVault: TextView

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var memoryStore: RahatMemoryStore
    private lateinit var customStore: CustomCommandStore
    private lateinit var voiceEngine: VoiceEngine
    private lateinit var voiceAuth: OwnerVoiceAuthenticator
    private var availableVoices: List<VoiceOption> = emptyList()
    private lateinit var testOrchestrator: RahatOrchestrator

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: Exception) {}
            StealthRecorderManager.saveCustomFolder(this, treeUri)
            tvRecFolderLabel.text = "Save Folder: ${StealthRecorderManager.getSelectedFolderLabel(this)}"
            Toast.makeText(this, "Save folder updated!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupTabs()

        memoryStore = RahatMemoryStore(this)
        customStore = CustomCommandStore(this)
        voiceAuth = OwnerVoiceAuthenticator(this)
        voiceEngine = VoiceEngine(this, onReady = { runOnUiThread { populateBanglaVoicesSpinner() } })
        testOrchestrator = RahatOrchestrator(this, memoryStore) { msg ->
            voiceEngine.speak(msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

        loadSavedSettings()
        setupListeners()
        observeState()
    }

    private fun bindViews() {
        headerOrbView = findViewById(R.id.headerOrbView)
        tvHeroStatus = findViewById(R.id.tvHeroStatus)
        tvOnlineBadge = findViewById(R.id.tvOnlineBadge)
        tvStatModel = findViewById(R.id.tvStatModel)
        tvStatVoiceId = findViewById(R.id.tvStatVoiceId)
        tvStatBattery = findViewById(R.id.tvStatBattery)

        tabHud = findViewById(R.id.tabHud)
        tabMind = findViewById(R.id.tabMind)
        tabSystem = findViewById(R.id.tabSystem)
        tabMemory = findViewById(R.id.tabMemory)
        panelHud = findViewById(R.id.panelHud)
        panelMind = findViewById(R.id.panelMind)
        panelSystem = findViewById(R.id.panelSystem)
        panelMemory = findViewById(R.id.panelMemory)

        btnToggleRahat = findViewById(R.id.btnToggleRahat)
        btnStopStealthRec = findViewById(R.id.btnStopStealthRec)
        etTestCommand = findViewById(R.id.etTestCommand)
        tvAgentLog = findViewById(R.id.tvAgentLog)

        swOwnerVoiceLock = findViewById(R.id.swOwnerVoiceLock)
        tvVoiceIdStatus = findViewById(R.id.tvVoiceIdStatus)
        pbVoiceEnroll = findViewById(R.id.pbVoiceEnroll)
        btnEnrollVoice = findViewById(R.id.btnEnrollVoice)
        sbVoiceSensitivity = findViewById(R.id.sbVoiceSensitivity)
        tvVoiceSensLabel = findViewById(R.id.tvVoiceSensLabel)

        rbMaleVoice = findViewById(R.id.rbMaleVoice)
        rbFemaleVoice = findViewById(R.id.rbFemaleVoice)
        sbPitch = findViewById(R.id.sbPitch)
        sbSpeed = findViewById(R.id.sbSpeed)
        tvPitchLabel = findViewById(R.id.tvPitchLabel)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        spBanglaVoice = findViewById(R.id.spBanglaVoice)
        etNickname = findViewById(R.id.etNickname)
        rbPersonaFriend = findViewById(R.id.rbPersonaFriend)
        rbPersonaJarvis = findViewById(R.id.rbPersonaJarvis)
        rbPersonaCoach = findViewById(R.id.rbPersonaCoach)
        etApiKey = findViewById(R.id.etApiKey)
        rbFlash = findViewById(R.id.rbFlash)
        rbPro = findViewById(R.id.rbPro)

        tvPermStatus = findViewById(R.id.tvPermStatus)
        swAutoAudioHeyAi = findViewById(R.id.swAutoAudioHeyAi)
        tvRecFolderLabel = findViewById(R.id.tvRecFolderLabel)
        swHandsFree = findViewById(R.id.swHandsFree)
        swCyberSounds = findViewById(R.id.swCyberSounds)
        swVoiceUnlock = findViewById(R.id.swVoiceUnlock)
        swOfflineVoice = findViewById(R.id.swOfflineVoice)
        swAutoSpeaker = findViewById(R.id.swAutoSpeaker)
        sbScrollInterval = findViewById(R.id.sbScrollInterval)
        tvScrollSpeedLabel = findViewById(R.id.tvScrollSpeedLabel)

        etCustomTrigger = findViewById(R.id.etCustomTrigger)
        etCustomActions = findViewById(R.id.etCustomActions)
        tvCustomCmdList = findViewById(R.id.tvCustomCmdList)
        etAddMemory = findViewById(R.id.etAddMemory)
        tvMemoryVault = findViewById(R.id.tvMemoryVault)
    }

    private fun setupTabs() {
        val tabs = listOf(tabHud, tabMind, tabSystem, tabMemory)
        val panels = listOf(panelHud, panelMind, panelSystem, panelMemory)

        fun selectTab(index: Int) {
            CyberSoundEngine.playCyberClick(this)
            tabs.forEachIndexed { i, tv ->
                if (i == index) {
                    tv.setBackgroundResource(R.drawable.bg_ios_tab_active)
                    tv.setTextColor(Color.WHITE)
                    panels[i].visibility = View.VISIBLE
                } else {
                    tv.setBackgroundResource(R.drawable.bg_ios_tab_idle)
                    tv.setTextColor(Color.parseColor("#98989F"))
                    panels[i].visibility = View.GONE
                }
            }
        }

        tabHud.setOnClickListener { selectTab(0) }
        tabMind.setOnClickListener { selectTab(1) }
        tabSystem.setOnClickListener { selectTab(2) }
        tabMemory.setOnClickListener { selectTab(3) }
    }

    private fun loadSavedSettings() {
        val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)

        etApiKey.setText(prefs.getString("gemini_api_key", ""))
        val model = prefs.getString("gemini_model", RahatBrain.DEFAULT_FAST_MODEL) ?: RahatBrain.DEFAULT_FAST_MODEL
        if (model.contains("pro", ignoreCase = true)) rbPro.isChecked = true else rbFlash.isChecked = true

        val gender = prefs.getString("voice_gender", "MALE")
        if (gender == "MALE") rbMaleVoice.isChecked = true else rbFemaleVoice.isChecked = true

        val pitch = prefs.getFloat("voice_pitch", 1.0f)
        val speed = prefs.getFloat("voice_speed", 1.0f)
        sbPitch.progress = ((pitch - 0.5f) * 100f).toInt().coerceIn(0, 120)
        sbSpeed.progress = ((speed - 0.5f) * 100f).toInt().coerceIn(0, 120)
        tvPitchLabel.text = String.format(Locale.US, "Voice Pitch: %.2fx", pitch)
        tvSpeedLabel.text = String.format(Locale.US, "Voice Speed: %.2fx", speed)

        etNickname.setText(prefs.getString("user_nickname", "Rahat"))
        when (prefs.getString("persona_mode", "FRIEND")) {
            "JARVIS" -> rbPersonaJarvis.isChecked = true
            "COACH" -> rbPersonaCoach.isChecked = true
            else -> rbPersonaFriend.isChecked = true
        }

        swOwnerVoiceLock.isChecked = prefs.getBoolean("owner_voice_lock", false)
        val thresh = prefs.getInt("owner_voice_threshold", 68)
        sbVoiceSensitivity.progress = (thresh - 55).coerceIn(0, 35)
        updateVoiceSensLabel(thresh)
        refreshVoiceIdUi()

        swAutoAudioHeyAi.isChecked = prefs.getBoolean(StealthRecorderManager.KEY_AUTO_AUDIO_ON_HEY_AI, true)
        tvRecFolderLabel.text = "Save Folder: ${StealthRecorderManager.getSelectedFolderLabel(this)}"
        swHandsFree.isChecked = prefs.getBoolean("hands_free_wake", false)
        swCyberSounds.isChecked = prefs.getBoolean("cyber_sounds_enabled", true)
        swVoiceUnlock.isChecked = prefs.getBoolean("voice_pin_unlock", true)
        swOfflineVoice.isChecked = prefs.getBoolean("prefer_offline_voice", false)
        swAutoSpeaker.isChecked = prefs.getBoolean("auto_speakerphone", true)

        val scrollSec = prefs.getInt("auto_scroll_sec", 6)
        sbScrollInterval.progress = (scrollSec - 3).coerceIn(0, 17)
        tvScrollSpeedLabel.text = "Reels Auto-Scroll Interval: $scrollSec sec"

        refreshTelemetry()
    }

    private fun setupListeners() {
        val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)

        // Hero Orb Tap plays cyber chime & speaks greeting
        headerOrbView.setOnClickListener {
            CyberSoundEngine.playWakeChime(this)
            val nick = etNickname.text.toString().trim().ifBlank { "Rahat" }
            voiceEngine.speak("হ্যাঁ $nick, বলো কী করতে হবে?")
        }

        // Master Floating Orb Activation
        btnToggleRahat.setOnClickListener {
            if (RahatOverlayService.isRunning) {
                stopService(Intent(this, RahatOverlayService::class.java))
                updateToggleUi(false)
            } else {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "Control tab theke age Siri Floating Orb permission allow koro!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val intent = Intent(this, RahatOverlayService::class.java)
                ContextCompat.startForegroundService(this, intent)
                updateToggleUi(true)
            }
        }

        btnStopStealthRec.setOnClickListener {
            val msg = StealthRecorderManager.stopAll(this)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

        swAutoAudioHeyAi.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(StealthRecorderManager.KEY_AUTO_AUDIO_ON_HEY_AI, checked).apply()
        }

        findViewById<View>(R.id.btnChooseRecFolder).setOnClickListener {
            folderPickerLauncher.launch(null)
        }

        findViewById<View>(R.id.btnResetRecFolder).setOnClickListener {
            StealthRecorderManager.resetFolderToDefault(this)
            tvRecFolderLabel.text = "Save Folder: ${StealthRecorderManager.getSelectedFolderLabel(this)}"
            Toast.makeText(this, "Reset to Internal Storage / Music / RahatAI", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnQuickRecAudio).setOnClickListener {
            val (_, msg) = StealthRecorderManager.startSilentAudioRecording(this)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnQuickRecVideo).setOnClickListener {
            val (_, msg) = StealthRecorderManager.startSilentDualVideoRecording(this)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnQuickRecStop).setOnClickListener {
            val msg = StealthRecorderManager.stopAll(this)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

        findViewById<View>(R.id.btnRunTest).setOnClickListener {
            val cmd = etTestCommand.text.toString().trim()
            if (cmd.isNotEmpty()) {
                CyberSoundEngine.playCyberClick(this)
                testOrchestrator.handleUserCommand(cmd)
            }
        }

        findViewById<View>(R.id.chipTorch).setOnClickListener {
            val ok = DeviceHardwareHelper.toggleFlashlight(this)
            CyberSoundEngine.playCyberClick(this)
            Toast.makeText(this, if (ok) "Flashlight toggled" else "Flashlight unavailable", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.chipFiles).setOnClickListener {
            testOrchestrator.handleUserCommand("open files")
        }
        findViewById<View>(R.id.chipSound).setOnClickListener {
            CyberSoundEngine.playWakeChime(this)
        }
        findViewById<View>(R.id.chipLock).setOnClickListener {
            testOrchestrator.handleUserCommand("screen off")
        }

        // ================= OWNER VOICE ID BIOMETRIC LISTENERS =================
        swOwnerVoiceLock.setOnCheckedChangeListener { _, checked ->
            if (checked && !voiceAuth.isEnrolled()) {
                Toast.makeText(this, "Age nicher button theke 3 bar 'Hey AI' record kore Voice ID enroll koro!", Toast.LENGTH_LONG).show()
            }
            prefs.edit().putBoolean("owner_voice_lock", checked).apply()
            refreshTelemetry()
            refreshVoiceIdUi()
        }

        btnEnrollVoice.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Age Control tab theke Microphone permission allow koro!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Temporarily pause floating hands-free while enrolling so mic is 100% free
            val wasRunning = RahatOverlayService.isRunning
            if (wasRunning) stopService(Intent(this, RahatOverlayService::class.java))

            btnEnrollVoice.isEnabled = false
            btnEnrollVoice.text = "SPEAK 'HEY AI' NOW..."
            tvVoiceIdStatus.text = "Listening (2 sec)... Bolo: 'HEY AI'"
            CyberSoundEngine.playWakeChime(this)

            uiScope.launch {
                val (ok, msg) = voiceAuth.recordEnrollmentSample()
                btnEnrollVoice.isEnabled = true
                refreshVoiceIdUi()
                refreshTelemetry()
                if (ok) CyberSoundEngine.playSuccessPing(this@MainActivity) else CyberSoundEngine.playRejectTone(this@MainActivity)
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                voiceEngine.speak(msg)

                if (wasRunning) {
                    ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, RahatOverlayService::class.java))
                }
            }
        }

        findViewById<View>(R.id.btnVerifyVoiceTest).setOnClickListener {
            if (!voiceAuth.isEnrolled()) {
                Toast.makeText(this, "Age 3 bar 'Hey AI' record kore Voice ID enroll koro!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val wasRunning = RahatOverlayService.isRunning
            if (wasRunning) stopService(Intent(this, RahatOverlayService::class.java))

            tvVoiceIdStatus.text = "Testing voice (2 sec)... Bolo: 'HEY AI'"
            CyberSoundEngine.playCyberClick(this)

            uiScope.launch {
                val (matched, score) = voiceAuth.testLiveVoiceMatch()
                val resText = if (matched) {
                    CyberSoundEngine.playSuccessPing(this@MainActivity)
                    "MATCHED! Owner Verified ($score%)"
                } else {
                    CyberSoundEngine.playRejectTone(this@MainActivity)
                    "REJECTED! Different Voice ($score%)"
                }
                tvVoiceIdStatus.text = resText
                Toast.makeText(this@MainActivity, resText, Toast.LENGTH_LONG).show()

                if (wasRunning) {
                    ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, RahatOverlayService::class.java))
                }
            }
        }

        findViewById<View>(R.id.btnResetVoiceId).setOnClickListener {
            voiceAuth.resetEnrollment()
            prefs.edit().putBoolean("owner_voice_lock", false).apply()
            swOwnerVoiceLock.isChecked = false
            refreshVoiceIdUi()
            refreshTelemetry()
            Toast.makeText(this, "Voice ID reset complete.", Toast.LENGTH_SHORT).show()
        }

        sbVoiceSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val t = 55 + progress
                updateVoiceSensLabel(t)
                prefs.edit().putInt("owner_voice_threshold", t).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // ================= VOICE STUDIO LISTENERS =================
        sbPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val p = 0.5f + (progress / 100f)
                tvPitchLabel.text = String.format(Locale.US, "Voice Pitch: %.2fx", p)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val s = 0.5f + (progress / 100f)
                tvSpeedLabel.text = String.format(Locale.US, "Voice Speed: %.2fx", s)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        findViewById<View>(R.id.btnTestVoice).setOnClickListener {
            saveMindSettings(showToast = false)
            val nick = etNickname.text.toString().trim().ifBlank { "Rahat" }
            voiceEngine.speak("হ্যালো $nick! আমি তোমার বন্ধু রাহাত এআই প্লাস। বলো, আজকে তোমার কী সাহায্য করতে পারি?")
        }

        findViewById<View>(R.id.btnInstallTts).setOnClickListener {
            Toast.makeText(this, "Install Voice Data -> Bengali (Bangladesh) select koro", Toast.LENGTH_LONG).show()
            voiceEngine.openInstallTtsData()
        }

        spBanglaVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = availableVoices.getOrNull(position) ?: return
                prefs.edit().putString("custom_voice_id", chosen.id).apply()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<View>(R.id.btnSaveMindSettings).setOnClickListener {
            saveMindSettings(showToast = true)
            CyberSoundEngine.playSuccessPing(this)
        }

        // ================= CONTROL & SYSTEM LISTENERS =================
        findViewById<View>(R.id.btnCorePerms).setOnClickListener {
            val perms = mutableListOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.CAMERA,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.SEND_SMS
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 200)
        }

        findViewById<View>(R.id.btnOverlayPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        findViewById<View>(R.id.btnWriteSettingsPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }

        findViewById<View>(R.id.btnAccessibilityPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        swHandsFree.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("hands_free_wake", checked).apply()
            notifyOverlaySettingsChanged()
        }
        swCyberSounds.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("cyber_sounds_enabled", checked).apply()
            if (checked) CyberSoundEngine.playWakeChime(this)
        }
        swVoiceUnlock.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("voice_pin_unlock", checked).apply()
        }
        swOfflineVoice.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("prefer_offline_voice", checked).apply()
        }
        swAutoSpeaker.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("auto_speakerphone", checked).apply()
        }

        sbScrollInterval.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sec = progress + 3
                tvScrollSpeedLabel.text = "Reels Auto-Scroll Interval: $sec sec"
                prefs.edit().putInt("auto_scroll_sec", sec).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // ================= TEACH NEW CUSTOM COMMAND LISTENER =================
        findViewById<View>(R.id.btnSaveCustomCmd).setOnClickListener {
            val trig = etCustomTrigger.text.toString().trim()
            val acts = etCustomActions.text.toString().trim()
            if (trig.isNotEmpty() && acts.isNotEmpty()) {
                customStore.saveRoutine(trig, acts)
                etCustomTrigger.setText("")
                etCustomActions.setText("")
                tvCustomCmdList.text = customStore.getUiSummary()
                CyberSoundEngine.playSuccessPing(this)
                Toast.makeText(this, "New Command Saved! Say '$trig'", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Trigger ar Actions duitai likho!", Toast.LENGTH_SHORT).show()
            }
        }

        // ================= MEMORY VAULT LISTENERS =================
        findViewById<View>(R.id.btnAddMemory).setOnClickListener {
            val fact = etAddMemory.text.toString().trim()
            if (fact.isNotEmpty()) {
                memoryStore.saveMemoryFact(fact)
                etAddMemory.setText("")
                CyberSoundEngine.playSuccessPing(this)
                Toast.makeText(this, "Saved to Permanent Memory!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnClearMemory).setOnClickListener {
            memoryStore.clearAll()
            Toast.makeText(this, "Memory Vault cleared.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshVoiceIdUi() {
        val count = voiceAuth.getSampleCount()
        pbVoiceEnroll.progress = count.coerceIn(0, OwnerVoiceAuthenticator.REQUIRED_SAMPLES)
        if (voiceAuth.isEnrolled()) {
            btnEnrollVoice.text = "RE-ENROLL (3/3)"
            val lockTxt = if (voiceAuth.isVoiceLockEnabled()) "ACTIVE — Ignoring strangers" else "Enrolled (Switch is OFF)"
            tvVoiceIdStatus.text = "Voiceprint Ready: $lockTxt"
        } else {
            btnEnrollVoice.text = "RECORD SAMPLE ($count/3)"
            tvVoiceIdStatus.text = "Voiceprint: $count/3 recorded. Tap button & say 'HEY AI'."
        }
    }

    private fun updateVoiceSensLabel(threshold: Int) {
        val level = when {
            threshold < 63 -> "Relaxed"
            threshold > 74 -> "Strict"
            else -> "Balanced"
        }
        tvVoiceSensLabel.text = "Voice Match Strictness: $level ($threshold%)"
    }

    private fun saveMindSettings(showToast: Boolean) {
        val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)
        val gender = if (rbMaleVoice.isChecked) "MALE" else "FEMALE"
        val pitch = 0.5f + (sbPitch.progress / 100f)
        val speed = 0.5f + (sbSpeed.progress / 100f)
        val nick = etNickname.text.toString().trim().ifBlank { "Rahat" }
        val persona = when {
            rbPersonaJarvis.isChecked -> "JARVIS"
            rbPersonaCoach.isChecked -> "COACH"
            else -> "FRIEND"
        }
        val key = etApiKey.text.toString().trim()
        val model = if (rbPro.isChecked) RahatBrain.DEFAULT_PRO_MODEL else RahatBrain.DEFAULT_FAST_MODEL

        prefs.edit()
            .putString("voice_gender", gender)
            .putFloat("voice_pitch", pitch)
            .putFloat("voice_speed", speed)
            .putString("user_nickname", nick)
            .putString("persona_mode", persona)
            .putString("gemini_api_key", key)
            .putString("gemini_model", model)
            .apply()

        refreshTelemetry()
        notifyOverlaySettingsChanged()
        if (showToast) {
            Toast.makeText(this, "Rahat AI+ Neural Settings Saved!", Toast.LENGTH_SHORT).show()
            AgentLogBus.log("Settings updated: Voice=$gender, Persona=$persona, Model=$model")
        }
    }

    private fun observeState() {
        uiScope.launch { AgentLogBus.logs.collect { tvAgentLog.text = it } }
        uiScope.launch {
            AgentLogBus.memoryPreview.collect { if (it.isNotEmpty()) tvMemoryVault.text = it }
        }
        uiScope.launch { AgentLogBus.orbState.collect { headerOrbView.orbState = it } }
        uiScope.launch { AgentLogBus.rms.collect { headerOrbView.rmsLevel = it } }
        uiScope.launch {
            AgentLogBus.recordingState.collect { st ->
                if (st.isNotEmpty()) {
                    btnStopStealthRec.visibility = View.VISIBLE
                    btnStopStealthRec.text = "STOP & SAVE ($st)"
                } else {
                    btnStopStealthRec.visibility = View.GONE
                }
            }
        }
    }

    private fun notifyOverlaySettingsChanged() {
        if (RahatOverlayService.isRunning) {
            startService(Intent(this, RahatOverlayService::class.java).apply {
                action = RahatOverlayService.ACTION_UPDATE_SETTINGS
            })
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsStatus()
        refreshTelemetry()
        refreshVoiceIdUi()
        updateToggleUi(RahatOverlayService.isRunning)
        tvMemoryVault.text = memoryStore.getUiSummary()
        tvCustomCmdList.text = customStore.getUiSummary()
    }

    private fun refreshTelemetry() {
        val prefs = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE)
        val model = prefs.getString("gemini_model", RahatBrain.DEFAULT_FAST_MODEL) ?: RahatBrain.DEFAULT_FAST_MODEL
        tvStatModel.text = model.removePrefix("gemini-").take(14)
        tvStatVoiceId.text = when {
            voiceAuth.isVoiceLockEnabled() && voiceAuth.isEnrolled() -> "LOCKED"
            voiceAuth.isEnrolled() -> "READY"
            else -> "OFF"
        }
        tvStatBattery.text = "${DeviceHardwareHelper.getBatteryPercent(this)}%"
    }

    private fun updateToggleUi(active: Boolean) {
        if (active) {
            btnToggleRahat.text = "Stop Floating Siri Orb"
            btnToggleRahat.setBackgroundResource(R.drawable.bg_ios_btn_danger)
            btnToggleRahat.setTextColor(Color.WHITE)
            tvOnlineBadge.text = "Active"
            tvOnlineBadge.setTextColor(Color.parseColor("#30D158"))
            tvHeroStatus.text = "Active • Say \"HEY AI\" Anytime"
        } else {
            btnToggleRahat.text = "Activate Floating Siri Orb"
            btnToggleRahat.setBackgroundResource(R.drawable.bg_ios_btn_primary)
            btnToggleRahat.setTextColor(Color.WHITE)
            tvOnlineBadge.text = "Standby"
            tvOnlineBadge.setTextColor(Color.parseColor("#FF9F0A"))
            tvHeroStatus.text = "Say \"HEY AI\" Anytime"
        }
    }

    private fun refreshPermissionsStatus() {
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val callOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val contactsOk = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val smsOk = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        val overlayOk = Settings.canDrawOverlays(this)
        val writeOk = Settings.System.canWrite(this)
        val accOk = RahatAccessibilityService.instance != null

        tvPermStatus.text = buildString {
            appendLine("• Microphone & Camera: ${if (micOk && camOk) "Active" else "Required"}")
            appendLine("• Calls, Contacts & Offline SMS: ${if (callOk && contactsOk && smsOk) "Active" else "Required"}")
            appendLine("• Floating Siri Orb: ${if (overlayOk) "Active" else "Required"}")
            appendLine("• Brightness Control: ${if (writeOk) "Active" else "Optional"}")
            appendLine("• Full A-to-Z Control (Accessibility): ${if (accOk) "Active" else "Required"}")
        }.trim()
    }

    private fun populateBanglaVoicesSpinner() {
        availableVoices = voiceEngine.getAvailableBanglaVoices()
        val labels = if (availableVoices.isEmpty()) listOf("Auto (Best Bangladeshi Voice)") else availableVoices.map { it.label }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spBanglaVoice.adapter = adapter

        val savedId = getSharedPreferences("rahat_ai_prefs", MODE_PRIVATE).getString("custom_voice_id", "AUTO")
        val idx = availableVoices.indexOfFirst { it.id == savedId }
        if (idx >= 0) spBanglaVoice.setSelection(idx)
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        voiceEngine.shutdown()
    }
}
