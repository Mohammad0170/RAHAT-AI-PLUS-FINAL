package com.rahatai.plus

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object AgentLogBus {
    private val _logs = MutableStateFlow("> Rahat AI+ Cyber Core v7.0 ready.")
    val logs: StateFlow<String> = _logs

    private val _status = MutableStateFlow("Rahat AI+ Online")
    val status: StateFlow<String> = _status

    private val _orbState = MutableStateFlow(OrbState.IDLE)
    val orbState: StateFlow<OrbState> = _orbState

    private val _rms = MutableStateFlow(0f)
    val rms: StateFlow<Float> = _rms

    private val _recordingState = MutableStateFlow("")
    val recordingState: StateFlow<String> = _recordingState

    private val _memoryPreview = MutableStateFlow("")
    val memoryPreview: StateFlow<String> = _memoryPreview

    private val lines = ArrayDeque<String>()

    fun log(message: String) {
        synchronized(lines) {
            if (lines.size >= 40) lines.removeFirst()
            lines.addLast("> $message")
            _logs.value = lines.joinToString("\n")
        }
    }

    fun updateStatus(text: String) {
        _status.value = text
    }

    fun updateOrbState(state: OrbState) {
        _orbState.value = state
    }

    fun updateRms(level: Float) {
        _rms.value = level.coerceIn(0f, 1f)
    }

    fun updateRecordingState(state: String) {
        _recordingState.value = state
    }

    fun updateMemoryPreview(text: String) {
        _memoryPreview.value = text
    }
}
