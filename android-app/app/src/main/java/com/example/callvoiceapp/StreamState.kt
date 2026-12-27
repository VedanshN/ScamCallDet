package com.example.callvoiceapp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class StreamStatus { IDLE, LISTENING, SENDING, CONNECTED, ERROR }

data class StreamUiState(
    val status: StreamStatus = StreamStatus.IDLE,
    val detail: String = "",
    val detailIsError: Boolean = false,
    val transcript: List<String> = emptyList(),
    val reply: String = "",
) {
    val isRunning: Boolean
        get() = status != StreamStatus.IDLE && status != StreamStatus.ERROR

    val statusLabel: String
        get() = when (status) {
            StreamStatus.IDLE -> "Idle"
            StreamStatus.LISTENING -> "Listening"
            StreamStatus.SENDING -> "Sending"
            StreamStatus.CONNECTED -> "Connected"
            StreamStatus.ERROR -> "Error"
        }
}

/** Single shared state between the foreground service and the screen. */
object StreamState {
    private val _uiState = MutableStateFlow(StreamUiState())
    val uiState: StateFlow<StreamUiState> = _uiState.asStateFlow()

    /** Start a fresh session: clears the old transcript and reply. */
    fun begin() {
        _uiState.update {
            StreamUiState(status = StreamStatus.LISTENING, detail = "Starting microphone...")
        }
    }

    fun setStatus(status: StreamStatus, detail: String) {
        _uiState.update { it.copy(status = status, detail = detail, detailIsError = false) }
    }

    /** Update the status line text, keep the current status. For example "normal". */
    fun setDetail(detail: String) {
        _uiState.update { it.copy(detail = detail, detailIsError = false) }
    }

    /** Show a server error in the status line, keep listening. */
    fun setDetailError(detail: String) {
        _uiState.update { it.copy(detail = detail, detailIsError = true) }
    }

    fun addTranscript(line: String) {
        _uiState.update { it.copy(transcript = it.transcript + line) }
    }

    fun setReply(text: String) {
        _uiState.update { it.copy(reply = text) }
    }

    /** Fatal error: the session stopped. */
    fun setError(message: String) {
        _uiState.update { it.copy(status = StreamStatus.ERROR, detail = message, detailIsError = true) }
    }

    fun setIdle() {
        _uiState.update { it.copy(status = StreamStatus.IDLE, detail = "", detailIsError = false) }
    }
}
