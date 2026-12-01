package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.auth.GoogleAuthHelper
import com.example.data.SmsFirestoreRepository
import com.example.databinding.ActivityMainBinding
import com.example.model.LastCapturedSms
import com.example.model.ListeningStatus
import com.example.model.SmsMessage
import com.example.model.SyncState
import com.example.model.UiState
import com.example.service.SmsListeningService
import com.example.sms.AppSignatureHelper
import com.example.ui.SmsHistoryAdapter
import com.example.ui.SmsMirrorViewModel
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Main screen for SMS Mirror using ViewBinding.
 * Gates Firestore access behind Google Sign-In, controls SmsListeningService,
 * displays the SMS Retriever 11-char app hash helper, and streams recent synced SMS history.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var credentialManager: CredentialManager
    private lateinit var historyAdapter: SmsHistoryAdapter

    private var activeUserId: String? = null
    private var viewModel: SmsMirrorViewModel? = null
    private var stateCollectorJob: Job? = null
    private var latestHistoryItem: SmsMessage? = null
    private var latestSessionSms: LastCapturedSms? = null
    private var isHelperExpanded = false

    private val authListener = FirebaseAuth.AuthStateListener { auth ->
        onAuthStateChanged(auth.currentUser)
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (!isGranted) {
                showSnackbar(getString(R.string.permission_notifications_denied))
            }
            SmsListeningService.startService(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        credentialManager = CredentialManager.create(this)
        setupInsets()
        setupRecyclerView()
        setupListeners()
        populateAppHashHelper()

        Firebase.auth.addAuthStateListener(authListener)
        onAuthStateChanged(Firebase.auth.currentUser)

        if (Firebase.auth.currentUser == null) {
            GoogleAuthHelper.attemptAutoSignIn(
                context = this,
                credentialManager = credentialManager,
                scope = lifecycleScope,
                onAuthSuccess = { onAuthStateChanged(Firebase.auth.currentUser) },
                onUnauthenticated = { /* Interactive Sign-In card stays visible */ }
            )
        }
    }

    override fun onDestroy() {
        Firebase.auth.removeAuthStateListener(authListener)
        stateCollectorJob?.cancel()
        super.onDestroy()
    }

    private fun setupInsets() {
        val basePaddingTop = resources.getDimensionPixelSize(R.dimen.padding_16)
        val basePaddingBottom = resources.getDimensionPixelSize(R.dimen.padding_32)
        val basePaddingHorizontal = resources.getDimensionPixelSize(R.dimen.padding_16)

        ViewCompat.setOnApplyWindowInsetsListener(binding.contentWrapper) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = basePaddingHorizontal + insets.left,
                top = basePaddingTop + insets.top,
                right = basePaddingHorizontal + insets.right,
                bottom = basePaddingBottom + insets.bottom
            )
            windowInsets
        }
    }

    private fun setupRecyclerView() {
        historyAdapter = SmsHistoryAdapter()
        binding.rvHistory.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = historyAdapter
        }
    }

    private fun setupListeners() {
        binding.btnGoogleSignIn.setOnClickListener {
            setSignInLoading(true)
            binding.tvAuthError.isVisible = false
            GoogleAuthHelper.onGoogleSignInClicked(
                activity = this,
                credentialManager = credentialManager,
                scope = lifecycleScope,
                onAuthSuccess = {
                    setSignInLoading(false)
                    onAuthStateChanged(Firebase.auth.currentUser)
                },
                onAuthError = { message ->
                    setSignInLoading(false)
                    binding.tvAuthError.text = message
                    binding.tvAuthError.isVisible = true
                },
                onAuthCancelled = {
                    setSignInLoading(false)
                }
            )
        }

        binding.btnSignOut.setOnClickListener {
            SmsListeningService.stopService(this)
            stateCollectorJob?.cancel()
            activeUserId = null
            viewModel = null
            viewModelStore.clear()
            GoogleAuthHelper.signOut(credentialManager, lifecycleScope) {
                runOnUiThread { onAuthStateChanged(null) }
            }
        }

        binding.btnStartListening.setOnClickListener {
            requestNotificationPermissionAndStartService()
        }

        binding.btnStopListening.setOnClickListener {
            SmsListeningService.stopService(this)
        }

        binding.layoutHelperHeader.setOnClickListener {
            isHelperExpanded = !isHelperExpanded
            binding.layoutHelperContent.isVisible = isHelperExpanded
            binding.ivHelperChevron.animate()
                .rotation(if (isHelperExpanded) 180f else 0f)
                .setDuration(200L)
                .start()
        }

        binding.btnCopyHash.setOnClickListener {
            val hash = binding.tvAppHash.text?.toString().orEmpty()
            if (hash.isNotBlank() && hash != getString(R.string.helper_hash_unavailable)) {
                copyToClipboard("SMS Retriever Hash", hash)
                showSnackbar(getString(R.string.helper_hash_copied))
            }
        }

        binding.btnCopyUid.setOnClickListener {
            val uid = binding.tvFirebaseUid.text?.toString().orEmpty()
            if (uid.isNotBlank()) {
                copyToClipboard("Firebase User UID", uid)
                showSnackbar(getString(R.string.helper_uid_copied))
            }
        }
    }

    private fun populateAppHashHelper() {
        val primaryHash = AppSignatureHelper.getPrimaryAppSignature(this)
        if (!primaryHash.isNullOrBlank()) {
            binding.tvAppHash.text = primaryHash
            binding.tvSmsFormatExample.text =
                getString(R.string.helper_sms_format_example, primaryHash)
        } else {
            binding.tvAppHash.text = getString(R.string.helper_hash_unavailable)
            binding.tvSmsFormatExample.text =
                getString(R.string.helper_sms_format_example, "<11-char-hash>")
        }
    }

    private fun setSignInLoading(loading: Boolean) {
        binding.btnGoogleSignIn.isEnabled = !loading
        binding.btnGoogleSignIn.text = getString(
            if (loading) R.string.auth_signing_in else R.string.auth_sign_in_google
        )
        binding.progressSignIn.isVisible = loading
    }

    private fun onAuthStateChanged(user: FirebaseUser?) {
        if (user == null) {
            stateCollectorJob?.cancel()
            activeUserId = null
            viewModel = null
            latestHistoryItem = null
            latestSessionSms = null
            binding.authContainer.isVisible = true
            binding.dashboardContainer.isVisible = false
            binding.btnSignOut.isVisible = false
            return
        }

        binding.authContainer.isVisible = false
        binding.dashboardContainer.isVisible = true
        binding.btnSignOut.isVisible = true

        val accountLabel = user.email?.takeIf { it.isNotBlank() } ?: user.uid
        binding.tvSignedInUser.text = getString(R.string.auth_signed_in_as, accountLabel)
        binding.tvFirebaseUid.text = user.uid

        if (activeUserId != user.uid) {
            activeUserId = user.uid
            viewModelStore.clear()
            val db = FirebaseFirestore.getInstance(getString(R.string.firestore_database_id))
            val factory = SmsMirrorViewModel.Factory(SmsFirestoreRepository(db), user.uid)
            val scopedVm = ViewModelProvider(viewModelStore, factory)[
                "sms_mirror_${user.uid}",
                SmsMirrorViewModel::class.java
            ]
            viewModel = scopedVm
            observeViewModel(scopedVm)
        }
    }

    private fun observeViewModel(vm: SmsMirrorViewModel) {
        stateCollectorJob?.cancel()
        stateCollectorJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    vm.serviceStatus.collect { status -> renderServiceStatus(status) }
                }
                launch {
                    vm.lastCapturedSms.collect { captured ->
                        latestSessionSms = captured
                        renderLastMessage()
                    }
                }
                launch {
                    vm.historyState.collect { state -> renderHistoryState(state) }
                }
            }
        }
    }

    private fun renderServiceStatus(status: ListeningStatus) {
        when (status) {
            is ListeningStatus.Listening -> {
                binding.tvStatusLabel.text = getString(R.string.status_listening)
                binding.tvStatusLabel.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_status_listening_fg)
                )
                binding.cardStatusPill.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.sms_status_listening_bg)
                )
                binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.sms_status_listening_dot)
                )
                binding.tvStatusDetail.text =
                    getString(R.string.status_detail_listening, status.cycleCount)
                binding.btnStartListening.isEnabled = false
                binding.btnStopListening.isEnabled = true
            }
            ListeningStatus.Stopped -> {
                binding.tvStatusLabel.text = getString(R.string.status_stopped)
                binding.tvStatusLabel.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_status_stopped_fg)
                )
                binding.cardStatusPill.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.sms_status_stopped_bg)
                )
                binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.sms_status_stopped_dot)
                )
                binding.tvStatusDetail.text = getString(R.string.status_detail_stopped)
                binding.btnStartListening.isEnabled = true
                binding.btnStopListening.isEnabled = false
            }
            is ListeningStatus.Error -> {
                binding.tvStatusLabel.text = getString(R.string.status_error)
                binding.tvStatusLabel.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_status_error_fg)
                )
                binding.cardStatusPill.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.sms_status_error_bg)
                )
                binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.sms_status_error_dot)
                )
                binding.tvStatusDetail.text =
                    getString(R.string.status_detail_error, status.reason)
                binding.btnStartListening.isEnabled = true
                binding.btnStopListening.isEnabled = true
            }
        }
    }

    private fun renderHistoryState(state: UiState<List<SmsMessage>>) {
        when (state) {
            UiState.Loading -> {
                binding.progressHistory.isVisible = true
                binding.tvHistoryError.isVisible = false
                binding.layoutHistoryEmpty.isVisible = false
            }
            is UiState.Success -> {
                binding.progressHistory.isVisible = false
                binding.tvHistoryError.isVisible = false
                val items = state.data
                binding.tvHistoryCount.text = items.size.toString()
                historyAdapter.submitList(items)
                binding.layoutHistoryEmpty.isVisible = items.isEmpty()
                binding.rvHistory.isVisible = items.isNotEmpty()
                latestHistoryItem = items.firstOrNull()
                renderLastMessage()
            }
            is UiState.Error -> {
                binding.progressHistory.isVisible = false
                binding.tvHistoryError.text = getString(R.string.history_error, state.message)
                binding.tvHistoryError.isVisible = true
            }
        }
    }

    private fun renderLastMessage() {
        val sessionMsg = latestSessionSms
        val firestoreMsg = latestHistoryItem

        when {
            sessionMsg != null -> {
                binding.tvLastMessageBody.text = sessionMsg.message
                binding.tvLastMessageBody.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_text_primary)
                )
                binding.layoutLastMessageMeta.isVisible = true
                binding.tvLastMessageTime.text =
                    getString(R.string.last_message_received_at, sessionMsg.receivedAt)
                when (val sync = sessionMsg.syncState) {
                    SyncState.Syncing -> {
                        binding.tvLastSyncBadge.text = getString(R.string.sync_badge_syncing)
                        binding.tvLastSyncBadge.setTextColor(
                            ContextCompat.getColor(this, R.color.sms_primary)
                        )
                    }
                    SyncState.Synced -> {
                        binding.tvLastSyncBadge.text = getString(R.string.sync_badge_synced)
                        binding.tvLastSyncBadge.setTextColor(
                            ContextCompat.getColor(this, R.color.sms_status_listening_fg)
                        )
                    }
                    is SyncState.Failed -> {
                        binding.tvLastSyncBadge.text =
                            getString(R.string.sync_badge_failed, sync.reason)
                        binding.tvLastSyncBadge.setTextColor(
                            ContextCompat.getColor(this, R.color.sms_status_error_fg)
                        )
                    }
                }
            }
            firestoreMsg != null -> {
                binding.tvLastMessageBody.text = firestoreMsg.message
                binding.tvLastMessageBody.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_text_primary)
                )
                binding.layoutLastMessageMeta.isVisible = true
                binding.tvLastMessageTime.text =
                    getString(R.string.last_message_received_at, firestoreMsg.receivedAt)
                binding.tvLastSyncBadge.text = getString(R.string.sync_badge_synced)
                binding.tvLastSyncBadge.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_status_listening_fg)
                )
            }
            else -> {
                binding.tvLastMessageBody.text = getString(R.string.last_message_empty)
                binding.tvLastMessageBody.setTextColor(
                    ContextCompat.getColor(this, R.color.sms_text_secondary)
                )
                binding.layoutLastMessageMeta.visibility = View.GONE
            }
        }
    }

    private fun requestNotificationPermissionAndStartService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permissionState = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            )
            if (permissionState != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        SmsListeningService.startService(this)
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun showSnackbar(message: String) {
        Snackbar.make(binding.rootCoordinator, message, Snackbar.LENGTH_SHORT).show()
    }
}
