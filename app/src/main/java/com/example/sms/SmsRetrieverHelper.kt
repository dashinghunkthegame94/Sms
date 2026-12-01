package com.example.sms

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.IntentCompat
import com.google.android.gms.auth.api.phone.SmsRetriever
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Helper class encapsulating the official Google SMS Retriever API.
 * Starts the 5-minute SMS listener task and parses incoming SMS_RETRIEVED_ACTION intents.
 */
class SmsRetrieverHelper(context: Context) {
    private val client = SmsRetriever.getClient(context.applicationContext)

    /**
     * Starts (or restarts) the Google Play Services SMS Retriever listener.
     */
    suspend fun startRetriever(): Result<Unit> {
        return try {
            client.startSmsRetriever().await()
            Log.d(TAG, "SMS Retriever started successfully")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SMS Retriever", e)
            Result.failure(e)
        }
    }

    /**
     * Parses a broadcast Intent from SmsRetriever.SMS_RETRIEVED_ACTION.
     */
    fun extractSmsResult(intent: Intent): SmsRetrieverResult {
        if (intent.action != SmsRetriever.SMS_RETRIEVED_ACTION) {
            return SmsRetrieverResult.Ignored
        }

        val status = IntentCompat.getParcelableExtra(
            intent,
            SmsRetriever.EXTRA_STATUS,
            Status::class.java
        ) ?: return SmsRetrieverResult.Error(
            CommonStatusCodes.ERROR,
            "Missing SMS Retriever status extra"
        )

        return when (status.statusCode) {
            CommonStatusCodes.SUCCESS -> {
                val message = intent.getStringExtra(SmsRetriever.EXTRA_SMS_MESSAGE)
                if (!message.isNullOrBlank()) {
                    SmsRetrieverResult.Success(message)
                } else {
                    SmsRetrieverResult.Error(
                        CommonStatusCodes.ERROR,
                        "SMS broadcast contained an empty message body"
                    )
                }
            }
            CommonStatusCodes.TIMEOUT -> SmsRetrieverResult.Timeout
            else -> SmsRetrieverResult.Error(
                status.statusCode,
                status.statusMessage ?: "SMS Retriever error (${status.statusCode})"
            )
        }
    }

    sealed interface SmsRetrieverResult {
        data class Success(val message: String) : SmsRetrieverResult
        data object Timeout : SmsRetrieverResult
        data object Ignored : SmsRetrieverResult
        data class Error(val statusCode: Int, val reason: String) : SmsRetrieverResult
    }

    private companion object {
        const val TAG = "SmsRetrieverHelper"
    }
}
