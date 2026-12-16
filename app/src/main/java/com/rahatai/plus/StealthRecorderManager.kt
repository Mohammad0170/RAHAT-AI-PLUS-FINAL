package com.rahatai.plus

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class StealthMode {
    NONE,
    AUDIO,
    DUAL_VIDEO
}

/**
 * Headless Background Audio & Dual-Camera (Front + Back) Video Recorder.
 * - Opens ZERO recorder or camera apps on screen.
 * - Saves Audio to Internal Storage -> Music/RahatAI (or any user-selected custom folder via SAF).
 * - Saves Dual Video (Back + Front) to user's selected folder or Movies/RahatAI.
 * - Automatically detects concurrent front+back camera support and falls back safely if hardware permits 1 camera at a time.
 */
object StealthRecorderManager {

    @Volatile
    var currentMode: StealthMode = StealthMode.NONE
        private set

    private const val PREFS_NAME = "rahat_ai_prefs"
    const val KEY_FOLDER_URI = "recording_folder_uri"
    const val KEY_FOLDER_LABEL = "recording_folder_label"
    const val KEY_AUTO_AUDIO_ON_HEY_AI = "stealth_auto_audio_hey_ai"

    private data class OutputTarget(
        val uri: Uri?,
        val pfd: ParcelFileDescriptor?,
        val legacyFile: File?,
        val displayName: String,
        val isMediaStorePending: Boolean
    )

    private class CameraSessionHolder(
        val label: String,
        val cameraId: String,
        var recorder: MediaRecorder? = null,
        var output: OutputTarget? = null,
        var cameraDevice: CameraDevice? = null,
        var captureSession: CameraCaptureSession? = null
    )

    // Audio session state
    private var audioRecorder: MediaRecorder? = null
    private var audioOutput: OutputTarget? = null

    // Dual video session state
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private val activeCamHolders = mutableListOf<CameraSessionHolder>()
    private val lock = Any()

    fun isRecording(): Boolean = currentMode != StealthMode.NONE

