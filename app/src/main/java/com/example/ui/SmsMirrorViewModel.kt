package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.SmsFirestoreRepository
import com.example.model.LastCapturedSms
import com.example.model.ListeningStatus
import com.example.model.SmsMessage
import com.example.model.UiState
import com.example.service.SmsServiceStateBus
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * ViewModel scoped to a single authenticated userId.
 * Observes real-time mirrored SMS history from Firestore alongside live Foreground Service state.
 */
class SmsMirrorViewModel(
    repository: SmsFirestoreRepository,
    currentUserId: String
) : ViewModel() {

    val serviceStatus: StateFlow<ListeningStatus> = SmsServiceStateBus.status
    val lastCapturedSms: StateFlow<LastCapturedSms?> = SmsServiceStateBus.lastMessage

    val historyState: StateFlow<UiState<List<SmsMessage>>> =
        repository.observeSmsMessages(currentUserId)
            .map<List<SmsMessage>, UiState<List<SmsMessage>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) {
                    throw error
                }
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing sms_messages", rootError)
                emit(UiState.Error(rootError.message ?: "Failed to load mirrored SMS history"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    class Factory(
        private val repository: SmsFirestoreRepository,
        private val currentUserId: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(SmsMirrorViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return SmsMirrorViewModel(repository, currentUserId) as T
        }
    }

    private companion object {
        const val TAG = "SmsMirrorVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
