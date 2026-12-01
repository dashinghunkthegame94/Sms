package com.example.data

import android.content.Context
import com.example.R
import com.example.model.SmsMessage
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/**
 * Repository managing Firestore persistence for the "sms_messages" collection.
 * Always initializes FirebaseFirestore using R.string.firestore_database_id.
 */
class SmsFirestoreRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google before syncing SMS messages.")
    }

    /**
     * Observes mirrored SMS messages scoped strictly to the signed-in userId.
     * Sorted descending locally to avoid requiring composite Firestore indexes.
     */
    fun observeSmsMessages(userId: String): Flow<List<SmsMessage>> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank" }
        emitAll(
            db.collection(COLLECTION_SMS_MESSAGES)
                .whereEqualTo(FIELD_USER_ID, userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        SmsMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.timestamp ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) {
                        throw error
                    }
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(
                            exceptionToLog,
                            OperationType.LIST,
                            COLLECTION_SMS_MESSAGES
                        )
                    }
                    throw error
                }
        )
    }

    /**
     * Writes a captured SMS message to the "sms_messages" collection with a server timestamp.
     */
    suspend fun saveSmsMessage(messageText: String, receivedAt: String): Result<String> {
        var docPath = COLLECTION_SMS_MESSAGES
        return try {
            val uid = requireUserId()
            val sanitizedMessage = messageText.trim().take(MAX_MESSAGE_LENGTH)
            val sanitizedReceivedAt = receivedAt.trim().take(MAX_RECEIVED_AT_LENGTH)
            require(sanitizedMessage.isNotEmpty()) { "SMS message body cannot be empty" }
            require(sanitizedReceivedAt.isNotEmpty()) { "receivedAt timestamp cannot be empty" }

            val docRef = db.collection(COLLECTION_SMS_MESSAGES).document()
            docPath = docRef.path

            val payload = mapOf(
                FIELD_USER_ID to uid,
                FIELD_MESSAGE to sanitizedMessage,
                FIELD_TIMESTAMP to FieldValue.serverTimestamp(),
                FIELD_RECEIVED_AT to sanitizedReceivedAt
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    companion object {
        const val COLLECTION_SMS_MESSAGES = "sms_messages"
        private const val FIELD_USER_ID = "userId"
        private const val FIELD_MESSAGE = "message"
        private const val FIELD_TIMESTAMP = "timestamp"
        private const val FIELD_RECEIVED_AT = "receivedAt"
        private const val MAX_MESSAGE_LENGTH = 5000
        private const val MAX_RECEIVED_AT_LENGTH = 100
    }
}
