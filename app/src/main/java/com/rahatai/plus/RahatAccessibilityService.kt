package com.rahatai.plus

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

data class ScreenElement(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val bounds: Rect,
    val node: AccessibilityNodeInfo
)

class RahatAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RahatAccessibilityService? = null
    }

    private val lastElements = mutableMapOf<Int, ScreenElement>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoScrollActive = false
    private var autoScrollIntervalMs = 6000L

    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!autoScrollActive) return
            scrollDown()
            mainHandler.postDelayed(this, autoScrollIntervalMs)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AgentLogBus.log("Rahat AI+ Full Accessibility Control connected!")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        stopAutoScroll()
        instance = null
    }

    fun isScreenOn(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isInteractive
    }

    fun isPhoneLocked(): Boolean {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        return km.isKeyguardLocked
    }

    fun startAutoScroll(intervalMs: Long) {
        autoScrollIntervalMs = intervalMs.coerceIn(2500L, 25000L)
        autoScrollActive = true
        mainHandler.removeCallbacks(autoScrollRunnable)
        mainHandler.postDelayed(autoScrollRunnable, 1200L)
        AgentLogBus.log("Auto-Scroll ON (every ${autoScrollIntervalMs / 1000}s)")
    }

    fun stopAutoScroll() {
        autoScrollActive = false
        mainHandler.removeCallbacks(autoScrollRunnable)
    }

    /**
     * Voice PIN / Password Unlock Engine:
     * 1. Wakes screen if off
     * 2. Swipes up on lock screen to reveal PIN pad or password box
     * 3. Enters each digit via lockscreen keypad nodes (or types into password field)
     * 4. Taps OK / Enter / Checkmark if still locked
     */
    suspend fun unlockWithPinOrPassword(rawCode: String): Boolean {
        val code = normalizeDigits(rawCode).trim()
        if (code.isEmpty()) return false

        if (!isScreenOn()) {
            wakeScreen()
            delay(750)
        }

        if (!isPhoneLocked()) return true

        // Check if keypad or password box is already visible; if not, swipe up to reveal it
        if (!hasLockInputVisible()) {
            swipeUpToUnlock()
            delay(850)
        }

        // Case A: Alphanumeric password box (EditText on lock screen)
        val editable = findFirstEditableNode(rootInActiveWindow)
        if (editable != null && code.any { !it.isDigit() }) {
            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
            }
            editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            delay(350)
            tapEnterKeyOnLockscreen()
            delay(650)
            return !isPhoneLocked()
        }

        // Case B: Numeric PIN pad (e.g. "1122334")
        val digitsOnly = code.filter { it.isDigit() }
        if (digitsOnly.isNotEmpty()) {
            var tappedAll = true
            for (ch in digitsOnly) {
                val ok = tapLockscreenDigit(ch)
                if (!ok) {
                    tappedAll = false
                    break
                }
                delay(180)
            }

            if (!tappedAll && editable != null) {
                // Fallback if phone uses numeric EditText instead of digit buttons
                editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, digitsOnly)
                }
                editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }

            delay(300)
            if (isPhoneLocked()) {
                tapEnterKeyOnLockscreen()
                delay(700)
            }
        }

        return !isPhoneLocked()
    }

    private fun swipeUpToUnlock() {
        val m = resources.displayMetrics
        swipe(
            m.widthPixels * 0.5f,
            m.heightPixels * 0.84f,
            m.widthPixels * 0.5f,
            m.heightPixels * 0.25f,
            260
        )
    }

    private fun hasLockInputVisible(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (findFirstEditableNode(root) != null) return true
        return findDigitNode(root, '1') != null && findDigitNode(root, '5') != null
    }

    private fun tapLockscreenDigit(digit: Char): Boolean {
        val allRoots = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { allRoots.add(it) }
        try {
            windows?.forEach { w -> w.root?.let { allRoots.add(it) } }
        } catch (_: Exception) {}

        for (root in allRoots) {
            val node = findDigitNode(root, digit)
            if (node != null) {
                if (clickNodeOrParent(node)) return true
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 5 && rect.height() > 5) {
                    return tapXY(rect.centerX().toFloat(), rect.centerY().toFloat())
                }
            }
        }
        return false
    }

    private fun findDigitNode(root: AccessibilityNodeInfo?, digit: Char): AccessibilityNodeInfo? {
        if (root == null) return null
        val dStr = digit.toString()
        val resName = root.viewIdResourceName?.lowercase().orEmpty()
        val text = root.text?.toString()?.trim().orEmpty()
        val desc = root.contentDescription?.toString()?.trim().orEmpty()

        val idMatch = resName.endsWith("key$dStr") || resName.endsWith("digit_$dStr") || resName.endsWith("num$dStr")
        val textMatch = text == dStr || text.startsWith("$dStr\n") || text.startsWith("$dStr ")
        val descMatch = desc == dStr || desc.startsWith("$dStr,") || desc.startsWith("$dStr ")

        if ((idMatch || textMatch || descMatch) && root.isVisibleToUser) {
            val rect = Rect()
            root.getBoundsInScreen(rect)
            // Avoid accidentally matching status bar clock numbers at the very top of screen
            val minY = (resources.displayMetrics.heightPixels * 0.22f).toInt()
            if (rect.centerY() > minY && rect.width() > 20 && rect.height() > 20) {
                return root
            }
        }

        for (i in 0 until root.childCount) {
            val found = findDigitNode(root.getChild(i), digit)
            if (found != null) return found
        }
        return null
    }

    private fun tapEnterKeyOnLockscreen(): Boolean {
        val root = rootInActiveWindow ?: return false
        val enterKeywords = listOf("key_enter", "enter", "ok", "done", "confirm", "check", "submit")

        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val res = node.viewIdResourceName?.lowercase().orEmpty()
            val txt = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (enterKeywords.any { k -> res.contains(k) || txt == k || desc.contains(k) } && node.isVisibleToUser) {
                return node
            }
            for (i in 0 until node.childCount) {
                val f = search(node.getChild(i))
                if (f != null) return f
            }
            return null
        }

        val target = search(root) ?: return false
        if (clickNodeOrParent(target)) return true
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return tapXY(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var curr: AccessibilityNodeInfo? = node
        while (curr != null) {
            if (curr.isClickable) {
                if (curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            curr = curr.parent
        }
        return false
    }

    private fun normalizeDigits(input: String): String {
        val bnDigits = mapOf(
            '\u09E6' to '0', '\u09E7' to '1', '\u09E8' to '2', '\u09E9' to '3', '\u09EA' to '4',
            '\u09EB' to '5', '\u09EC' to '6', '\u09ED' to '7', '\u09EE' to '8', '\u09EF' to '9'
        )
        val sb = StringBuilder()
        for (ch in input) {
            sb.append(bnDigits[ch] ?: ch)
        }
        return sb.toString()
    }

    fun dumpScreenForAI(): String {
        lastElements.clear()
        val root = rootInActiveWindow ?: return "Screen unavailable (possibly off or locked)."
        val sb = StringBuilder()
        sb.appendLine("Screen On: ${isScreenOn()}, Locked: ${isPhoneLocked()}")
        sb.appendLine("Current Package: ${root.packageName ?: "unknown"}")
        var counter = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22 || counter > 90) return
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val cls = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val isClickable = node.isClickable
            val isEditable = node.isEditable
            val rect = Rect()
            node.getBoundsInScreen(rect)

            val isVisible = rect.width() > 5 && rect.height() > 5 && node.isVisibleToUser
            val isUseful = isVisible && (isClickable || isEditable || text.isNotEmpty() || desc.isNotEmpty())

            if (isUseful) {
                val id = counter++
                lastElements[id] = ScreenElement(id, text, desc, cls, isClickable, isEditable, rect, node)
                val label = buildString {
                    if (text.isNotEmpty()) append("text=\"${text.take(60)}\" ")
                    if (desc.isNotEmpty()) append("desc=\"${desc.take(60)}\" ")
                }.trim()
                val flags = buildString {
                    if (isClickable) append("[CLICK] ")
                    if (isEditable) append("[INPUT] ")
                }.trim()
                sb.appendLine("[$id] $cls $flags $label (${rect.centerX()},${rect.centerY()})")
            }

            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }

        traverse(root, 0)
        return sb.toString()
    }

    fun clickById(id: Int): Boolean {
        val el = lastElements[id] ?: return false
        if (clickNodeOrParent(el.node)) return true
        return tapXY(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(query)
        for (node in nodes) {
            if (clickNodeOrParent(node)) return true
        }
        val match = lastElements.values.firstOrNull {
            it.text.contains(query, ignoreCase = true) || it.contentDesc.contains(query, ignoreCase = true)
        }
        if (match != null) {
            return tapXY(match.bounds.centerX().toFloat(), match.bounds.centerY().toFloat())
        }
        return false
    }

    fun tapXY(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeText(text: String, targetId: Int? = null): Boolean {
        if (targetId != null) {
            clickById(targetId)
        }
        val root = rootInActiveWindow ?: return false
        val targetNode = if (targetId != null && lastElements[targetId]?.editable == true) {
            lastElements[targetId]?.node
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: lastElements.values.firstOrNull { it.editable }?.node
        } ?: return false

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scrollDown(): Boolean {
        val m = resources.displayMetrics
        return swipe(m.widthPixels * 0.5f, m.heightPixels * 0.78f, m.widthPixels * 0.5f, m.heightPixels * 0.22f, 320)
    }

    fun scrollUp(): Boolean {
        val m = resources.displayMetrics
        return swipe(m.widthPixels * 0.5f, m.heightPixels * 0.25f, m.widthPixels * 0.5f, m.heightPixels * 0.78f, 320)
    }

    fun swipeLeft(): Boolean {
        val m = resources.displayMetrics
        return swipe(m.widthPixels * 0.85f, m.heightPixels * 0.5f, m.widthPixels * 0.15f, m.heightPixels * 0.5f, 280)
    }

    fun swipeRight(): Boolean {
        val m = resources.displayMetrics
        return swipe(m.widthPixels * 0.15f, m.heightPixels * 0.5f, m.widthPixels * 0.85f, m.heightPixels * 0.5f, 280)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun lockScreen(): Boolean {
        stopAutoScroll()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    @Suppress("DEPRECATION")
    fun wakeScreen(): Boolean {
        return try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "RahatAI:ScreenWake"
            )
            wl.acquire(4500L)
            if (wl.isHeld) wl.release()

            val intent = Intent(this, ScreenWakeActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            startActivity(intent)
            true
        } catch (e: Exception) {
            AgentLogBus.log("Wake error: ${e.message}")
            false
        }
    }

    fun openPowerMenu(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    fun openFiles(): Boolean {
        val fileIntents = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    DocumentsContract.Document.MIME_TYPE_DIR
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("android.intent.action.VIEW_DOWNLOADS").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in fileIntents) {
            try {
                startActivity(intent)
                return true
            } catch (_: Exception) {}
        }
        return openAppByName("Files") || openAppByName("My Files") || openAppByName("File Manager")
    }

    fun openAppByName(appName: String): Boolean {
        val query = appName.lowercase().trim()
        val pm = packageManager

        val shortcuts = mapOf(
            "facebook" to "com.facebook.katana",
            "fb" to "com.facebook.katana",
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "messenger" to "com.facebook.orca",
            "instagram" to "com.instagram.android",
            "tiktok" to "com.zhiliaoapp.musically",
            "chrome" to "com.android.chrome",
            "settings" to "com.android.settings",
            "camera" to "com.android.camera2"
        )

        shortcuts[query]?.let { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                return true
            }
        }

        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(query) ||
                it.activityInfo.packageName.lowercase().contains(query)
        }

        if (match != null) {
            val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
                return true
            }
        }
        return false
    }

    fun makePhoneCall(number: String, autoSpeaker: Boolean = false): Boolean {
        val clean = number.replace(Regex("[^0-9+*#]"), "")
        if (clean.isEmpty()) return false
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$clean")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            if (autoSpeaker) DeviceHardwareHelper.enableSpeakerphoneDelayed(this)
            true
        } catch (e: SecurityException) {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(dialIntent)
            true
        }
    }

    fun callContactByName(contactName: String, autoSpeaker: Boolean = false): Pair<Boolean, String> {
        val match = ContactsHelper.findContactByName(this, contactName)
        return if (match != null) {
            val ok = makePhoneCall(match.number, autoSpeaker)
            ok to match.name
        } else {
            false to contactName
        }
    }

    fun openWhatsAppToContact(contactNameOrNumber: String, prefillMessage: String = ""): Boolean {
        val match = ContactsHelper.findContactByName(this, contactNameOrNumber)
        val rawNum = match?.number ?: contactNameOrNumber
        var digits = rawNum.replace(Regex("[^0-9+]"), "")
        if (digits.startsWith("01") && digits.length == 11) {
            digits = "88$digits"
        }
        digits = digits.removePrefix("+")
        if (digits.length < 7) return openAppByName("WhatsApp")

        val encoded = Uri.encode(prefillMessage)
        val uri = Uri.parse("https://wa.me/$digits?text=$encoded")
        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (_: Exception) {
            openAppByName("WhatsApp")
        }
    }

    fun takeScreenshotAction(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }
    }

    fun closeNotificationShade(): Boolean {
        val m = resources.displayMetrics
        return swipe(m.widthPixels * 0.5f, m.heightPixels * 0.90f, m.widthPixels * 0.5f, m.heightPixels * 0.12f, 240)
    }

    /**
     * 100% OFFLINE Quick Settings Tile Automation:
     * Opens Quick Settings panel, finds Wi-Fi / Mobile Data / Bluetooth / Airplane / Hotspot / Auto-Rotate / DND,
     * handles Android 12+ unified "Internet" panel automatically, sets desired ON/OFF state, and closes panel!
     */
    suspend fun toggleQuickSetting(feature: String, desiredOn: Boolean?): Pair<Boolean, String> {
        val f = feature.uppercase()
        openQuickSettings()
        delay(800)

        val tileKeywords = when (f) {
            "WIFI" -> listOf("wi-fi", "wifi", "ওয়াই-ফাই", "ওয়াইফাই", "internet", "ইন্টারনেট")
            "DATA" -> listOf("mobile data", "cellular data", "data", "মোবাইল ডেটা", "ডেটা", "internet", "ইন্টারনেট")
            "BLUETOOTH" -> listOf("bluetooth", "ব্লুটুথ")
            "AIRPLANE" -> listOf("airplane", "flight", "বিমান", "ফ্লাইট")
            "HOTSPOT" -> listOf("hotspot", "হটস্পট")
            "DND" -> listOf("do not disturb", "dnd", "বিরক্ত করবেন না")
            "ROTATE" -> listOf("auto-rotate", "auto rotate", "rotation", "ঘোরানো")
            "LOCATION" -> listOf("location", "gps", "লোকেশন")
            "DARKMODE" -> listOf("dark theme", "dark mode", "ডার্ক মোড", "ডার্ক থিম", "night mode")
            "BATTERYSAVER" -> listOf("battery saver", "power saving", "ব্যাটারি সেভার", "পাওয়ার সেভিং")
            "NFC" -> listOf("nfc", "এনএফসি")
            else -> listOf(f.lowercase())
        }

        // First search current Quick Settings page; if not found, swipe left to page 2
        var tile = findQuickTileNode(tileKeywords)
        if (tile == null) {
            swipeLeft()
            delay(550)
            tile = findQuickTileNode(tileKeywords)
        }

        if (tile == null) {
            goBack()
            return false to "কুইক সেটিংসে অপশনটা খুঁজে পাইনি।"
        }

        val tileLabel = ((tile.text?.toString() ?: "") + " " + (tile.contentDescription?.toString() ?: "")).lowercase()
        val isUnifiedInternet = (f == "WIFI" || f == "DATA") && tileLabel.contains("internet") &&
            !tileLabel.contains("wi-fi") && !tileLabel.contains("mobile data")

        if (isUnifiedInternet) {
            // Android 12+ unified "Internet" dialog -> open it, then toggle exact Wi-Fi or Mobile Data switch
            clickNodeOrTapBounds(tile)
            delay(850)
            val subKeys = if (f == "WIFI") listOf("wi-fi", "wifi", "ওয়াই-ফাই") else listOf("mobile data", "sim", "cellular", "মোবাইল ডেটা")
            val subNode = findSwitchOrRowInDialog(subKeys)
            if (subNode != null) {
                val currOn = inferToggleStateOn(subNode)
                if (desiredOn == null || currOn == null || currOn != desiredOn) {
                    clickNodeOrTapBounds(subNode)
                    delay(400)
                }
                // Tap Done or press Back to close Internet dialog
                clickByText("Done") || clickByText("হয়েছে") || goBack()
                delay(300)
                closeNotificationShade()
                return true to buildToggleReply(f, desiredOn)
            } else {
                goBack()
                return false to "ইন্টারনেট প্যানেলে সুইচটা পাইনি।"
            }
        }

        // Direct standalone Quick Settings tile (Samsung, Xiaomi, Realme, Oppo, Vivo, Android 9-11, etc.)
        val currentStateOn = inferToggleStateOn(tile)
        if (desiredOn != null && currentStateOn != null && currentStateOn == desiredOn) {
            closeNotificationShade()
            val alreadyMsg = if (desiredOn) "আগে থেকেই চালু আছে।" else "আগে থেকেই বন্ধ আছে।"
            return true to alreadyMsg
        }

        clickNodeOrTapBounds(tile)
        delay(450)
        closeNotificationShade()
        return true to buildToggleReply(f, desiredOn)
    }

    private fun findQuickTileNode(keywords: List<String>): AccessibilityNodeInfo? {
        val roots = collectAllWindowRoots()
        for (root in roots) {
            val found = searchNodeMatchingKeywords(root, keywords)
            if (found != null) return found
        }
        return null
    }

    private fun findSwitchOrRowInDialog(keywords: List<String>): AccessibilityNodeInfo? {
        val roots = collectAllWindowRoots()
        for (root in roots) {
            val labelNode = searchNodeMatchingKeywords(root, keywords)
            if (labelNode != null) {
                // Check if parent row contains a Switch/CompoundButton
                val parent = labelNode.parent
                if (parent != null) {
                    for (i in 0 until parent.childCount) {
                        val sib = parent.getChild(i)
                        if (sib != null && (sib.isCheckable || sib.className?.toString()?.contains("Switch", true) == true)) {
                            return sib
                        }
                    }
                    if (parent.isClickable) return parent
                }
                return labelNode
            }
        }
        return null
    }

    private fun searchNodeMatchingKeywords(node: AccessibilityNodeInfo?, keywords: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        val txt = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val combined = "$txt $desc"

        if (node.isVisibleToUser && keywords.any { k -> combined.contains(k) }) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 20 && rect.height() > 20) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val f = searchNodeMatchingKeywords(node.getChild(i), keywords)
            if (f != null) return f
        }
        return null
    }

    private fun inferToggleStateOn(node: AccessibilityNodeInfo): Boolean? {
        if (node.isCheckable) return node.isChecked
        val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.stateDescription?.toString()?.lowercase().orEmpty()
        } else ""
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val all = "$stateDesc $desc"
        return when {
            all.contains(" off") || all.endsWith("off") || all.contains("disabled") || all.contains("বন্ধ") || all.contains("not selected") -> false
            all.contains(" on") || all.endsWith("on") || all.contains("connected") || all.contains("चालू") || all.contains("চালু") || all.contains("selected") -> true
            else -> null
        }
    }

    private fun clickNodeOrTapBounds(node: AccessibilityNodeInfo): Boolean {
        if (clickNodeOrParent(node)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return if (rect.width() > 5 && rect.height() > 5) {
            tapXY(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else false
    }

    private fun collectAllWindowRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { list.add(it) }
        try {
            windows?.forEach { w -> w.root?.let { if (it !in list) list.add(it) } }
        } catch (_: Exception) {}
        return list
    }

    private fun buildToggleReply(feature: String, desiredOn: Boolean?): String {
        val nameBn = when (feature) {
            "WIFI" -> "ওয়াইফাই"
            "DATA" -> "মোবাইল ডেটা"
            "BLUETOOTH" -> "ব্লুটুথ"
            "AIRPLANE" -> "এয়ারপ্লেন মোড"
            "HOTSPOT" -> "হটস্পট"
            "DND" -> "ডু নট ডিস্টার্ব"
            "ROTATE" -> "অটো রোটেট"
            "LOCATION" -> "লোকেশন"
            "DARKMODE" -> "ডার্ক মোড"
            "BATTERYSAVER" -> "ব্যাটারি সেভার"
            "NFC" -> "এনএফসি"
            else -> "সেটিংস"
        }
        return when (desiredOn) {
            true -> "$nameBn চালু করে দিয়েছি।"
            false -> "$nameBn বন্ধ করে দিয়েছি।"
            null -> "$nameBn পরিবর্তন করে দিয়েছি।"
        }
    }


    /**
     * Hands-Free WhatsApp Voice Call or Video Call to any contact by Bangla/English name!
     */
    suspend fun whatsappCallContact(contactName: String, videoCall: Boolean = false): Pair<Boolean, String> {
        val match = ContactsHelper.findContactByName(this, contactName)
        val displayName = match?.name ?: contactName
        val opened = openWhatsAppToContact(contactName, "")
        if (!opened) return false to "হোয়াটসঅ্যাপ খুলতে পারিনি।"

        delay(1700)
        val targets = if (videoCall) {
            listOf("Video call", "video call", "ভিডিও কল")
        } else {
            listOf("Voice call", "voice call", "Audio call", "ভয়েস কল", "কল")
        }

        var clicked = false
        for (t in targets) {
            if (clickByTextOrDescExact(t)) {
                clicked = true
                break
            }
        }

        if (clicked) {
            delay(700)
            // Handle optional WhatsApp confirmation dialog ("Call" / "Start voice call")
            clickByTextOrDescExact("Call") || clickByTextOrDescExact("কল করুন")
            val kind = if (videoCall) "ভিডিও কল" else "হোয়াটসঅ্যাপ কল"
            return true to "$displayName কে $kind দিচ্ছি।"
        }
        return false to "$displayName এর চ্যাট খুলেছি, কিন্তু কল বাটনটা খুঁজে পাইনি।"
    }

    /**
     * Hands-Free WhatsApp Message Auto-Send!
     * Opens chat prefilled with message AND automatically taps Send!
     */
    suspend fun whatsappSendMessage(contactName: String, message: String): Pair<Boolean, String> {
        val match = ContactsHelper.findContactByName(this, contactName)
        val displayName = match?.name ?: contactName
        val opened = openWhatsAppToContact(contactName, message)
        if (!opened) return false to "হোয়াটসঅ্যাপ খুলতে পারিনি।"

        delay(1700)
        val sendKeys = listOf("Send", "send", "পাঠান")
        for (k in sendKeys) {
            if (clickByTextOrDescExact(k)) {
                return true to "$displayName কে হোয়াটসঅ্যাপে মেসেজ পাঠিয়ে দিয়েছি।"
            }
        }
        return true to "$displayName এর চ্যাটে মেসেজ লিখে দিয়েছি।"
    }

    fun clickByTextOrDescExact(query: String): Boolean {
        val roots = collectAllWindowRoots()
        for (root in roots) {
            val found = searchNodeMatchingKeywords(root, listOf(query.lowercase()))
            if (found != null) {
                if (clickNodeOrTapBounds(found)) return true
            }
        }
        return false
    }

    /** Direct YouTube Search hands-free */
    fun searchYouTube(query: String): Boolean {
        val encoded = Uri.encode(query)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            openAppByName("YouTube")
        }
    }

    /** Direct Google Web Search */
    fun searchGoogle(query: String): Boolean {
        val encoded = Uri.encode(query)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            openAppByName("Chrome")
        }
    }

    /** Set an Android Alarm completely hands-free (Offline!) */
    fun setAlarmHandsFree(hour24: Int, minute: Int, label: String = "Rahat AI+ Alarm"): Boolean {
        return try {
            val intent = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour24.coerceIn(0, 23))
                putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }


    /** Long-Press gesture at (x, y) — useful for home screen icons, WhatsApp messages, etc. */
    fun longPressXY(x: Float, y: Float, durationMs: Long = 900L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun longPressByText(query: String): Boolean {
        val roots = collectAllWindowRoots()
        for (root in roots) {
            val found = searchNodeMatchingKeywords(root, listOf(query.lowercase()))
            if (found != null) {
                if (found.isLongClickable && found.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                    return true
                }
                val rect = Rect()
                found.getBoundsInScreen(rect)
                if (rect.width() > 5 && rect.height() > 5) {
                    return longPressXY(rect.centerX().toFloat(), rect.centerY().toFloat())
                }
            }
        }
        return false
    }

    /** Finds an installed app's package name by human label (Bangla/English) */
    fun findInstalledPackage(appName: String): Pair<String, String>? {
        val query = appName.lowercase().trim()
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)

        // Exact label match first
        val exact = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == query }
        if (exact != null) return exact.activityInfo.packageName to exact.loadLabel(pm).toString()

        // Partial match
        val partial = apps.firstOrNull {
            val lbl = it.loadLabel(pm).toString().lowercase()
            val pkg = it.activityInfo.packageName.lowercase()
            lbl.contains(query) || pkg.contains(query)
        }
        return partial?.let { it.activityInfo.packageName to it.loadLabel(pm).toString() }
    }

    /**
     * 100% OFFLINE DIRECT APP UNINSTALLER:
     * Finds the installed app, triggers Android Uninstall dialog, and automatically taps OK / Uninstall!
     */
    suspend fun uninstallAppByName(appName: String): Pair<Boolean, String> {
        val found = findInstalledPackage(appName)
            ?: return false to "$appName অ্যাপটা তোমার ফোনে খুঁজে পাইনি।"

        val (pkg, label) = found
        if (pkg == packageName) {
            return false to "নিজেকে নিজে আনইনস্টল করতে পারব না বন্ধু!"
        }

        try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            return false to "$label আনইনস্টল স্ক্রিন খোলা যায়নি।"
        }

        delay(1200)
        // Auto-tap Android's Uninstall confirmation button ("OK", "Uninstall", "আনইনস্টল")
        val confirmKeys = listOf("ok", "uninstall", "আনইনস্টল", "ঠিক আছে", "delete")
        var tapped = false
        for (attempt in 1..4) {
            val roots = collectAllWindowRoots()
            for (root in roots) {
                val btn = findExactClickableButton(root, confirmKeys)
                if (btn != null && clickNodeOrTapBounds(btn)) {
                    tapped = true
                    break
                }
            }
            if (tapped) break
            delay(500)
        }

        return if (tapped) {
            true to "$label অ্যাপটা আনইনস্টল করে দিয়েছি।"
        } else {
            true to "$label এর আনইনস্টল অপশন খুলে দিয়েছি, ওকে বাটনে চাপ দাও।"
        }
    }

    /**
     * AUTONOMOUS PLAY STORE DOWNLOADER & AUTO-OPENER:
     * 1. Opens Google Play Store directly to the searched app
     * 2. Taps Install (or taps the first app card if on search results, then taps Install)
     * 3. Watches screen up to 90 seconds until download & installation completes
     * 4. Automatically taps "Open" the moment it becomes clickable!
     */
    suspend fun installAndOpenFromPlayStore(appName: String, autoOpen: Boolean = true): Pair<Boolean, String> {
        val clean = appName.trim()
        if (clean.isEmpty()) return false to "কোন অ্যাপটা ডাউনলোড করব বলোনি।"

        // If already installed and user asked to open, launch directly!
        val already = findInstalledPackage(clean)
        if (already != null && autoOpen) {
            openAppByName(already.second)
            return true to "${already.second} আগেই ইনস্টল করা ছিল, খুলে দিয়েছি!"
        }

        val encoded = Uri.encode(clean)
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$encoded&c=apps")).apply {
            setPackage("com.android.vending")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(marketIntent)
        } catch (_: Exception) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=$encoded&c=apps")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(webIntent)
        }

        AgentLogBus.updateStatus("Play Store: $clean")
        delay(2400)

        // Step 1: Look for direct "Install" button on Play Store search result or app page
        val installKeys = listOf("install", "ইনস্টল")
        var clickedInstall = tapPlayStoreButton(installKeys)

        // If not directly visible, tap the app title to open its details page, then tap Install
        if (!clickedInstall) {
            clickByText(clean)
            delay(2000)
            clickedInstall = tapPlayStoreButton(installKeys)
        }

        if (!clickedInstall) {
            // Check if "Open" / "Update" is already shown
            if (autoOpen && tapPlayStoreButton(listOf("open", "খুলুন", "ওপেন"))) {
                return true to "$clean আগেই ইনস্টল ছিল, খুলে দিয়েছি!"
            }
            return false to "প্লে স্টোরে $clean খুঁজেছি, কিন্তু ইনস্টল বাটনটা পাইনি।"
        }

        if (!autoOpen) {
            return true to "$clean ডাউনলোড শুরু করে দিয়েছি।"
        }

        AgentLogBus.log("Play Store: Downloading $clean... waiting to auto-open")
        AgentLogBus.updateStatus("Downloading $clean...")

        // Step 2: Poll screen for up to 90 seconds until "Open" button becomes enabled!
        val openKeys = listOf("open", "খুলুন", "ওপেন")
        val maxChecks = 36 // 36 * 2.5s = 90 seconds
        for (i in 1..maxChecks) {
            delay(2500)
            val roots = collectAllWindowRoots()
            for (root in roots) {
                val openBtn = findExactClickableButton(root, openKeys)
                if (openBtn != null && openBtn.isEnabled) {
                    clickNodeOrTapBounds(openBtn)
                    return true to "$clean ডাউনলোড শেষ করে খুলে দিয়েছি!"
                }
            }
            // Also check if package finished installing in background
            val installedNow = findInstalledPackage(clean)
            if (installedNow != null) {
                openAppByName(installedNow.second)
                return true to "$clean ইনস্টল হয়ে গেছে, খুলে দিয়েছি!"
            }
        }

        return true to "$clean এখনো ডাউনলোড হচ্ছে। শেষ হলেই ফোনে চলে আসবে।"
    }

    private fun tapPlayStoreButton(exactLabels: List<String>): Boolean {
        val roots = collectAllWindowRoots()
        for (root in roots) {
            val btn = findExactClickableButton(root, exactLabels)
            if (btn != null && btn.isEnabled && clickNodeOrTapBounds(btn)) {
                return true
            }
        }
        return false
    }

    private fun findExactClickableButton(node: AccessibilityNodeInfo?, exactLabels: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        if (node.isVisibleToUser && exactLabels.any { it == txt || it == desc }) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 25 && rect.height() > 20) return node
        }
        for (i in 0 until node.childCount) {
            val f = findExactClickableButton(node.getChild(i), exactLabels)
            if (f != null) return f
        }
        return null
    }

    /** 100% OFFLINE: Turn OFF / Dismiss alarms hands-free */
    suspend fun dismissAlarmsHandsFree(): Pair<Boolean, String> {
        // Try Android's built-in Dismiss Alarm intent first
        try {
            val intent = Intent(android.provider.AlarmClock.ACTION_DISMISS_ALARM).apply {
                putExtra(android.provider.AlarmClock.EXTRA_ALARM_SEARCH_MODE, android.provider.AlarmClock.ALARM_SEARCH_MODE_NEXT)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            return true to "পরবর্তী অ্যালার্ম বন্ধ করে দিয়েছি।"
        } catch (_: Exception) {}

        // Fallback: Open Show Alarms screen and toggle off active alarm switches
        return try {
            val showIntent = Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(showIntent)
            delay(1300)
            var turnedOff = 0
            val roots = collectAllWindowRoots()
            for (root in roots) {
                val switches = mutableListOf<AccessibilityNodeInfo>()
                collectCheckedSwitches(root, switches)
                for (sw in switches) {
                    if (clickNodeOrTapBounds(sw)) {
                        turnedOff++
                        delay(250)
                    }
                }
            }
            if (turnedOff > 0) true to "$turnedOff টা অ্যালার্ম বন্ধ করে দিয়েছি।"
            else true to "অ্যালার্ম লিস্ট খুলে দিয়েছি, কোনো চালু অ্যালার্ম পাইনি।"
        } catch (_: Exception) {
            false to "অ্যালার্ম অ্যাপ খুলতে পারিনি।"
        }
    }

    private fun collectCheckedSwitches(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        if (node.isVisibleToUser && node.isCheckable && node.isChecked) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectCheckedSwitches(node.getChild(i), out)
        }
    }

    /** 100% OFFLINE: Set a Countdown Timer hands-free */
    fun setTimerHandsFree(seconds: Int, label: String = "Rahat AI+ Timer"): Boolean {
        return try {
            val intent = Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(android.provider.AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(5))
                putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }


    /** Submits active text box / keyboard Search or Enter button */
    fun pressKeyboardEnterOrSearch(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }
        val enterKeys = listOf("search", "go", "send", "done", "next", "submit", "enter", "সার্চ", "খুঁজুন", "পাঠান")
        for (k in enterKeys) {
            val btn = findExactClickableButton(root, listOf(k))
            if (btn != null && clickNodeOrTapBounds(btn)) return true
        }
        return false
    }

    /** Custom swipe between any two screen coordinates (e.g. sliders, pull-to-refresh, games) */
    fun swipeCustomXY(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L): Boolean {
        return swipe(x1, y1, x2, y2, durationMs.coerceIn(100L, 1500L))
    }

    /** Double tap on any text/element (e.g. Instagram/TikTok/Reels Like!) */
    suspend fun doubleTapByTextOrCenter(query: String = ""): Boolean {
        val m = resources.displayMetrics
        var x = m.widthPixels * 0.5f
        var y = m.heightPixels * 0.48f
        if (query.isNotBlank()) {
            val roots = collectAllWindowRoots()
            for (r in roots) {
                val n = searchNodeMatchingKeywords(r, listOf(query.lowercase()))
                if (n != null) {
                    val rect = Rect()
                    n.getBoundsInScreen(rect)
                    if (rect.width() > 5 && rect.height() > 5) {
                        x = rect.centerX().toFloat()
                        y = rect.centerY().toFloat()
                        break
                    }
                }
            }
        }
        tapXY(x, y)
        delay(110)
        return tapXY(x, y)
    }

    /** Reads clean visible text from the current screen aloud (100% offline!) */
    fun extractReadableScreenText(maxChars: Int = 600): String {
        val root = rootInActiveWindow ?: return ""
        val seen = LinkedHashSet<String>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 20 || seen.size >= 40) return
            if (node.isVisibleToUser) {
                val txt = node.text?.toString()?.trim().orEmpty()
                if (txt.length >= 2 && !txt.all { it.isDigit() || it == ':' }) {
                    seen.add(txt)
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return seen.joinToString(". ").take(maxChars)
    }

    /** Open ANY website / URL / deep link */
    fun openUrl(rawUrl: String): Boolean {
        val fixed = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(fixed)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Open ANY specific Android Settings screen directly (100% Offline!) */
    fun openAndroidSettingsPage(page: String): Boolean {
        val action = when (page.uppercase()) {
            "WIFI" -> android.provider.Settings.ACTION_WIFI_SETTINGS
            "BLUETOOTH" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
            "DISPLAY", "BRIGHTNESS" -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
            "SOUND", "VOLUME" -> android.provider.Settings.ACTION_SOUND_SETTINGS
            "BATTERY" -> android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS
            "STORAGE" -> android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "APPS" -> android.provider.Settings.ACTION_APPLICATION_SETTINGS
            "SECURITY" -> android.provider.Settings.ACTION_SECURITY_SETTINGS
            "LOCATION", "GPS" -> android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "LANGUAGE" -> android.provider.Settings.ACTION_LOCALE_SETTINGS
            "DATE", "TIME" -> android.provider.Settings.ACTION_DATE_SETTINGS
            "AIRPLANE" -> android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "DATA", "NETWORK" -> android.provider.Settings.ACTION_WIRELESS_SETTINGS
            "ACCESSIBILITY" -> android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
            "DEVELOPER" -> android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "ABOUT" -> android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS
            else -> android.provider.Settings.ACTION_SETTINGS
        }
        return try {
            startActivity(Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            true
        } catch (_: Exception) {
            openAppByName("Settings")
        }
    }

    /** Start turn-by-turn Google Maps navigation to ANY place in the world */
    fun openMapsNavigation(destination: String): Boolean {
        val encoded = Uri.encode(destination.trim())
        val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded")).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(navIntent)
            true
        } catch (_: Exception) {
            openUrl("https://www.google.com/maps/dir/?api=1&destination=$encoded")
        }
    }

    /** Search nearby places on Google Maps (e.g. "hospital", "restaurant", "ATM") */
    fun openMapsSearch(query: String): Boolean {
        val encoded = Uri.encode(query.trim())
        val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(mapIntent)
            true
        } catch (_: Exception) {
            openUrl("https://www.google.com/maps/search/$encoded")
        }
    }

    /** Hands-Free Camera Photo, Selfie, or Video Recorder (100% Offline!) */
    suspend fun openCameraAndCapture(frontCamera: Boolean = false, video: Boolean = false): Pair<Boolean, String> {
        val action = if (video) {
            android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA
        } else {
            android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        }
        val intent = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (frontCamera) {
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            }
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            openAppByName("Camera")
        }

        delay(2200)
        // Try tapping camera shutter button hands-free
        val shutterKeys = if (video) {
            listOf("start video", "record", "shutter", "ভিডিও")
        } else {
            listOf("shutter", "take photo", "capture", "photo", "ছবি তুলুন", "ক্যামেরা")
        }
        val roots = collectAllWindowRoots()
        for (r in roots) {
            val btn = searchNodeMatchingKeywords(r, shutterKeys)
            if (btn != null && clickNodeOrTapBounds(btn)) {
                val reply = when {
                    video -> "ভিডিও রেকর্ডিং শুরু করে দিয়েছি।"
                    frontCamera -> "সেলফি তুলে দিয়েছি!"
                    else -> "ছবি তুলে দিয়েছি!"
                }
                return true to reply
            }
        }
        return true to "ক্যামেরা খুলে দিয়েছি।"
    }

    /** Opens Recents and taps Clear All / Close All (100% Offline RAM cleanup!) */
    suspend fun clearAllRecentApps(): Pair<Boolean, String> {
        openRecents()
        delay(950)
        val clearKeys = listOf("clear all", "close all", "clear", "সব মুছুন", "সব বন্ধ")
        val roots = collectAllWindowRoots()
        for (r in roots) {
            val btn = searchNodeMatchingKeywords(r, clearKeys)
            if (btn != null && clickNodeOrTapBounds(btn)) {
                return true to "সব রিসেন্ট অ্যাপ বন্ধ করে দিয়েছি।"
            }
        }
        return true to "রিসেন্ট অ্যাপ স্ক্রিন খুলে দিয়েছি।"
    }

    /** Toggles Android Split-Screen mode */
    fun toggleSplitScreen(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
    }

    /** Opens Email composer prefilled */
    fun composeEmail(toEmail: String, subject: String, body: String): Boolean {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${Uri.encode(toEmail)}")
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            openAppByName("Gmail")
        }
    }

    /** Adds a Calendar Event / Reminder */
    fun addCalendarEvent(title: String, description: String = ""): Boolean {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = android.provider.CalendarContract.Events.CONTENT_URI
            putExtra(android.provider.CalendarContract.Events.TITLE, title)
            putExtra(android.provider.CalendarContract.Events.DESCRIPTION, description)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Returns compact list of up to 45 installed app names so Gemini AI knows EVERY app on this phone! */
    fun getInstalledAppsCompact(): String {
        return try {
            val pm = packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
            val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
                .map { it.loadLabel(pm).toString().trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .take(45)
            apps.joinToString(", ")
        } catch (_: Exception) {
            ""
        }
    }

}