    fun getSelectedFolderLabel(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_FOLDER_LABEL, "Internal Storage / Music / RahatAI (Default)")
            ?: "Internal Storage / Music / RahatAI (Default)"
    }

    fun saveCustomFolder(context: Context, treeUri: Uri) {
        val label = extractFriendlyFolderName(treeUri)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_FOLDER_URI, treeUri.toString())
            .putString(KEY_FOLDER_LABEL, "Custom: $label")
            .apply()
        AgentLogBus.log("Save Folder set: $label")
    }

    fun resetFolderToDefault(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_FOLDER_URI)
            .remove(KEY_FOLDER_LABEL)
            .apply()
        AgentLogBus.log("Save Folder reset to Music/RahatAI")
    }

    private fun extractFriendlyFolderName(treeUri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            docId.substringAfter(":", docId).ifBlank { "Selected Folder" }
        } catch (_: Exception) {
            "Selected Folder"
        }
    }

    /**
     * Starts silent background audio recording without opening any recorder app.
     * Saves as M4A in Internal Storage -> Music/RahatAI (or user's custom folder).
     */
    fun startSilentAudioRecording(context: Context): Pair<Boolean, String> {
        synchronized(lock) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return false to "Microphone permission lagbe."
            }
            if (currentMode == StealthMode.AUDIO) {
                return true to "Audio recording already running."
            }
            if (currentMode != StealthMode.NONE) {
                stopAllInternal(context)
            }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "Rec_Audio_$stamp.m4a"
            val target = createOutputTarget(context, fileName, "audio/mp4", isVideo = false)
                ?: return false to "Storage folder-e file create kora jayni."

            val rec = createMediaRecorder(context)
            return try {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(44100)
                rec.setAudioEncodingBitRate(128000)
                rec.setMaxDuration(60 * 60 * 1000) // 60 min safety cap

                if (target.pfd != null) {
                    rec.setOutputFile(target.pfd.fileDescriptor)
                } else if (target.legacyFile != null) {
                    rec.setOutputFile(target.legacyFile.absolutePath)
                } else {
                    throw IllegalStateException("No valid output descriptor")
                }

                rec.prepare()
                rec.start()

                audioRecorder = rec
                audioOutput = target
                currentMode = StealthMode.AUDIO
                AgentLogBus.updateRecordingState("REC AUDIO")
                AgentLogBus.log("Silent Audio REC started -> ${target.displayName}")
                true to "Audio recording started -> ${target.displayName}"
            } catch (e: Exception) {
                try { rec.release() } catch (_: Exception) {}
                cleanupFailedOutput(context, target)
                AgentLogBus.log("Audio REC error: ${e.message}")
                false to "Audio recording start kora jayni: ${e.message}"
            }
        }
    }

    /**
     * Starts silent headless hidden video recording using Front AND Back cameras simultaneously!
     * - Opens NO camera app or preview screen.
     * - Back camera captures Video + Audio; Front camera captures Video simultaneously (so mic never conflicts).
     * - If device hardware only allows 1 camera stream at once, Back camera continues recording cleanly.
     */
    @SuppressLint("MissingPermission")
    fun startSilentDualVideoRecording(context: Context): Pair<Boolean, String> {
        synchronized(lock) {
            val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (!hasCam) {
                return false to "Hidden video-r jonno Control tab theke Camera permission allow koro."
            }

            if (currentMode != StealthMode.NONE) {
                stopAllInternal(context)
            }

            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var backId: String? = null
            var frontId: String? = null

            try {
                for (id in cm.cameraIdList) {
                    val chars = cm.getCameraCharacteristics(id)
                    val facing = chars.get(CameraCharacteristics.LENS_FACING)
                    if (facing == CameraCharacteristics.LENS_FACING_BACK && backId == null) backId = id
                    if (facing == CameraCharacteristics.LENS_FACING_FRONT && frontId == null) frontId = id
                }
            } catch (e: Exception) {
                return false to "Camera access error: ${e.message}"
            }

            if (backId == null && frontId == null) {
                return false to "Phone-e kono camera khuje pawa jayni."
            }

            // Check hardware concurrent camera capability on Android 11+
            var supportsConcurrent = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && backId != null && frontId != null) {
                try {
                    val sets = cm.concurrentCameraIds
                    supportsConcurrent = sets.any { s -> s.contains(backId) && s.contains(frontId) }
                } catch (_: Exception) {}
            }

            val thread = HandlerThread("RahatStealthCam").apply { start() }
            camThread = thread
            val handler = Handler(thread.looper)
            camHandler = handler
            currentMode = StealthMode.DUAL_VIDEO

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val startedLabels = mutableListOf<String>()

            // 1. Always start Back camera first (with Audio if mic permission granted)
            if (backId != null) {
                val okBack = launchHeadlessCamera(
                    context = context,
                    cm = cm,
                    cameraId = backId,
                    label = "Back",
                    fileName = "Rec_Back_$stamp.mp4",
                    withAudio = hasMic,
                    handler = handler
                )
                if (okBack) startedLabels.add("Back")
            }

            // 2. Also start Front camera simultaneously (video-only if Back already grabbed mic)
            if (frontId != null) {
                val frontWithAudio = hasMic && startedLabels.isEmpty()
                // Slight stagger (350ms) helps multi-ISP Android HALs initialize both streams cleanly
                val fId = frontId
                handler.postDelayed({
                    synchronized(lock) {
                        if (currentMode != StealthMode.DUAL_VIDEO) return@postDelayed
                        val okFront = launchHeadlessCamera(
                            context = context,
                            cm = cm,
                            cameraId = fId,
                            label = "Front",
                            fileName = "Rec_Front_$stamp.mp4",
                            withAudio = frontWithAudio,
                            handler = handler
                        )
                        if (okFront) {
                            AgentLogBus.log("Dual Camera Active: Front + Back recording simultaneously!")
                        } else if (!supportsConcurrent) {
                            AgentLogBus.log("Device hardware allows 1 active camera -> Back camera continues recording.")
                        }
                    }
                }, 400L)
            }

            if (startedLabels.isEmpty() && frontId == null) {
                stopAllInternal(context)
                return false to "Hidden camera start kora jayni."
            }

            val statusTag = if (supportsConcurrent || (backId != null && frontId != null)) "REC DUAL CAM" else "REC VIDEO"
            AgentLogBus.updateRecordingState(statusTag)
            AgentLogBus.log("Hidden Video REC started ($statusTag) -> $stamp")
            return true to "Hidden video recording started"
        }
    }

    @SuppressLint("MissingPermission")
    private fun launchHeadlessCamera(
        context: Context,
        cm: CameraManager,
        cameraId: String,
        label: String,
        fileName: String,
        withAudio: Boolean,
        handler: Handler
    ): Boolean {
        val output = createOutputTarget(context, fileName, "video/mp4", isVideo = true) ?: return false
        val rec = createMediaRecorder(context)
        val holder = CameraSessionHolder(label, cameraId, rec, output)

        return try {
            val chars = cm.getCameraCharacteristics(cameraId)
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(MediaRecorder::class.java).orEmpty()
            val chosenSize = pickVideoSize(sizes)

            if (withAudio) {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (withAudio) {
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioEncodingBitRate(96000)
                rec.setAudioSamplingRate(44100)
            }
            rec.setVideoSize(chosenSize.width, chosenSize.height)
            rec.setVideoFrameRate(24)
            rec.setVideoEncodingBitRate(3_000_000)
            rec.setOrientationHint(sensorOrientation)
            rec.setMaxDuration(45 * 60 * 1000) // 45 min cap

            if (output.pfd != null) {
                rec.setOutputFile(output.pfd.fileDescriptor)
            } else if (output.legacyFile != null) {
                rec.setOutputFile(output.legacyFile.absolutePath)
            } else {
                throw IllegalStateException("No valid output target")
            }

            rec.prepare()
            val surface = rec.surface
            activeCamHolders.add(holder)

            cm.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    synchronized(lock) {
                        if (currentMode != StealthMode.DUAL_VIDEO) {
                            try { camera.close() } catch (_: Exception) {}
                            return
                        }
                        holder.cameraDevice = camera
                        try {
                            val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                addTarget(surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            }
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                listOf(surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        synchronized(lock) {
                                            if (currentMode != StealthMode.DUAL_VIDEO) {
                                                try { session.close() } catch (_: Exception) {}
                                                return
                                            }
                                            holder.captureSession = session
                                            try {
                                                session.setRepeatingRequest(reqBuilder.build(), null, handler)
                                                holder.recorder?.start()
                                                AgentLogBus.log("$label Camera recording -> ${output.displayName}")
                                            } catch (e: Exception) {
                                                AgentLogBus.log("$label Camera start fail: ${e.message}")
                                                releaseSingleHolder(context, holder, failed = true)
                                            }
                                        }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        AgentLogBus.log("$label Camera configure failed")
                                        synchronized(lock) { releaseSingleHolder(context, holder, failed = true) }
                                    }
                                },
                                handler
                            )
                        } catch (e: Exception) {
                            AgentLogBus.log("$label Camera session err: ${e.message}")
                            releaseSingleHolder(context, holder, failed = true)
                        }
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    synchronized(lock) { releaseSingleHolder(context, holder, failed = false) }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    AgentLogBus.log("$label Camera hardware limit (code=$error)")
                    synchronized(lock) { releaseSingleHolder(context, holder, failed = true) }
                }
            }, handler)
            true
        } catch (e: Exception) {
            AgentLogBus.log("$label Camera init skipped: ${e.message}")
            try { rec.release() } catch (_: Exception) {}
            cleanupFailedOutput(context, output)
            activeCamHolders.remove(holder)
            false
        }
    }

    private fun pickVideoSize(sizes: Array<Size>): Size {
        // Choose crisp 720p (1280x720) or closest smaller 16:9 / 4:3 so dual ISP recording stays silky smooth
        val preferred = sizes.filter { it.width <= 1280 && it.height <= 720 && it.width >= 640 }
            .sortedByDescending { it.width * it.height }
        return preferred.firstOrNull() ?: sizes.minByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    /** Stops any active silent Audio or Dual-Camera Video recording and finalizes all saved files cleanly. */
    fun stopAll(context: Context): String {
        synchronized(lock) {
            return stopAllInternal(context)
        }
    }

    private fun stopAllInternal(context: Context): String {
        val prevMode = currentMode
        currentMode = StealthMode.NONE
        val savedNames = mutableListOf<String>()

        // 1. Stop Audio Recorder
        audioRecorder?.let { rec ->
            try { rec.stop() } catch (_: Exception) {}
            try { rec.reset() } catch (_: Exception) {}
            try { rec.release() } catch (_: Exception) {}
        }
        audioRecorder = null
        audioOutput?.let { out ->
            finalizeOutput(context, out)
            savedNames.add(out.displayName)
        }
        audioOutput = null

        // 2. Stop All Camera Video Recorders
        val holdersCopy = activeCamHolders.toList()
        activeCamHolders.clear()
        for (h in holdersCopy) {
            h.output?.let { savedNames.add(it.displayName) }
            releaseSingleHolder(context, h, failed = false)
        }

        try {
            camThread?.quitSafely()
        } catch (_: Exception) {}
        camThread = null
        camHandler = null

        AgentLogBus.updateRecordingState("")

        return if (prevMode == StealthMode.NONE) {
            "Kono recording chalu nei."
        } else {
            val summary = savedNames.distinct().joinToString(", ")
            AgentLogBus.log("Recording SAVED -> $summary")
            "Recording save hoye geche: $summary"
        }
    }

    private fun releaseSingleHolder(context: Context, h: CameraSessionHolder, failed: Boolean) {
        try { h.captureSession?.stopRepeating() } catch (_: Exception) {}
        try { h.captureSession?.close() } catch (_: Exception) {}
        h.captureSession = null

        try { h.cameraDevice?.close() } catch (_: Exception) {}
        h.cameraDevice = null

        h.recorder?.let { rec ->
            if (!failed) {
                try { rec.stop() } catch (_: Exception) {}
            }
            try { rec.reset() } catch (_: Exception) {}
            try { rec.release() } catch (_: Exception) {}
        }
        h.recorder = null

        h.output?.let { out ->
            if (failed) cleanupFailedOutput(context, out)
            else finalizeOutput(context, out)
        }
        h.output = null
        activeCamHolders.remove(h)
    }

    private fun createMediaRecorder(context: Context): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
    }

    /**
     * Creates a writable output descriptor either in:
     * 1. User's custom chosen folder (via Android Storage Access Framework — works for ANY folder including Music!)
     * 2. Default: Music/RahatAI for audio, Movies/RahatAI for video (Android 10+ MediaStore, or direct File on Android 9).
     */
    private fun createOutputTarget(
        context: Context,
        fileName: String,
        mimeType: String,
        isVideo: Boolean
    ): OutputTarget? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val customUriStr = prefs.getString(KEY_FOLDER_URI, null)

        // Option 1: User-Selected Custom Folder (SAF)
        if (!customUriStr.isNullOrBlank()) {
            try {
                val treeUri = Uri.parse(customUriStr)
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                val docUri = DocumentsContract.createDocument(context.contentResolver, parentUri, mimeType, fileName)
                if (docUri != null) {
                    val pfd = context.contentResolver.openFileDescriptor(docUri, "w")
                    if (pfd != null) {
                        return OutputTarget(docUri, pfd, null, fileName, isMediaStorePending = false)
                    }
                }
            } catch (e: Exception) {
                AgentLogBus.log("Custom folder fallback -> Default (${e.message})")
            }
        }

        // Option 2: Default MediaStore (Android 10+ / API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val collection = if (isVideo) {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }
                val relDir = if (isVideo) {
                    Environment.DIRECTORY_MOVIES + "/RahatAI"
                } else {
                    Environment.DIRECTORY_MUSIC + "/RahatAI"
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(collection, values) ?: return null
                val pfd = context.contentResolver.openFileDescriptor(uri, "w") ?: return null
                OutputTarget(uri, pfd, null, "$relDir/$fileName", isMediaStorePending = true)
            } catch (e: Exception) {
                AgentLogBus.log("MediaStore err: ${e.message}")
                null
            }
        }

        // Option 3: Legacy Direct File (Android 9 / API 28)
        return try {
            val base = Environment.getExternalStoragePublicDirectory(
                if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
            )
            val dir = File(base, "RahatAI").apply { if (!exists()) mkdirs() }
            val file = File(dir, fileName)
            OutputTarget(null, null, file, file.absolutePath, isMediaStorePending = false)
        } catch (_: Exception) {
            null
        }
    }

    private fun finalizeOutput(context: Context, out: OutputTarget) {
        try { out.pfd?.close() } catch (_: Exception) {}
        if (out.isMediaStorePending && out.uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(out.uri, done, null, null)
            } catch (_: Exception) {}
        }
    }

    private fun cleanupFailedOutput(context: Context, out: OutputTarget) {
        try { out.pfd?.close() } catch (_: Exception) {}
        if (out.uri != null) {
            try { context.contentResolver.delete(out.uri, null, null) } catch (_: Exception) {}
        }
        out.legacyFile?.let { f -> try { if (f.exists()) f.delete() } catch (_: Exception) {} }
    }
}
