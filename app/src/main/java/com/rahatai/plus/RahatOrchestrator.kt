package com.rahatai.plus

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

class RahatOrchestrator(
    private val context: Context,
    private val memoryStore: RahatMemoryStore,
    private val onSpeak: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var currentJob: Job? = null
    private val customStore = CustomCommandStore(context)

    fun stopCurrentTask() {
        currentJob?.cancel()
        AgentLogBus.updateOrbState(OrbState.IDLE)
        AgentLogBus.updateStatus("Rahat AI+ Online")
    }

    fun handleUserCommand(rawCommand: String) {
        currentJob?.cancel()
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return

        val prefs = context.getSharedPreferences("rahat_ai_prefs", Context.MODE_PRIVATE)
        val service = RahatAccessibilityService.instance
        val voiceUnlockEnabled = prefs.getBoolean("voice_pin_unlock", true)

        // 0. VOICE PIN / PASSWORD UNLOCK (Privacy-safe: never saved in voice log)
        if (service != null && voiceUnlockEnabled && service.isPhoneLocked()) {
            val extractedPin = extractPinOrPasswordWhenLocked(cmd)
            if (extractedPin != null) {
                AgentLogBus.log("Voice Unlock requested (PIN masked)")
                AgentLogBus.updateOrbState(OrbState.THINKING)
                AgentLogBus.updateStatus("Unlocking...")
                currentJob = scope.launch {
                    val unlocked = service.unlockWithPinOrPassword(extractedPin)
                    AgentLogBus.updateOrbState(OrbState.IDLE)
                    if (unlocked) {
                        CyberSoundEngine.playSuccessPing(context)
                        AgentLogBus.updateStatus("Unlocked!")
                        onSpeak("লক খুলে দিয়েছি।")
                    } else {
                        CyberSoundEngine.playRejectTone(context)
                        AgentLogBus.updateStatus("Unlock failed")
                        onSpeak("লক খুলতে পারিনি, আবার ঠিক পাসওয়ার্ডটা বলো।")
                    }
                }
                return
            }
        }

        memoryStore.recordTurn("User", cmd)
        AgentLogBus.log("You: $cmd")
        AgentLogBus.updateOrbState(OrbState.THINKING)
        AgentLogBus.updateStatus("Processing...")

        // 1. CHECK USER-TAUGHT / BUILT-IN CUSTOM ROUTINES FIRST (100% Offline Multi-Step Macros!)
        val matchedRoutine = customStore.findMatchingRoutine(cmd)
        if (matchedRoutine != null) {
            currentJob = scope.launch {
                try {
                    AgentLogBus.log("Running Routine: ${matchedRoutine.trigger}")
                    for (subCmd in matchedRoutine.actions) {
                        val task = matchOfflineTask(service, subCmd, prefs, silentAck = true)
                        if (task != null) {
                            task()
                            delay(650)
                        }
                    }
                    CyberSoundEngine.playSuccessPing(context)
                    AgentLogBus.updateStatus("Done!")
                    respond("${matchedRoutine.trigger} রুটিন চালু করে দিয়েছি।")
                } catch (e: Exception) {
                    AgentLogBus.log("Routine error: ${e.message}")
                    respond("রুটিন চালাতে একটু সমস্যা হয়েছে।")
                } finally {
                    AgentLogBus.updateOrbState(OrbState.IDLE)
                }
            }
            return
        }

        // 2. MASSIVE 100% OFFLINE WORLDWIDE COMMAND ENGINE (Zero Internet Needed!)
        val offlineTask = matchOfflineTask(service, cmd, prefs, silentAck = false)
        if (offlineTask != null) {
            currentJob = scope.launch {
                try {
                    offlineTask()
                    CyberSoundEngine.playSuccessPing(context)
                    AgentLogBus.updateStatus("Done!")
                } catch (e: Exception) {
                    AgentLogBus.log("Offline task error: ${e.message}")
                    AgentLogBus.updateStatus("Error")
                    respond("কাজটা করতে গিয়ে একটু সমস্যা হয়েছে, আবার বলো।")
                } finally {
                    AgentLogBus.updateOrbState(OrbState.IDLE)
                }
            }
            return
        }

        // 3. ONLINE CHECK BEFORE CALLING UNIVERSAL GEMINI AI AGENT
        if (!DeviceHardwareHelper.isInternetAvailable(context)) {
            AgentLogBus.log("Offline mode: Internet needed for unknown/AI task")
            AgentLogBus.updateOrbState(OrbState.IDLE)
            AgentLogBus.updateStatus("Offline Mode")
            respond("এখন ইন্টারনেট বন্ধ আছে। এই নতুন বা অনলাইন কাজটার জন্য ওয়াইফাই বা ডেটা চালু করো, আমি এখনই করে দেব।")
            return
        }

        val apiKey = prefs.getString("gemini_api_key", "").orEmpty().trim()
        val rawModel = prefs.getString("gemini_model", RahatBrain.DEFAULT_FAST_MODEL) ?: RahatBrain.DEFAULT_FAST_MODEL
        val modelId = when (rawModel) {
            "gemini-2.5-flash" -> RahatBrain.DEFAULT_FAST_MODEL
            "gemini-2.5-pro" -> RahatBrain.DEFAULT_PRO_MODEL
            else -> rawModel
        }
        val nickname = prefs.getString("user_nickname", "Rahat").orEmpty().ifBlank { "Rahat" }
        val persona = prefs.getString("persona_mode", "FRIEND") ?: "FRIEND"

        if (apiKey.isEmpty()) {
            val msg = "যেকোনো নতুন কমান্ড আর এআই বন্ধুর সাথে কথা বলার জন্য ভয়েস অ্যান্ড আইডি ট্যাবে জেমিনি এপিআই কি সেভ করো।"
            AgentLogBus.log(msg)
            AgentLogBus.updateOrbState(OrbState.IDLE)
            AgentLogBus.updateStatus("Add API Key")
            respond(msg)
            return
        }

        // 4. UNIVERSAL 20-STEP AUTONOMOUS GEMINI AGENT LOOP (Executes ANY New Worldwide Command!)
        currentJob = scope.launch {
            val brain = RahatBrain(context, apiKey, modelId, nickname, persona)
            val installedApps = service?.getInstalledAppsCompact().orEmpty()
            val stepHistory = mutableListOf<String>()
            val maxSteps = 20

            try {
                for (step in 1..maxSteps) {
                    val screenTree = service?.dumpScreenForAI()
                        ?: "Accessibility Service OFF (can chat, answer questions, control hardware, and save memories)."
                    val memoryContext = memoryStore.buildContextForAI()

                    AgentLogBus.updateOrbState(OrbState.THINKING)
                    AgentLogBus.updateStatus(if (step == 1) "Thinking..." else "Step $step...")

                    val decision = brain.think(cmd, screenTree, installedApps, memoryContext, stepHistory)

                    if (decision.remember.isNotBlank()) {
                        memoryStore.saveMemoryFact(decision.remember)
                    }
                    if (decision.mood.isNotBlank() && !decision.mood.equals("neutral", ignoreCase = true)) {
                        memoryStore.recordMood(decision.mood, cmd)
                    }

                    AgentLogBus.log("AI[$step]: ${decision.action} ${decision.value} [mood=${decision.mood}]")

                    if (decision.action == "DONE") {
                        val reply = decision.speak.ifBlank { "কাজ হয়ে গেছে!" }
                        CyberSoundEngine.playSuccessPing(context)
                        AgentLogBus.updateStatus("Done!")
                        respond(reply)
                        break
                    }

                    if (decision.speak.isNotBlank()) {
                        onSpeak(decision.speak)
                    }

                    val (ok, detail) = executeAction(service, decision, prefs)
                    stepHistory.add("${decision.action}(${decision.value}${decision.targetId ?: ""}) -> ${if (ok) "OK: $detail" else "FAILED: $detail"}")

                    val isTerminal = decision.action in setOf(
                        "CALL_CONTACT", "CALL_NUMBER", "LOCK_SCREEN", "WAKE_SCREEN",
                        "FLASHLIGHT_ON", "FLASHLIGHT_OFF", "VOLUME", "RINGER_MODE", "BRIGHTNESS",
                        "BATTERY_STATUS", "TIME_NOW", "AUTO_SCROLL_START", "AUTO_SCROLL_STOP",
                        "UNLOCK_PHONE", "TOGGLE_WIFI", "TOGGLE_DATA", "TOGGLE_BLUETOOTH",
                        "TOGGLE_HOTSPOT", "TOGGLE_AIRPLANE", "TOGGLE_DND", "TOGGLE_ROTATE",
                        "TOGGLE_LOCATION", "TOGGLE_DARKMODE", "TOGGLE_BATTERYSAVER", "TOGGLE_NFC",
                        "SCREENSHOT", "MEDIA", "WHATSAPP_CALL", "WHATSAPP_VIDEO_CALL", "WHATSAPP_SEND",
                        "YOUTUBE_SEARCH", "GOOGLE_SEARCH", "MAPS_NAVIGATE", "MAPS_SEARCH",
                        "SET_ALARM", "DISMISS_ALARM", "SET_TIMER", "UNINSTALL_APP", "PLAYSTORE_INSTALL",
                        "SEND_SMS", "SEND_EMAIL", "ADD_CALENDAR", "CAMERA_PHOTO", "CAMERA_SELFIE",
                        "CAMERA_VIDEO", "CLEAR_RECENTS", "READ_SCREEN", "LEARN_COMMAND", "OPEN_URL"
                    )
                    if (isTerminal) {
                        val finalMsg = decision.speak.ifBlank { detail }
                        CyberSoundEngine.playSuccessPing(context)
                        AgentLogBus.updateStatus("Done!")
                        if (finalMsg.isNotBlank() && decision.speak.isBlank()) {
                            respond(finalMsg)
                        }
                        break
                    }

                    delay(1300)
                }
            } catch (e: Exception) {
                val err = "Error: ${e.message}"
                AgentLogBus.log(err)
                AgentLogBus.updateStatus("Error!")
                respond("একটা ছোট টেকনিক্যাল সমস্যা হয়েছে, আবার বলো।")
            } finally {
                AgentLogBus.updateOrbState(OrbState.IDLE)
            }
        }
    }

    private fun respond(text: String) {
        if (text.isBlank()) return
        memoryStore.recordTurn("Rahat AI+", text)
        onSpeak(text)
    }

    private suspend fun executeAction(
        service: RahatAccessibilityService?,
        d: AgentDecision,
        prefs: android.content.SharedPreferences
    ): Pair<Boolean, String> {
        val autoSpeaker = prefs.getBoolean("auto_speakerphone", true)
        val scrollSec = prefs.getInt("auto_scroll_sec", 6)
        val desiredOn = when (d.value.uppercase()) {
            "ON", "TRUE", "ENABLE" -> true
            "OFF", "FALSE", "DISABLE" -> false
            else -> null
        }

        return when (d.action) {
            "FLASHLIGHT_ON" -> DeviceHardwareHelper.setFlashlight(context, true) to "ফ্ল্যাশলাইট চালু করে দিয়েছি।"
            "FLASHLIGHT_OFF" -> DeviceHardwareHelper.setFlashlight(context, false) to "ফ্ল্যাশলাইট বন্ধ করে দিয়েছি।"
            "VOLUME" -> true to DeviceHardwareHelper.adjustVolume(context, d.value)
            "RINGER_MODE" -> true to DeviceHardwareHelper.setRingerMode(context, d.value)
            "MEDIA" -> true to DeviceHardwareHelper.sendMediaCommand(context, d.value)
            "BATTERY_STATUS" -> true to DeviceHardwareHelper.getBatteryStatusBangla(context)
            "TIME_NOW" -> true to DeviceHardwareHelper.getCurrentTimeBangla()
            "COPY_TEXT" -> DeviceHardwareHelper.copyToClipboard(context, d.value) to "ক্লিপবোর্ডে কপি করে দিয়েছি।"
            "SEND_SMS" -> DeviceHardwareHelper.sendOfflineSms(context, d.value, d.extra)
            "BRIGHTNESS" -> if (d.value.equals("AUTO", true)) DeviceHardwareHelper.setAutoBrightness(context)
                            else DeviceHardwareHelper.adjustBrightness(context, d.value)
            "LEARN_COMMAND" -> {
                customStore.saveRoutine(d.value, d.extra)
                true to "নতুন কমান্ড শিখে নিয়েছি! এখন থেকে '${d.value}' বললেই কাজটা করে দেব।"
            }
            "TOGGLE_WIFI" -> service?.toggleQuickSetting("WIFI", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_DATA" -> service?.toggleQuickSetting("DATA", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_BLUETOOTH" -> service?.toggleQuickSetting("BLUETOOTH", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_HOTSPOT" -> service?.toggleQuickSetting("HOTSPOT", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_AIRPLANE" -> service?.toggleQuickSetting("AIRPLANE", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_DND" -> service?.toggleQuickSetting("DND", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_ROTATE" -> service?.toggleQuickSetting("ROTATE", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_LOCATION" -> service?.toggleQuickSetting("LOCATION", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_DARKMODE" -> service?.toggleQuickSetting("DARKMODE", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_BATTERYSAVER" -> service?.toggleQuickSetting("BATTERYSAVER", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "TOGGLE_NFC" -> service?.toggleQuickSetting("NFC", desiredOn) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "OPEN_SETTING" -> (service?.openAndroidSettingsPage(d.value) ?: false) to "সেটিংস খুলে দিয়েছি।"
            "OPEN_URL" -> (service?.openUrl(d.value) ?: false) to "ওয়েবসাইট খুলে দিয়েছি।"
            "MAPS_NAVIGATE" -> (service?.openMapsNavigation(d.value) ?: false) to "${d.value} যাওয়ার রাস্তা দেখিয়ে দিয়েছি।"
            "MAPS_SEARCH" -> (service?.openMapsSearch(d.value) ?: false) to "ম্যাপে ${d.value} খুঁজে দিয়েছি।"
            "CAMERA_PHOTO" -> service?.openCameraAndCapture(frontCamera = false, video = false) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "CAMERA_SELFIE" -> service?.openCameraAndCapture(frontCamera = true, video = false) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "CAMERA_VIDEO" -> service?.openCameraAndCapture(frontCamera = false, video = true) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "CLEAR_RECENTS" -> service?.clearAllRecentApps() ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "SPLIT_SCREEN" -> (service?.toggleSplitScreen() ?: false) to "স্প্লিট স্ক্রিন চালু করেছি।"
            "SEND_EMAIL" -> {
                val parts = d.extra.split("||")
                val sub = parts.getOrNull(0)?.trim().orEmpty()
                val body = parts.getOrNull(1)?.trim().orEmpty()
                (service?.composeEmail(d.value, sub, body) ?: false) to "ইমেইল লিখে দিয়েছি।"
            }
            "ADD_CALENDAR" -> (service?.addCalendarEvent(d.value, d.extra) ?: false) to "ক্যালেন্ডারে ইভেন্ট যোগ করার স্ক্রিন খুলেছি।"
            "READ_SCREEN" -> {
                val txt = service?.extractReadableScreenText().orEmpty()
                true to if (txt.isNotBlank()) txt else "স্ক্রিনে পড়ার মতো কোনো লেখা পাইনি।"
            }
            "SCREENSHOT" -> (service?.takeScreenshotAction() ?: false) to "স্ক্রিনশট নিয়ে নিয়েছি।"
            "CLOSE_NOTIFICATIONS" -> (service?.closeNotificationShade() ?: false) to "নোটিফিকেশন প্যানেল বন্ধ করেছি।"
            "UNLOCK_PHONE" -> {
                if (service == null) false to "অ্যাক্সেসিবিলিটি পারমিশন লাগবে।"
                else {
                    val ok = service.unlockWithPinOrPassword(d.value)
                    ok to if (ok) "লক খুলে দিয়েছি।" else "লক খুলতে পারিনি।"
                }
            }
            "AUTO_SCROLL_START" -> {
                if (service == null) false to "অ্যাক্সেসিবিলিটি লাগবে।"
                else {
                    service.startAutoScroll(scrollSec * 1000L)
                    true to "অটো স্ক্রল চালু করেছি।"
                }
            }
            "AUTO_SCROLL_STOP" -> {
                service?.stopAutoScroll()
                true to "অটো স্ক্রল বন্ধ করে দিয়েছি।"
            }
            "CALL_CONTACT" -> {
                val res = service?.callContactByName(d.value, autoSpeaker) ?: (false to d.value)
                res.first to if (res.first) "${res.second} কে কল দিচ্ছি।" else "${d.value} নামে কোনো কন্টাক্ট পাইনি।"
            }
            "CALL_NUMBER" -> (service?.makePhoneCall(d.value, autoSpeaker) ?: false) to "কল দিচ্ছি।"
            "WHATSAPP_CHAT" -> (service?.openWhatsAppToContact(d.value, d.extra) ?: false) to d.value
            "WHATSAPP_CALL" -> service?.whatsappCallContact(d.value, videoCall = false) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "WHATSAPP_VIDEO_CALL" -> service?.whatsappCallContact(d.value, videoCall = true) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "WHATSAPP_SEND" -> service?.whatsappSendMessage(d.value, d.extra) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "YOUTUBE_SEARCH" -> (service?.searchYouTube(d.value) ?: false) to "ইউটিউবে সার্চ করে দিয়েছি।"
            "GOOGLE_SEARCH" -> (service?.searchGoogle(d.value) ?: false) to "গুগলে সার্চ করে দিয়েছি।"
            "SET_ALARM" -> {
                val parts = d.value.split(":")
                val h = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 7
                val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                val ok = service?.setAlarmHandsFree(h, m, d.extra.ifBlank { "Rahat AI+" }) ?: false
                ok to if (ok) "অ্যালার্ম সেট করে দিয়েছি।" else "অ্যালার্ম সেট করতে পারিনি।"
            }
            "DISMISS_ALARM" -> service?.dismissAlarmsHandsFree() ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "SET_TIMER" -> {
                val secs = d.value.trim().toIntOrNull() ?: 60
                val ok = service?.setTimerHandsFree(secs, d.extra.ifBlank { "Rahat AI+" }) ?: false
                ok to if (ok) "টাইমার চালু করে দিয়েছি।" else "টাইমার সেট করতে পারিনি।"
            }
            "UNINSTALL_APP" -> service?.uninstallAppByName(d.value) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            "PLAYSTORE_INSTALL" -> {
                val autoOpen = !d.extra.equals("NO_OPEN", ignoreCase = true)
                service?.installAndOpenFromPlayStore(d.value, autoOpen) ?: (false to "অ্যাক্সেসিবিলিটি চালু করো।")
            }
            "OPEN_APP" -> (service?.openAppByName(d.value) ?: false) to d.value
            "OPEN_FILES" -> (service?.openFiles() ?: false) to "ফাইল ম্যানেজার খুলে দিয়েছি।"
            "CLICK_ID" -> (d.targetId?.let { service?.clickById(it) } ?: false) to "id=${d.targetId}"
            "CLICK_TEXT" -> (service?.clickByText(d.value) ?: false) to d.value
            "LONG_PRESS_TEXT" -> (service?.longPressByText(d.value) ?: false) to d.value
            "DOUBLE_TAP" -> (service?.doubleTapByTextOrCenter(d.value) ?: false) to "double_tap"
            "TAP_XY" -> (service?.tapXY(d.x, d.y) ?: false) to "(${d.x},${d.y})"
            "TYPE_TEXT" -> (service?.typeText(d.value, d.targetId) ?: false) to d.value
            "PRESS_ENTER" -> (service?.pressKeyboardEnterOrSearch() ?: false) to "enter"
            "SCROLL_DOWN" -> (service?.scrollDown() ?: false) to "down"
            "SCROLL_UP" -> (service?.scrollUp() ?: false) to "up"
            "SWIPE_LEFT" -> (service?.swipeLeft() ?: false) to "left"
            "SWIPE_RIGHT" -> (service?.swipeRight() ?: false) to "right"
            "SWIPE_XY" -> (service?.swipeCustomXY(d.x, d.y, d.x2, d.y2) ?: false) to "swipe"
            "BACK" -> (service?.goBack() ?: false) to "back"
            "HOME" -> (service?.goHome() ?: false) to "home"
            "RECENTS" -> (service?.openRecents() ?: false) to "recents"
            "NOTIFICATIONS" -> (service?.openNotifications() ?: false) to "নোটিফিকেশন নামিয়ে দিয়েছি।"
            "QUICK_SETTINGS" -> (service?.openQuickSettings() ?: false) to "কুইক সেটিংস খুলে দিয়েছি।"
            "LOCK_SCREEN" -> (service?.lockScreen() ?: false) to "স্ক্রিন বন্ধ করছি।"
            "WAKE_SCREEN" -> (service?.wakeScreen() ?: false) to "স্ক্রিন চালু করেছি।"
            "POWER_MENU" -> (service?.openPowerMenu() ?: false) to "পাওয়ার মেনু খুলে দিয়েছি।"
            "WAIT" -> true to "waited"
            else -> false to "unknown"
        }
    }

    /**
     * WORLDWIDE 100+ OFFLINE COMMAND LIBRARY:
     * Executes instantly with 0ms latency and ZERO internet required!
     */
    private fun matchOfflineTask(
        service: RahatAccessibilityService?,
        raw: String,
        prefs: android.content.SharedPreferences,
        silentAck: Boolean
    ): (suspend () -> Unit)? {
        val c = raw.lowercase()
            .removePrefix("hey ai ").removePrefix("hey a.i. ").removePrefix("হে এআই ").removePrefix("হেই এআই ")
            .removePrefix("hey rahat ").removePrefix("rahat ai ").removePrefix("rahat ")
            .removePrefix("হেই রাহাত ").removePrefix("রাহাত ")
            .trim()

        fun say(msg: String) {
            if (!silentAck) respond(msg)
        }

        val autoSpeaker = prefs.getBoolean("auto_speakerphone", true)
        val scrollSec = prefs.getInt("auto_scroll_sec", 6)

        // --- 0. SILENT BACKGROUND AUDIO & DUAL-CAMERA VIDEO COMMANDS (100% OFFLINE!) ---
        if (containsAny(c, "stop recording", "recording bondho", "রেকর্ডিং বন্ধ", "রেকর্ড বন্ধ", "ভিডিও বন্ধ", "অডিও বন্ধ")) {
            return {
                val msg = StealthRecorderManager.stopAll(context)
                say(msg)
            }
        }
        if (containsAny(c, "secret video", "hidden video", "dual video", "front back video", "গোপন ভিডিও", "হিডেন ভিডিও", "দুই ক্যামেরায় ভিডিও")) {
            return {
                val (ok, msg) = StealthRecorderManager.startSilentDualVideoRecording(context)
                if (!ok) say(msg)
            }
        }
        if (containsAny(c, "secret audio", "secret record", "sound record", "voice record", "audio record", "গোপন রেকর্ড", "সাউন্ড রেকর্ড", "অডিও রেকর্ড", "কথা রেকর্ড")) {
            return {
                val (ok, msg) = StealthRecorderManager.startSilentAudioRecording(context)
                if (!ok) say(msg)
            }
        }

        // --- 1. HARDWARE, SOUND, RINGER, BRIGHTNESS, CALCULATOR, FUN, SMS ---
        if (containsAny(c, "torch on", "flashlight on", "flash on", "ফ্ল্যাশলাইট অন", "ফ্ল্যাশলাইট চালু", "টর্চ অন", "টর্চ চালু", "লাইট অন", "লাইট জ্বালাও")) {
            return { DeviceHardwareHelper.setFlashlight(context, true); say("ফ্ল্যাশলাইট চালু করে দিয়েছি।") }
        }
        if (containsAny(c, "torch off", "flashlight off", "flash off", "ফ্ল্যাশলাইট অফ", "ফ্ল্যাশলাইট বন্ধ", "টর্চ অফ", "টর্চ বন্ধ", "লাইট অফ", "লাইট বন্ধ")) {
            return { DeviceHardwareHelper.setFlashlight(context, false); say("ফ্ল্যাশলাইট বন্ধ করে দিয়েছি।") }
        }
        if (containsAny(c, "silent mode", "ফোন সাইলেন্ট", "সাইলেন্ট মোড")) {
            return { say(DeviceHardwareHelper.setRingerMode(context, "SILENT")) }
        }
        if (containsAny(c, "vibrate mode", "ভাইব্রেট মোড", "ভাইব্রেট কর")) {
            return { say(DeviceHardwareHelper.setRingerMode(context, "VIBRATE")) }
        }
        if (containsAny(c, "normal mode", "ring mode", "রিন মোড", "নরমাল মোড", "রিংটোন অন")) {
            return { say(DeviceHardwareHelper.setRingerMode(context, "NORMAL")) }
        }
        if (containsAny(c, "volume up", "sound up", "sound barao", "volume barao", "ভলিউম বাড়াও", "সাউন্ড বাড়াও", "আওয়াজ বাড়াও")) {
            return { say(DeviceHardwareHelper.adjustVolume(context, "UP")) }
        }
        if (containsAny(c, "volume down", "sound down", "sound komao", "volume komao", "ভলিউম কমাও", "সাউন্ড কমাও", "আওয়াজ কমাও")) {
            return { say(DeviceHardwareHelper.adjustVolume(context, "DOWN")) }
        }
        if (containsAny(c, "volume max", "volume full", "full volume", "সাউন্ড ফুল", "ভলিউম ফুল")) {
            return { say(DeviceHardwareHelper.adjustVolume(context, "MAX")) }
        }
        if (c == "mute" || c == "silent" || containsAny(c, "volume mute", "sound off", "সাউন্ড বন্ধ", "মিউট কর")) {
            return { say(DeviceHardwareHelper.adjustVolume(context, "MUTE")) }
        }
        if (containsAny(c, "brightness", "ব্রাইটনেস", "স্ক্রিনের আলো", "ডিসপ্লে আলো")) {
            if (containsAny(c, "auto", "অটো")) {
                return { val (_, m) = DeviceHardwareHelper.setAutoBrightness(context); say(m) }
            }
            val mode = when {
                containsAny(c, "max", "full", "ফুল") -> "MAX"
                containsAny(c, "min", "low", "কম", "kom", "down", "কমাও") -> "DOWN"
                else -> "UP"
            }
            return { val (_, m) = DeviceHardwareHelper.adjustBrightness(context, mode); say(m) }
        }
        if (containsAny(c, "sms", "এসএমএস")) {
            val smsPair = extractOfflineSmsTarget(raw)
            if (smsPair != null) {
                return { val (_, m) = DeviceHardwareHelper.sendOfflineSms(context, smsPair.first, smsPair.second); say(m) }
            }
        }
        if (containsAny(c, "battery", "charge koto", "চার্জ কত", "ব্যাটারি কত", "ব্যাটারি")) {
            return { say(DeviceHardwareHelper.getBatteryStatusBangla(context)) }
        }
        if (c == "time" || containsAny(c, "koyta baje", "what time", "কয়টা বাজে", "সময় কত", "এখন কয়টা")) {
            return { say(DeviceHardwareHelper.getCurrentTimeBangla()) }
        }
        if (containsAny(c, "today date", "aaj ki bar", "আজ কত তারিখ", "আজ কী বার", "তারিখ কত")) {
            return { say(DeviceHardwareHelper.getCurrentDateBangla()) }
        }
        if (containsAny(c, "pause music", "pause song", "গান বন্ধ", "গান থামাও", "পজ কর", "ভিডিও পজ")) {
            return { say(DeviceHardwareHelper.sendMediaCommand(context, "PAUSE")) }
        }
        if (containsAny(c, "play music", "play song", "গান চালাও", "প্লে কর")) {
            return { say(DeviceHardwareHelper.sendMediaCommand(context, "PLAY")) }
        }
        if (containsAny(c, "next song", "next track", "পরের গান")) {
            return { say(DeviceHardwareHelper.sendMediaCommand(context, "NEXT")) }
        }
        if (containsAny(c, "previous song", "আগের গান")) {
            return { say(DeviceHardwareHelper.sendMediaCommand(context, "PREVIOUS")) }
        }
        if (containsAny(c, "flip a coin", "toss", "টস কর", "কয়েন টস")) {
            return { say(if (Random.nextBoolean()) "টসে হেড উঠেছে!" else "টসে টেইল উঠেছে!") }
        }
        if (containsAny(c, "roll a dice", "লুডু চাল", "ডাইস রোল")) {
            return { say("ছক্কায় ${Random.nextInt(1, 7)} উঠেছে!") }
        }
        // Offline Calculator check (e.g. "25 * 4", "৫০০ যোগ ২৫০ কত")
        DeviceHardwareHelper.solveOfflineMath(c)?.let { mathAns ->
            return { say(mathAns) }
        }

        if (service == null) return null

        // --- 2. ALL QUICK SETTINGS TILES (100% OFFLINE) ---
        val desiredOn: Boolean? = when {
            containsAny(c, " off", "bondho", "বন্ধ", "অফ", "disable", "turn off") -> false
            containsAny(c, " on", "chalu", "চালু", "অন", "enable", "turn on") -> true
            else -> null
        }

        if (containsAny(c, "wifi", "wi-fi", "ওয়াইফাই", "ওয়াই-ফাই", "ওয়াইফাই")) {
            if (containsAny(c, "setting", "সেটিং")) return { service.openAndroidSettingsPage("WIFI"); say("ওয়াইফাই সেটিংস খুলে দিয়েছি।") }
            return { val (_, m) = service.toggleQuickSetting("WIFI", desiredOn); say(m) }
        }
        if (containsAny(c, "mobile data", "data off", "data on", "data bondho", "data chalu", "মোবাইল ডেটা", "ডেটা বন্ধ", "ডেটা অফ", "ডেটা চালু", "ডেটা অন", "ইন্টারনেট বন্ধ", "ইন্টারনেট অফ", "ইন্টারনেট চালু", "ইন্টারনেট অন", "নেট বন্ধ", "নেট অফ", "নেট চালু", "নেট অন")) {
            return { val (_, m) = service.toggleQuickSetting("DATA", desiredOn); say(m) }
        }
        if (containsAny(c, "bluetooth", "ব্লুটুথ")) {
            return { val (_, m) = service.toggleQuickSetting("BLUETOOTH", desiredOn); say(m) }
        }
        if (containsAny(c, "airplane", "flight mode", "এয়ারপ্লেন", "ফ্লাইট মোড")) {
            return { val (_, m) = service.toggleQuickSetting("AIRPLANE", desiredOn); say(m) }
        }
        if (containsAny(c, "hotspot", "হটস্পট")) {
            return { val (_, m) = service.toggleQuickSetting("HOTSPOT", desiredOn); say(m) }
        }
        if (containsAny(c, "dnd", "do not disturb", "বিরক্ত")) {
            return { val (_, m) = service.toggleQuickSetting("DND", desiredOn); say(m) }
        }
        if (containsAny(c, "auto rotate", "rotation", "অটো রোটেট")) {
            return { val (_, m) = service.toggleQuickSetting("ROTATE", desiredOn); say(m) }
        }
        if (containsAny(c, "location", "gps", "লোকেশন")) {
            return { val (_, m) = service.toggleQuickSetting("LOCATION", desiredOn); say(m) }
        }
        if (containsAny(c, "dark mode", "dark theme", "ডার্ক মোড", "ডার্ক থিম")) {
            return { val (_, m) = service.toggleQuickSetting("DARKMODE", desiredOn); say(m) }
        }
        if (containsAny(c, "battery saver", "power saving", "ব্যাটারি সেভার", "পাওয়ার সেভিং")) {
            return { val (_, m) = service.toggleQuickSetting("BATTERYSAVER", desiredOn); say(m) }
        }
        if (containsAny(c, "nfc", "এনএফসি")) {
            return { val (_, m) = service.toggleQuickSetting("NFC", desiredOn); say(m) }
        }

        // --- 3. NOTIFICATION SHADE, SCREENSHOT, SPLIT SCREEN, CLEAR RECENTS, READ SCREEN ---
        if (containsAny(c, "notification", "নোটিফিকেশন")) {
            return if (containsAny(c, "close", "up", "tolo", "bondho", "বন্ধ", "উপরে", "তোলো", "অফ")) {
                { service.closeNotificationShade(); say("নোটিফিকেশন প্যানেল বন্ধ করে দিয়েছি।") }
            } else {
                { service.openNotifications(); say("নোটিফিকেশন প্যানেল নামিয়ে দিয়েছি।") }
            }
        }
        if (containsAny(c, "quick setting", "control panel", "কুইক সেটিংস", "কন্ট্রোল প্যানেল")) {
            return { service.openQuickSettings(); say("কুইক সেটিংস খুলে দিয়েছি।") }
        }
        if (containsAny(c, "screenshot", "screen shot", "স্ক্রিনশট")) {
            return { service.takeScreenshotAction(); say("স্ক্রিনশট নিয়ে নিয়েছি।") }
        }
        if (containsAny(c, "split screen", "স্প্লিট স্ক্রিন")) {
            return { service.toggleSplitScreen(); say("স্প্লিট স্ক্রিন চালু করেছি।") }
        }
        if (containsAny(c, "clear recent", "close all app", "সব অ্যাপ বন্ধ", "রিসেন্ট ক্লিয়ার", "র‍্যাম ক্লিয়ার")) {
            return { val (_, m) = service.clearAllRecentApps(); say(m) }
        }
        if (containsAny(c, "read screen", "স্ক্রিন পড়", "কী লেখা আছে", "পড়ে শোনাও", "পড়ে শোনাও")) {
            return {
                val txt = service.extractReadableScreenText()
                say(if (txt.isNotBlank()) txt else "স্ক্রিনে পড়ার মতো কোনো লেখা পাইনি।")
            }
        }

        // --- 4. HANDS-FREE CAMERA PHOTO / SELFIE / VIDEO (100% OFFLINE!) ---
        if (containsAny(c, "take selfie", "selfie", "সেলফি")) {
            return { val (_, m) = service.openCameraAndCapture(frontCamera = true, video = false); say(m) }
        }
        if (containsAny(c, "take photo", "take picture", "ছবি তোলো", "ছবি তোল", "ফটো তোল")) {
            return { val (_, m) = service.openCameraAndCapture(frontCamera = false, video = false); say(m) }
        }
        if (containsAny(c, "record video", "ভিডিও কর", "ভিডিও রেকর্ড")) {
            return { val (_, m) = service.openCameraAndCapture(frontCamera = false, video = true); say(m) }
        }

        // --- 5. ALARMS (SET & OFF) + TIMER (100% OFFLINE!) ---
        if (containsAny(c, "alarm", "অ্যালার্ম", "এলার্ম")) {
            if (containsAny(c, "off", "stop", "cancel", "delete", "bondho", "বন্ধ", "অফ", "বাদ")) {
                return { val (_, m) = service.dismissAlarmsHandsFree(); say(m) }
            }
            val parsedAlarm = parseBanglaOrEnglishAlarmTime(c)
            if (parsedAlarm != null) {
                val (h24, min) = parsedAlarm
                return {
                    val ok = service.setAlarmHandsFree(h24, min)
                    if (ok) {
                        val h12 = when { h24 == 0 -> 12; h24 > 12 -> h24 - 12; else -> h24 }
                        val period = if (h24 < 12) "সকাল" else if (h24 < 17) "দুপুর" else if (h24 < 20) "সন্ধ্যা" else "রাত"
                        val minTxt = if (min == 0) "" else " বেজে $min মিনিটে"
                        say("$period $h12 টা$minTxt অ্যালার্ম সেট করে দিয়েছি।")
                    } else {
                        say("অ্যালার্ম সেট করতে পারিনি।")
                    }
                }
            }
        }
        if (containsAny(c, "timer", "টাইমার")) {
            val secs = parseTimerSeconds(c)
            if (secs != null) {
                return {
                    val ok = service.setTimerHandsFree(secs)
                    say(if (ok) "টাইমার চালু করে দিয়েছি।" else "টাইমার সেট করতে পারিনি।")
                }
            }
        }

        // --- 6. DIRECT APP UNINSTALL (100% OFFLINE!) ---
        if (containsAny(c, "uninstall", "আনইনস্টল", "delete app", "remove app")) {
            val targetApp = extractUninstallAppName(c)
            if (targetApp != null) {
                return { val (_, m) = service.uninstallAppByName(targetApp); say(m) }
            }
        }

        // --- 7. PLAY STORE AUTO-DOWNLOAD & AUTO-OPEN ---
        if (containsAny(c, "play store", "প্লে স্টোর", "download", "ডাউনলোড", "install", "ইনস্টল") &&
            !containsAny(c, "uninstall", "আনইনস্টল")
        ) {
            val targetApp = extractPlayStoreAppName(c)
            if (targetApp != null) {
                return {
                    if (!DeviceHardwareHelper.isInternetAvailable(context)) {
                        say("প্লে স্টোর থেকে অ্যাপ ডাউনলোড করতে ইন্টারনেট চালু করো।")
                    } else {
                        say("প্লে স্টোরে $targetApp খুঁজছি, ডাউনলোড করে খুলে দেব।")
                        val (_, m) = service.installAndOpenFromPlayStore(targetApp, autoOpen = true)
                        say(m)
                    }
                }
            }
        }

        // --- 8. GOOGLE MAPS NAVIGATION & YOUTUBE/GOOGLE DIRECT SEARCH ---
        if (containsAny(c, "navigate to ", "direction to ", "রাস্তা দেখাও", "যাওয়ার রাস্তা", "ম্যাপ দেখাও")) {
            val dest = c.replace("navigate to ", "").replace("direction to ", "")
                .replace("রাস্তা দেখাও", "").replace("যাওয়ার রাস্তা", "").replace("ম্যাপ দেখাও", "").trim()
            if (dest.length >= 2) {
                return { service.openMapsNavigation(dest); say("$dest যাওয়ার রাস্তা দেখিয়ে দিয়েছি।") }
            }
        }
        if (containsAny(c, "youtube", "ইউটিউব") && containsAny(c, "search", "সার্চ", "খোঁজ", "গান চালাও", "নাটক")) {
            val q = c.replace("youtube", "").replace("ইউটিউবে", "").replace("ইউটিউব", "")
                .replace("search", "").replace("সার্চ", "").replace("dao", "").replace("দাও", "")
                .replace("koro", "").replace("করো", "").replace("কর", "").replace("e giye", "").replace("এ গিয়ে", "").trim()
            if (q.length >= 2) {
                return { service.searchYouTube(q); say("ইউটিউবে $q সার্চ করে দিয়েছি।") }
            }
        }

        // --- 9. SCREEN ON / OFF & POWER MENU ---
        if (containsAny(c, "screen on", "display on", "wake up", "screen chalu", "স্ক্রিন অন", "স্ক্রিন চালু", "ডিসপ্লে অন") || c == "phone on" || c == "ফোন অন") {
            return {
                service.wakeScreen()
                if (service.isPhoneLocked()) say("স্ক্রিন চালু হয়েছে। লক খুলতে তোমার পাসওয়ার্ড বলো।")
                else say("স্ক্রিন চালু করে দিয়েছি।")
            }
        }
        if (containsAny(c, "screen off", "display off", "screen lock", "phone lock", "lock screen", "screen bondho", "স্ক্রিন অফ", "স্ক্রিন বন্ধ", "ডিসপ্লে বন্ধ", "ফোন লক") || c == "lock" || c == "লক") {
            return { say("স্ক্রিন বন্ধ করছি।"); delay(450); service.lockScreen() }
        }
        if (containsAny(c, "power off", "switch off", "shutdown", "shut down", "phone off", "phone bondho", "restart", "পাওয়ার অফ", "ফোন অফ", "ফোন বন্ধ", "রিস্টার্ট")) {
            val hasKey = prefs.getString("gemini_api_key", "").orEmpty().isNotBlank()
            val online = DeviceHardwareHelper.isInternetAvailable(context)
            if (hasKey && online && containsAny(c, "ekdom", "confirm", "kore dao")) return null
            return { say("পাওয়ার মেনু খুলে দিয়েছি।"); service.openPowerMenu() }
        }

        // --- 10. WHATSAPP VOICE CALL, VIDEO CALL & AUTO-MESSAGE ---
        if (containsAny(c, "whatsapp", "হোয়াটসঅ্যাপ", "হোয়াটসঅ্যাপ")) {
            val waCallTarget = extractWhatsAppCallTarget(c)
            if (waCallTarget != null) {
                val isVideo = containsAny(c, "video", "ভিডিও")
                return { val (_, m) = service.whatsappCallContact(waCallTarget, videoCall = isVideo); say(m) }
            }
            val waMsgPair = extractWhatsAppMessageTarget(raw)
            if (waMsgPair != null) {
                return { val (_, m) = service.whatsappSendMessage(waMsgPair.first, waMsgPair.second); say(m) }
            }
        }

        // --- 11. DIRECT OFFLINE CALLING ---
        val callTarget = extractDirectCallTarget(c)
        if (callTarget != null) {
            return {
                val normalized = normalizeDigitsOnly(callTarget)
                val isNumber = normalized.length >= 3 && normalized.length == callTarget.replace(" ", "").replace("-", "").length
                if (isNumber) {
                    service.makePhoneCall(normalized, autoSpeaker)
                    say("কল দিচ্ছি।")
                } else {
                    val (ok, matchedName) = service.callContactByName(callTarget, autoSpeaker)
                    if (ok) say("$matchedName কে কল দিচ্ছি।")
                    else say("$callTarget নামে কন্টাক্টে কাউকে খুঁজে পাইনি।")
                }
            }
        }

        // --- 12. SCROLL, AUTO-SCROLL, DOUBLE TAP LIKE, SWIPE, NAVIGATION ---
        if (containsAny(c, "auto scroll", "অটো স্ক্রল") && !containsAny(c, "stop", "off", "bondho", "বন্ধ", "থামাও")) {
            return { service.startAutoScroll(scrollSec * 1000L); say("অটো স্ক্রল চালু করে দিয়েছি।") }
        }
        if (containsAny(c, "stop scroll", "stop scrolling", "scroll bondho", "auto scroll off", "স্ক্রল বন্ধ", "স্ক্রল থামাও")) {
            return { service.stopAutoScroll(); say("অটো স্ক্রল বন্ধ করে দিয়েছি।") }
        }
        if (c in setOf("like", "double tap", "লাইক দাও", "লাইক কর")) {
            return { service.doubleTapByTextOrCenter("") }
        }
        if (c in setOf("scroll", "scroll down", "next", "niche", "নিচে", "নিচে নামাও", "পরের", "পরেরটা", "পরের রিলস", "নেক্সট")) {
            return { service.scrollDown() }
        }
        if (c in setOf("scroll up", "upore", "উপরে", "উপরে তোলো", "আগের", "আগেরটা")) {
            return { service.scrollUp() }
        }
        if (c in setOf("swipe left", "ডানে যাও", "বামে সরাও")) return { service.swipeLeft() }
        if (c in setOf("swipe right", "বামে যাও", "ডানে সরাও")) return { service.swipeRight() }
        if (c in setOf("back", "go back", "ব্যাক", "ব্যাক কর", "পেছনে যাও")) return { service.goBack() }
        if (c in setOf("home", "go home", "হোম", "হোমে যাও", "হোম স্ক্রিন")) return { service.goHome() }
        if (c in setOf("recents", "recent apps", "রিসেন্ট", "রিসেন্ট অ্যাপ")) return { service.openRecents() }
        if (c in setOf("enter", "press enter", "submit", "এন্টার")) return { service.pressKeyboardEnterOrSearch() }

        // --- 13. TAP, LONG PRESS, TYPE ---
        if (c.startsWith("long press ") || c.startsWith("চেপে ধরো ")) {
            val t = c.substringAfter("press ").substringAfter("ধরো ").trim()
            if (t.isNotEmpty()) return { service.longPressByText(t) }
        }
        if (c.startsWith("click ") || c.startsWith("tap ") || c.startsWith("ক্লিক ") || c.startsWith("ট্যাপ ")) {
            val target = c.substringAfter(" ").trim()
            if (target.isNotEmpty()) {
                return { if (!service.clickByText(target)) say("$target বাটনটা স্ক্রিনে খুঁজে পাইনি।") }
            }
        }
        if (c.startsWith("type ") || c.startsWith("লিখো ") || c.startsWith("লেখো ")) {
            val text = raw.trim().substringAfter(" ").trim()
            if (text.isNotEmpty()) {
                return { if (!service.typeText(text)) say("কোনো লেখার ঘর খোলা নেই।") }
            }
        }

        // --- 14. FILES & ANY INSTALLED APP LAUNCHER ---
        val isMultiStep = containsAny(c, "kore ", "করে ", "search", "সার্চ", "message", "মেসেজ", "pathao", "পাঠাও", " and ", " তারপর ")
        if (!isMultiStep) {
            if (c in setOf("files", "open files", "file manager", "ফাইল", "ফাইল ম্যানেজার") ||
                (containsAny(c, "ফাইল", "file") && containsAny(c, "open", "ওপেন", "খোল", "যাও", "ঢোক"))
            ) {
                return { service.openFiles(); say("ফাইল ম্যানেজার খুলে দিয়েছি।") }
            }
            val appToOpen = extractAppToOpen(c)
            if (appToOpen != null) {
                return {
                    if (service.openAppByName(appToOpen)) say("অ্যাপটা খুলে দিয়েছি।")
                    else say("$appToOpen অ্যাপটা ফোনে খুঁজে পাইনি।")
                }
            }
        }

        return null
    }

    private fun extractAppToOpen(c: String): String? {
        val knownMap = mapOf(
            "ফেসবুক" to "Facebook", "facebook" to "Facebook", "fb" to "Facebook",
            "ইউটিউব" to "YouTube", "youtube" to "YouTube",
            "হোয়াটসঅ্যাপ" to "WhatsApp", "হোয়াটসঅ্যাপ" to "WhatsApp", "whatsapp" to "WhatsApp",
            "মেসেঞ্জার" to "Messenger", "messenger" to "Messenger",
            "ইনস্টাগ্রাম" to "Instagram", "instagram" to "Instagram",
            "টিকটক" to "TikTok", "tiktok" to "TikTok",
            "টেলিগ্রাম" to "Telegram", "telegram" to "Telegram",
            "ক্রোম" to "Chrome", "chrome" to "Chrome",
            "ক্যামেরা" to "Camera", "camera" to "Camera",
            "গ্যালারি" to "Gallery", "gallery" to "Gallery", "ফটো" to "Photos",
            "সেটিংস" to "Settings", "settings" to "Settings",
            "ক্যালকুলেটর" to "Calculator", "calculator" to "Calculator",
            "প্লে স্টোর" to "Play Store", "play store" to "Play Store",
            "ঘড়ি" to "Clock", "clock" to "Clock",
            "কন্টাক্ট" to "Contacts", "contacts" to "Contacts",
            "মেসেজ" to "Messages", "messages" to "Messages",
            "ম্যাপ" to "Maps", "maps" to "Maps", "জিমেইল" to "Gmail", "gmail" to "Gmail"
        )
        knownMap[c]?.let { return it }
        val hasOpenVerb = containsAny(c, "open", "ওপেন", "খোল", "খুল", "চালু", "ঢোক", "ঢুক", "যাও")
        if (hasOpenVerb) {
            for ((k, v) in knownMap) if (c.contains(k)) return v
        }
        if (c.startsWith("open ")) {
            val rest = c.removePrefix("open ").trim()
            if (rest.isNotEmpty() && rest.split(" ").size <= 2) return rest
        }
        val suffixPatterns = listOf(" open koro", " open kor", " khulo", " kholo", " ওপেন কর", " ওপেন করো", " খোলো", " খোল", " খুলো", " চালু কর", " চালু করো")
        for (suf in suffixPatterns) {
            if (c.endsWith(suf)) {
                val app = c.removeSuffix(suf).trim()
                if (app.isNotEmpty() && app.split(" ").size <= 2) return knownMap[app] ?: app
            }
        }
        return null
    }

    private fun extractPinOrPasswordWhenLocked(raw: String): String? {
        val cleaned = raw.lowercase().removePrefix("hey ai ").removePrefix("hey rahat ").removePrefix("rahat ").trim()
        val prefixes = listOf("unlock ", "password ", "pin ", "pass ", "lock khulo ", "পাসওয়ার্ড ", "পিন ")
        for (p in prefixes) {
            if (cleaned.startsWith(p)) {
                val code = cleaned.removePrefix(p).replace(" ", "").trim()
                if (code.length >= 4) return code
            }
        }
        val noSpaces = cleaned.replace(" ", "").replace("-", "")
        val isAllDigits = noSpaces.length in 4..12 && noSpaces.all { it in '0'..'9' || it in '\u09E6'..'\u09EF' }
        return if (isAllDigits) noSpaces else null
    }

    private fun extractDirectCallTarget(c: String): String? {
        if (c.startsWith("call ")) return c.removePrefix("call ").trim().takeIf { it.isNotEmpty() }
        Regex("^(.+?)\\s+ke\\s+(call|phone)(\\s+dao|\\s+de|\\s+koro|\\s+kor)?$").find(c)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        Regex("^(.+?)(কে|\\s+কে)\\s+(কল|ফোন)(\\s+দাও|\\s+করো|\\s+কর|\\s+দে)?$").find(c)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        Regex("^(কল|ফোন)\\s+(দাও|করো|কর)\\s+(.+?)(কে)?$").find(c)?.groupValues?.get(3)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    private fun extractWhatsAppCallTarget(c: String): String? {
        if (!containsAny(c, "call", "কল", "ফোন")) return null
        val cleaned = c
            .replace("whatsapp e giye", "").replace("whatsapp e dhuke", "").replace("whatsapp e", "").replace("whatsapp", "")
            .replace("হোয়াটসঅ্যাপে ঢুকে", "").replace("হোয়াটসঅ্যাপে গিয়ে", "").replace("হোয়াটসঅ্যাপে", "").replace("হোয়াটসঅ্যাপে", "")
            .replace("হোয়াটসঅ্যাপ", "").replace("হোয়াটসঅ্যাপ", "")
            .replace("video", "").replace("ভিডিও", "").replace("voice", "").replace("ভয়েস", "").trim()
        return extractDirectCallTarget(cleaned)
    }

    private fun extractWhatsAppMessageTarget(raw: String): Pair<String, String>? {
        val c = raw.lowercase()
        if (!containsAny(c, "msg", "message", "মেসেজ", "bolo", "বলো")) return null
        val p1 = Regex("(?:whatsapp|হোয়াটসঅ্যাপ|হোয়াটসঅ্যাপ)(?:e|ে)?\\s*(?:giye|dhuke|ঢুকে|গিয়ে)?\\s*(.+?)\\s*(?:ke|কে)\\s*(?:message dao|msg dao|message|msg|মেসেজ দাও|মেসেজ|bolo|বলো)\\s+(.+)", RegexOption.IGNORE_CASE)
        p1.find(raw)?.let { m ->
            val name = m.groupValues[1].trim()
            val msg = m.groupValues[2].trim()
            if (name.isNotEmpty() && msg.isNotEmpty()) return name to msg
        }
        return null
    }

    private fun parseBanglaOrEnglishAlarmTime(raw: String): Pair<Int, Int>? {
        val text = convertBanglaDigitsToAscii(raw.lowercase())
        val match = Regex("(\\d{1,2})(?:[:.](\\d{1,2}))?").find(text) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        if (hour > 23 || minute > 59) return null
        val isPm = containsAny(text, "pm", "p.m", "বিকাল", "বিকেল", "সন্ধ্যা", "রাত", "দুপুর", "rat", "bikal", "sondha", "dupur", "night", "evening", "afternoon")
        val isAm = containsAny(text, "am", "a.m", "সকাল", "ভোর", "shokal", "sokal", "bhor", "morning")
        if (isPm && hour in 1..11) hour += 12
        else if (isAm && hour == 12) hour = 0
        return hour to minute
    }

    private fun parseTimerSeconds(raw: String): Int? {
        val text = convertBanglaDigitsToAscii(raw.lowercase())
        val num = Regex("(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return when {
            containsAny(text, "hour", "ঘণ্টা", "ঘন্টা", "ghonta") -> num * 3600
            containsAny(text, "sec", "সেকেন্ড") -> num
            else -> num * 60
        }
    }

    private fun extractUninstallAppName(c: String): String? {
        val cleaned = c
            .replace("home screen e jaw", "").replace("home screen e jao", "").replace("হোম স্ক্রিনে যাও", "")
            .replace("uninstall koro", "").replace("uninstall kore dao", "").replace("uninstall", "")
            .replace("আনইনস্টল করে দাও", "").replace("আনইনস্টল কর", "").replace("আনইনস্টল করো", "").replace("আনইনস্টল", "")
            .replace("delete app", "").replace("remove app", "")
            .replace("app ta", "").replace("অ্যাপটা", "").replace("অ্যাপ", "").replace("ei ", "").replace("এই ", "").trim()
        val map = mapOf(
            "ফেসবুক" to "Facebook", "ইউটিউব" to "YouTube", "হোয়াটসঅ্যাপ" to "WhatsApp",
            "টিকটক" to "TikTok", "ইনস্টাগ্রাম" to "Instagram", "মেসেঞ্জার" to "Messenger",
            "টেলিগ্রাম" to "Telegram", "ইমো" to "imo", "ফ্রি ফায়ার" to "Free Fire"
        )
        map[cleaned]?.let { return it }
        return cleaned.takeIf { it.length >= 2 }
    }

    private fun extractPlayStoreAppName(c: String): String? {
        val cleaned = c
            .replace("play store e jaw", "").replace("play store e jao", "").replace("play store e giye", "").replace("play store theke", "").replace("play store", "")
            .replace("প্লে স্টোরে যাও", "").replace("প্লে স্টোরে গিয়ে", "").replace("প্লে স্টোর থেকে", "").replace("প্লে স্টোর", "")
            .replace("download diye open koro", "").replace("download kore open koro", "").replace("download koro", "").replace("download dao", "").replace("download", "")
            .replace("install kore open koro", "").replace("install koro", "").replace("install", "")
            .replace("ডাউনলোড দিয়ে ওপেন করো", "").replace("ডাউনলোড করে ওপেন করো", "").replace("ডাউনলোড করে খোলো", "").replace("ডাউনলোড করো", "").replace("ডাউনলোড দাও", "").replace("ডাউনলোড", "")
            .replace("ইনস্টল করো", "").replace("ইনস্টল", "").replace("open koro", "")
            .replace("app ta", "").replace("অ্যাপটা", "").replace("অ্যাপ", "").replace("ei ", "").replace("এই ", "").trim()
        return cleaned.takeIf { it.length >= 2 }
    }

    private fun extractOfflineSmsTarget(raw: String): Pair<String, String>? {
        val p = Regex("(.+?)\\s*(?:ke|কে)\\s*(?:sms|এসএমএস)(?:\\s*(?:dao|pathao|দাও|পাঠাও))?\\s+(.+)", RegexOption.IGNORE_CASE)
        p.find(raw.trim())?.let { m ->
            val name = m.groupValues[1].replace(Regex("^(hey ai|rahat|হেই এআই)\\s+", RegexOption.IGNORE_CASE), "").trim()
            val msg = m.groupValues[2].trim()
            if (name.isNotEmpty() && msg.isNotEmpty()) return name to msg
        }
        return null
    }

    private fun normalizeDigitsOnly(input: String): String {
        val bn = mapOf(
            '\u09E6' to '0', '\u09E7' to '1', '\u09E8' to '2', '\u09E9' to '3', '\u09EA' to '4',
            '\u09EB' to '5', '\u09EC' to '6', '\u09ED' to '7', '\u09EE' to '8', '\u09EF' to '9'
        )
        val sb = StringBuilder()
        for (ch in input) {
            val mapped = bn[ch] ?: ch
            if (mapped in '0'..'9' || mapped == '+') sb.append(mapped)
        }
        return sb.toString()
    }

    private fun convertBanglaDigitsToAscii(input: String): String {
        val bn = mapOf(
            '\u09E6' to '0', '\u09E7' to '1', '\u09E8' to '2', '\u09E9' to '3', '\u09EA' to '4',
            '\u09EB' to '5', '\u09EC' to '6', '\u09ED' to '7', '\u09EE' to '8', '\u09EF' to '9'
        )
        val sb = StringBuilder()
        for (ch in input) sb.append(bn[ch] ?: ch)
        return sb.toString()
    }

    private fun containsAny(text: String, vararg keys: String): Boolean = keys.any { text.contains(it) }
}
