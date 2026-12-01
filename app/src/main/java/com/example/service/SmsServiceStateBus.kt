package com.example.service

import com.example.model.LastCapturedSms
import com.example.model.ListeningStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-scoped state bus bridging [SmsListeningService] and the UI layer.
 */
object SmsServiceStateBus {
    private val _status = MutableStateFlow<ListeningStatus>(ListeningStatus.Stopped)
    val status: StateFlow<ListeningStatus> = _status.asStateFlow()

    private val _lastMessage = MutableStateFlow<LastCapturedSms?>(null)
    val lastMessage: StateFlow<LastCapturedSms?> = _lastMessage.asStateFlow()

    fun updateStatus(newStatus: ListeningStatus) {
        _status.value = newStatus
    }

    fun updateLastMessage(capturedSms: LastCapturedSms?) {
        _lastMessage.value = capturedSms
    }
}
