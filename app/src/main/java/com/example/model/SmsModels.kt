package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

/**
 * Firestore document model stored in the "sms_messages" collection.
 * Requires default values for Firestore's no-arg reflection deserialization.
 */
@Keep
@IgnoreExtraProperties
data class SmsMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val message: String = "",
    @ServerTimestamp val timestamp: Timestamp? = null,
    val receivedAt: String = ""
)

/**
 * Represents the live state of [com.example.service.SmsListeningService].
 */
sealed interface ListeningStatus {
    data object Stopped : ListeningStatus
    data class Listening(val cycleCount: Int = 1) : ListeningStatus
    data class Error(val reason: String) : ListeningStatus
}

/**
 * Tracks Firestore upload status for the most recently captured SMS in the current session.
 */
sealed interface SyncState {
    data object Syncing : SyncState
    data object Synced : SyncState
    data class Failed(val reason: String) : SyncState
}

data class LastCapturedSms(
    val message: String,
    val receivedAt: String,
    val syncState: SyncState
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
