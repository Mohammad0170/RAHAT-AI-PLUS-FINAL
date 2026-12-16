package com.rahatai.plus

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object DeviceHardwareHelper {

    private var torchIsOn = false

    fun isInternetAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Exception) {
            false
        }
    }

    fun setFlashlight(context: Context, turnOn: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(cameraId, turnOn)
            torchIsOn = turnOn
            true
        } catch (e: Exception) {
            AgentLogBus.log("Torch error: ${e.message}")
            false
        }
    }

    fun toggleFlashlight(context: Context): Boolean {
        return setFlashlight(context, !torchIsOn)
    }

    fun adjustVolume(context: Context, mode: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream)
        val curr = am.getStreamVolume(stream)

        return when (mode.uppercase()) {
            "UP" -> {
                val next = (curr + maxOf(1, max / 5)).coerceAtMost(max)
                am.setStreamVolume(stream, next, AudioManager.FLAG_SHOW_UI)
                "ভলিউম বাড়িয়ে দিয়েছি।"
            }
            "DOWN" -> {
                val next = (curr - maxOf(1, max / 5)).coerceAtLeast(0)
                am.setStreamVolume(stream, next, AudioManager.FLAG_SHOW_UI)
                "ভলিউম কমিয়ে দিয়েছি।"
            }
            "MAX", "FULL" -> {
                am.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI)
                "ভলিউম ফুল করে দিয়েছি।"
            }
            "MUTE", "SILENT" -> {
                am.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                "সাউন্ড মিউট করে দিয়েছি।"
            }
            else -> "ভলিউম ঠিক করে দিয়েছি।"
        }
    }

    fun sendMediaCommand(context: Context, action: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val keyCode = when (action.uppercase()) {
            "PLAY" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "PAUSE", "STOP" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "NEXT" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "PREVIOUS", "PREV" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return when (action.uppercase()) {
            "PLAY" -> "প্লে করে দিয়েছি।"
            "PAUSE", "STOP" -> "পজ করে দিয়েছি।"
            "NEXT" -> "পরেরটা চালিয়ে দিয়েছি।"
            "PREVIOUS", "PREV" -> "আগেরটায় গিয়েছি।"
            else -> "মিডিয়া কন্ট্রোল করেছি।"
        }
    }

    fun getBatteryPercent(context: Context): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    fun getCurrentTimeBangla(): String {
        val cal = Calendar.getInstance()
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val hour12 = cal.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val min = cal.get(Calendar.MINUTE)
        val period = when (hour24) {
            in 4..5 -> "ভোর"
            in 6..11 -> "সকাল"
            in 12..14 -> "দুপুর"
            in 15..17 -> "বিকেল"
            in 18..19 -> "সন্ধ্যা"
            else -> "রাত"
        }
        val minPart = if (min == 0) "" else " বেজে $min মিনিট"
        return "এখন $period $hour12 টা$minPart।"
    }

    fun getCurrentDateBangla(): String {
        val fmt = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale("bn", "BD"))
        return "আজ ${fmt.format(Date())}।"
    }

    fun enableSpeakerphoneDelayed(context: Context) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.mode = AudioManager.MODE_IN_CALL
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            } catch (_: Exception) {}
        }, 2200L)
    }

    fun adjustBrightness(context: Context, mode: String): Pair<Boolean, String> {
        if (!android.provider.Settings.System.canWrite(context)) {
            return false to "ব্রাইটনেস বদলাতে কন্ট্রোল ট্যাব থেকে মডিফাই সেটিংস পারমিশন দাও।"
        }
        return try {
            val cr = context.contentResolver
            android.provider.Settings.System.putInt(
                cr,
                android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val curr = android.provider.Settings.System.getInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128)
            val next = when (mode.uppercase()) {
                "UP" -> (curr + 55).coerceAtMost(255)
                "DOWN" -> (curr - 55).coerceAtLeast(15)
                "MAX", "FULL" -> 255
                "MIN", "LOW" -> 20
                else -> 140
            }
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, next)
            val msg = when (mode.uppercase()) {
                "UP", "MAX", "FULL" -> "স্ক্রিনের আলো বাড়িয়ে দিয়েছি।"
                "DOWN", "MIN", "LOW" -> "স্ক্রিনের আলো কমিয়ে দিয়েছি।"
                else -> "ব্রাইটনেস ঠিক করে দিয়েছি।"
            }
            true to msg
        } catch (_: Exception) {
            false to "ব্রাইটনেস পরিবর্তন করতে পারিনি।"
        }
    }

    /** 100% OFFLINE SMS Sender via cellular network (no Wi-Fi/Data needed!) */
    fun sendOfflineSms(context: Context, recipientNameOrNumber: String, message: String): Pair<Boolean, String> {
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.SEND_SMS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return false to "এসএমএস পাঠাতে কন্ট্রোল ট্যাব থেকে এসএমএস পারমিশন চালু করো।"
        }
        val match = ContactsHelper.findContactByName(context, recipientNameOrNumber)
        val number = (match?.number ?: recipientNameOrNumber).replace(Regex("[^0-9+]"), "")
        val label = match?.name ?: recipientNameOrNumber
        if (number.length < 3) {
            return false to "$recipientNameOrNumber নামে কোনো নম্বর খুঁজে পাইনি।"
        }
        return try {
            val smsManager = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                context.getSystemService(android.telephony.SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                android.telephony.SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(number, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(number, null, message, null, null)
            }
            true to "$label কে অফলাইন এসএমএস পাঠিয়ে দিয়েছি।"
        } catch (e: Exception) {
            AgentLogBus.log("SMS error: ${e.message}")
            false to "এসএমএস পাঠাতে সমস্যা হয়েছে।"
        }
    }


    /** Set phone ringer mode: SILENT, VIBRATE, or NORMAL (Offline!) */
    fun setRingerMode(context: Context, mode: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return try {
            when (mode.uppercase()) {
                "SILENT" -> {
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                    "ফোন সাইলেন্ট মোডে দিয়ে দিয়েছি।"
                }
                "VIBRATE" -> {
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    "ফোন ভাইব্রেট মোডে দিয়ে দিয়েছি।"
                }
                else -> {
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    "ফোন নরমাল রিং মোডে দিয়ে দিয়েছি।"
                }
            }
        } catch (_: SecurityException) {
            // If Android blocks silent mode without DND policy access, fall back to vibrate + media mute
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            try { am.ringerMode = AudioManager.RINGER_MODE_VIBRATE } catch (_: Exception) {}
            "ফোন ভাইব্রেট আর মিউট করে দিয়েছি।"
        }
    }

    /** Set automatic brightness mode ON */
    fun setAutoBrightness(context: Context): Pair<Boolean, String> {
        if (!android.provider.Settings.System.canWrite(context)) {
            return false to "ব্রাইটনেস বদলাতে মডিফাই সেটিংস পারমিশন দাও।"
        }
        return try {
            android.provider.Settings.System.putInt(
                context.contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            )
            true to "অটো ব্রাইটনেস চালু করে দিয়েছি।"
        } catch (_: Exception) {
            false to "অটো ব্রাইটনেস চালু করতে পারিনি।"
        }
    }

    /** Copy text to system clipboard */
    fun copyToClipboard(context: Context, text: String): Boolean {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("RahatAI", text))
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Get full battery + charging report in natural Bangladeshi Bangla */
    fun getBatteryStatusBangla(context: Context): String {
        val pct = getBatteryPercent(context)
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val charging = bm.isCharging
        val chargeTxt = if (charging) "আর এখন চার্জ হচ্ছে" else ""
        return "তোমার ফোনে এখন $pct পার্সেন্ট চার্জ আছে $chargeTxt।".trim()
    }

    /**
     * 100% OFFLINE Voice Calculator for Bangla & English:
     * Handles "+", "-", "*", "/", "যোগ", "বিয়োগ", "গুণ", "ভাগ", "plus", "minus", "times", "divided by", "%"
     */
    fun solveOfflineMath(raw: String): String? {
        val bn = mapOf(
            '\u09E6' to '0', '\u09E7' to '1', '\u09E8' to '2', '\u09E9' to '3', '\u09EA' to '4',
            '\u09EB' to '5', '\u09EC' to '6', '\u09ED' to '7', '\u09EE' to '8', '\u09EF' to '9'
        )
        val ascii = buildString { for (ch in raw.lowercase()) append(bn[ch] ?: ch) }
            .replace("যোগ", "+")
            .replace("plus", "+")
            .replace("বিয়োগ", "-")
            .replace("বিয়োগ", "-")
            .replace("minus", "-")
            .replace("গুণ", "*")
            .replace("গুন", "*")
            .replace("into", "*")
            .replace("times", "*")
            .replace("multiply", "*")
            .replace("x", "*")
            .replace("ভাগ", "/")
            .replace("divided by", "/")
            .replace("divide", "/")

        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*([+\\-*/])\\s*(\\d+(?:\\.\\d+)?)").find(ascii) ?: return null
        val a = m.groupValues[1].toDoubleOrNull() ?: return null
        val op = m.groupValues[2]
        val b = m.groupValues[3].toDoubleOrNull() ?: return null

        val ans = when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (b == 0.0) return "শূন্য দিয়ে ভাগ করা যায় না।" else a / b
            else -> return null
        }
        val formatted = if (ans % 1.0 == 0.0) ans.toLong().toString() else String.format(Locale.US, "%.2f", ans)
        return "উত্তর হবে $formatted।"
    }

}
