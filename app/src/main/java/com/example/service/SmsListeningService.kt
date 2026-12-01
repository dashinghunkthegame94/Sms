package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.SmsFirestoreRepository
import com.example.model.LastCapturedSms
import com.example.model.ListeningStatus
import com.example.model.SyncState
import com.example.sms.SmsRetrieverHelper
import com.google.android.gms.auth.api.phone.SmsRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground Service that continuously listens for incoming SMS messages using
 * Google's SMS Retriever API (restarting every 4 minutes) and uploads each
 * captured SMS to Firebase Firestore ("sms_messages").
 */
class SmsListeningService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var retrieverLoopJob: Job? = null
    private var isReceiverRegistered = false
    private val cycleCounter = AtomicInteger(0)

    private lateinit var smsRetrieverHelper: SmsRetrieverHelper
    private lateinit var repository: SmsFirestoreRepository

    private val smsBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (val result = smsRetrieverHelper.extractSmsResult(intent)) {
                is SmsRetrieverHelper.SmsRetrieverResult.Success -> {
                    Log.d(TAG, "Captured SMS via SMS Retriever")
                    handleCapturedSms(result.message)
                    // Immediately re-arm the retriever and reset the 4-minute timer
                    restartRetrieverLoop()
                }
                SmsRetrieverHelper.SmsRetrieverResult.Timeout -> {
                    Log.d(TAG, "SMS Retriever timed out; restarting listener immediately")
                    restartRetrieverLoop()
                }
                is SmsRetrieverHelper.SmsRetrieverResult.Error -> {
                    Log.w(TAG, "SMS Retriever broadcast error: ${result.reason}")
                    SmsServiceStateBus.updateStatus(ListeningStatus.Error(result.reason))
                }
                SmsRetrieverHelper.SmsRetrieverResult.Ignored -> Unit
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        smsRetrieverHelper = SmsRetrieverHelper(applicationContext)
        repository = SmsFirestoreRepository(applicationContext)
        createNotificationChannel()
        registerSmsReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopListeningAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startForegroundWithNotification()
                restartRetrieverLoop()
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ (API 35+) dataSync foreground service runtime limit handler
        Log.w(TAG, "Foreground service timeout reached for fgsType=$fgsType")
        SmsServiceStateBus.updateStatus(
            ListeningStatus.Error("Background dataSync time limit reached. Tap Start Listening to resume.")
        )
        stopListeningAndSelf()
    }

    override fun onDestroy() {
        retrieverLoopJob?.cancel()
        unregisterSmsReceiver()
        serviceScope.cancel()
        if (SmsServiceStateBus.status.value is ListeningStatus.Listening) {
            SmsServiceStateBus.updateStatus(ListeningStatus.Stopped)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWithNotification() {
        val notification = buildNotification()
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, SmsListeningService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sms_24)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppPendingIntent)
            .addAction(
                R.drawable.ic_stop_24,
                getString(R.string.notification_action_stop),
                stopPendingIntent
            )
            .build()
    }

    private fun registerSmsReceiver() {
        if (isReceiverRegistered) return
        val filter = IntentFilter(SmsRetriever.SMS_RETRIEVED_ACTION)
        // RECEIVER_EXPORTED is required on Android 14+ because Google Play Services delivers
        // the broadcast externally; SmsRetriever.SEND_PERMISSION restricts senders to GMS.
        ContextCompat.registerReceiver(
            this,
            smsBroadcastReceiver,
            filter,
            SmsRetriever.SEND_PERMISSION,
            null,
            ContextCompat.RECEIVER_EXPORTED
        )
        isReceiverRegistered = true
    }

    private fun unregisterSmsReceiver() {
        if (!isReceiverRegistered) return
        try {
            unregisterReceiver(smsBroadcastReceiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Receiver already unregistered", e)
        } finally {
            isReceiverRegistered = false
        }
    }

    /**
     * Starts SMS Retriever immediately and restarts it every 4 minutes so listening
     * remains continuous before Play Services' 5-minute timeout expires.
     */
    private fun restartRetrieverLoop() {
        retrieverLoopJob?.cancel()
        retrieverLoopJob = serviceScope.launch {
            while (isActive) {
                val result = smsRetrieverHelper.startRetriever()
                if (result.isSuccess) {
                    val count = cycleCounter.incrementAndGet()
                    SmsServiceStateBus.updateStatus(ListeningStatus.Listening(count))
                } else {
                    val reason = result.exceptionOrNull()?.localizedMessage
                        ?: "Failed to start Google SMS Retriever"
                    SmsServiceStateBus.updateStatus(ListeningStatus.Error(reason))
                }
                delay(RESTART_INTERVAL_MS)
            }
        }
    }

    private fun handleCapturedSms(messageBody: String) {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.getDefault())
        val receivedAt = formatter.format(Date())

        SmsServiceStateBus.updateLastMessage(
            LastCapturedSms(
                message = messageBody,
                receivedAt = receivedAt,
                syncState = SyncState.Syncing
            )
        )

        serviceScope.launch(Dispatchers.IO) {
            val saveResult = repository.saveSmsMessage(
                messageText = messageBody,
                receivedAt = receivedAt
            )
            if (saveResult.isSuccess) {
                SmsServiceStateBus.updateLastMessage(
                    LastCapturedSms(
                        message = messageBody,
                        receivedAt = receivedAt,
                        syncState = SyncState.Synced
                    )
                )
            } else {
                val errorMsg = saveResult.exceptionOrNull()?.localizedMessage
                    ?: "Failed to write to Firestore"
                SmsServiceStateBus.updateLastMessage(
                    LastCapturedSms(
                        message = messageBody,
                        receivedAt = receivedAt,
                        syncState = SyncState.Failed(errorMsg)
                    )
                )
                SmsServiceStateBus.updateStatus(ListeningStatus.Error(errorMsg))
            }
        }
    }

    private fun stopListeningAndSelf() {
        retrieverLoopJob?.cancel()
        if (SmsServiceStateBus.status.value is ListeningStatus.Listening) {
            SmsServiceStateBus.updateStatus(ListeningStatus.Stopped)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        private const val TAG = "SmsListeningService"
        const val ACTION_START = "com.example.action.START_SMS_LISTENER"
        const val ACTION_STOP = "com.example.action.STOP_SMS_LISTENER"
        private const val NOTIFICATION_CHANNEL_ID = "sms_mirror_listener"
        private const val NOTIFICATION_ID = 1001

        // 4 minutes in milliseconds (proactively restarts before the 5-minute SMS Retriever timeout)
        private const val RESTART_INTERVAL_MS = 4 * 60 * 1000L

        fun startService(context: Context) {
            val intent = Intent(context, SmsListeningService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, SmsListeningService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
