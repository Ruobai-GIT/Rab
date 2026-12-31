package dev.m0browser

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import dev.m0browser.browser.BrowserHost
import dev.m0browser.browser.VaultAuthentication
import dev.m0browser.browser.core.BrowserBridge
import dev.m0browser.browser.download.DownloadService
import dev.m0browser.ui.SafariBrowser

private const val PENDING_VIEW_URLS = "pending_view_urls"
private const val EXTERNAL_LAUNCH = "external_launch"

class MainActivity : ComponentActivity() {
    private lateinit var webContainer: FrameLayout
    private lateinit var host: BrowserHost
    private lateinit var viewModel: BrowserViewModel
    private var pendingFileRequestId: Long? = null
    private var privatePreviewVisible = false
    private var externalLaunch by mutableStateOf(false)
    private val pendingViewUrls = ArrayDeque<String>()
    private val passwordAuthentication = VaultAuthentication()
    private var legacyPasswordRequest: VaultAuthentication.Request? = null
    private val passwordLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = legacyPasswordRequest ?: return@registerForActivityResult
        legacyPasswordRequest = null
        passwordAuthentication.complete(request, result.resultCode == Activity.RESULT_OK)
    }

    internal fun authenticatePasswords(callback: (Boolean) -> Unit) {
        if (legacyPasswordRequest != null || lifecycle.currentState != Lifecycle.State.RESUMED || isFinishing || isDestroyed) {
            callback(false)
            return
        }
        val request = passwordAuthentication.start(callback) ?: return callback(false)
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                // The existing AES key only accepts device credentials. A legacy confirmation
                // intent can return RESULT_OK after a biometric that cannot authorize this key.
                val prompt = BiometricPrompt.Builder(this)
                    .setTitle("解锁 Rab 密码库")
                    .setSubtitle("使用系统锁屏 PIN、图案或密码验证身份")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                prompt.authenticate(request.cancellation, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        passwordAuthentication.complete(request,
                            result.authenticationType == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        passwordAuthentication.complete(request, false)
                    }
                })
            } else {
                // API 29 has no device-credential-only BiometricPrompt flag.
                @Suppress("DEPRECATION")
                val intent = getSystemService(android.app.KeyguardManager::class.java)
                    ?.createConfirmDeviceCredentialIntent("解锁 Rab 密码库", "使用系统锁屏密码验证身份")
                    ?: return passwordAuthentication.complete(request, false)
                legacyPasswordRequest = request
                passwordLauncher.launch(intent)
            }
        } catch (_: RuntimeException) {
            if (legacyPasswordRequest === request) legacyPasswordRequest = null
            passwordAuthentication.complete(request, false)
        }
    }

    internal fun refreshPasswordProtection() {
        if (::host.isInitialized) updateSecureWindowFlag(host.currentSnapshot())
    }

    internal fun cancelPasswordAuthentication() {
        passwordAuthentication.cancel()
    }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val reqId = pendingFileRequestId
        pendingFileRequestId = null
        if (reqId != null && ::host.isInitialized) {
            val uris = mutableListOf<String>()
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uris.add(it.toString()) }
                val clip = result.data?.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        uris.add(clip.getItemAt(i).uri.toString())
                    }
                }
            }
            host.deliverFileChooserResult(reqId, if (result.resultCode == Activity.RESULT_OK) uris else null)
        }
    }

    fun launchFileChooserForHost(requestId: Long, intent: Intent) {
        runOnUiThread {
            try {
                pendingFileRequestId = requestId
                filePickerLauncher.launch(intent)
            } catch (e: ActivityNotFoundException) {
                pendingFileRequestId = null
                host.deliverFileChooserResult(requestId, null)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (savedInstanceState != null && Build.VERSION.SDK_INT >= 35) {
            // A relaunch can reuse the old view root with a new window's default inset listener.
            // Clear it before decor installation, after which Android 15 enforces edge-to-edge
            // and ignores setDecorFitsSystemWindows. Compose owns the safe areas below.
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        window.isNavigationBarContrastEnforced = false
        (application as M0Application).pendingActivity = this
        viewModel = ViewModelProvider(this)[BrowserViewModel::class.java]
        receiveIntent(intent, savedInstanceState?.getStringArrayList(PENDING_VIEW_URLS))
        if (savedInstanceState?.getBoolean(EXTERNAL_LAUNCH) == true) externalLaunch = true

        webContainer = FrameLayout(this).apply {
            id = android.view.View.generateViewId()
        }
        initializeHost()
        setContent {
            val state by viewModel.uiState.collectAsState()
            SafariBrowser(state, viewModel, webContainer, externalLaunch) { visible ->
                privatePreviewVisible = visible
                updateSecureWindowFlag(host.currentSnapshot())
            }
        }
    }

    private var placeholderBridgeRef: BrowserBridge? = null
    @Volatile
    private var destroyedForHost: Boolean = false

    @Volatile
    private var realBridgeReady = false

    @JvmName("hostForTest")
    fun hostForTest(): BrowserHost = host

    @JvmName("isRealBridgeReadyForTest")
    fun isRealBridgeReadyForTest(): Boolean = realBridgeReady

    @JvmName("setProfileControllerForTest")
    fun setProfileControllerForTest(pc: dev.m0browser.browser.ProfileController) {
        runOnUiThread {
            (application as M0Application).profileControllerOverride = pc
            rebuildHostWithBridge(pc)
        }
    }

    private fun initializeHost() {
        val app = application as M0Application
        app.getBrowserBridge(onReady = { realBridge ->
            if (destroyedForHost || isFinishing || isDestroyed) return@getBrowserBridge
            switchHost(realBridge, app.ensureProfileController(), clearWebContainer = true)
        }, onError = { err ->
            if (!destroyedForHost && !isFinishing && !isDestroyed) {
                toastBridgeError(err)
            }
        })
        // Only the Activity needs a placeholder while SQLite opens. Never route input to it.
        if (!::host.isInitialized) {
            val temporary = BrowserBridge.createInMemory()
            placeholderBridgeRef = temporary
            host = BrowserHost(this, temporary, app.ensureProfileController(), webContainer)
            host.attachActivity(this)
        }
    }

    private fun switchHost(
        realBridge: BrowserBridge,
        pc: dev.m0browser.browser.ProfileController,
        clearWebContainer: Boolean,
        force: Boolean = false,
    ) {
        if (destroyedForHost || isFinishing || isDestroyed) return
        if (realBridgeReady && !force) return
        if (clearWebContainer) {
            webContainer.removeAllViews()
        }
        if (::host.isInitialized) runCatching { host.releaseAll() }
        placeholderBridgeRef?.let { pb -> runCatching { pb.close() } }
        placeholderBridgeRef = null

        val realHost = BrowserHost(this, realBridge, pc, webContainer)
        realHost.attachActivity(this)
        realHost.addListener(object : BrowserHost.Listener {
            override fun onStateChanged(
                snapshot: dev.m0browser.browser.core.BrowserSnapshotDto,
                statusMessage: String?,
            ) {
                runOnUiThread { updateSecureWindowFlag(snapshot) }
            }
        })
        host = realHost

        // Restore selected tab (or open a normal tab) on the new host so the screen is never blank.
        val snap = realBridge.snapshot()
        when {
            snap.selectedTabId != null -> runCatching { realHost.selectTab(snap.selectedTabId!!) }
            snap.tabs.firstOrNull { it.mode == 0u } != null ->
                runCatching { realHost.selectTab(snap.tabs.first { it.mode == 0u }.tabId) }
            else -> runCatching { realHost.openTab(0, selectNew = true) }
        }
        if (realBridge.snapshot().selectedTabId == null) {
            runCatching { realHost.openTab(0, selectNew = true) }
        }
        viewModel.attachHost(realHost)
        realBridgeReady = true
        openPendingUrls()
    }

    private fun rebuildHostWithBridge(pc: dev.m0browser.browser.ProfileController) {
        (application as M0Application).getBrowserBridge(onReady = { realBridge ->
            if (destroyedForHost || isFinishing || isDestroyed) return@getBrowserBridge
            switchHost(realBridge, pc, clearWebContainer = true, force = true)
        }, onError = { err ->
            if (!destroyedForHost && !isFinishing && !isDestroyed) toastBridgeError(err)
        })
    }

    private fun receiveIntent(incoming: Intent, restoredUrls: List<String>? = null) {
        val isView = incoming.action == Intent.ACTION_VIEW
        val isDownloads = incoming.action == DownloadService.SHOW_DOWNLOADS
        externalLaunch = isView || isDownloads
        setIntent(if (isView || isDownloads) Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN) else incoming)
        // The launch intent can be replayed on recreation. Even an empty queue means it
        // was consumed. The retained ViewModel already knows if Downloads is still open.
        if (restoredUrls != null) {
            pendingViewUrls.addAll(restoredUrls)
        } else if (isDownloads) {
            viewModel.openDownloads()
        } else if (isView) {
            incoming.dataString?.takeIf { it.isNotBlank() }?.let(pendingViewUrls::addLast)
        }
    }

    private fun openPendingUrls() {
        if (!realBridgeReady || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        while (pendingViewUrls.isNotEmpty()) {
            viewModel.openExternalUrl(pendingViewUrls.removeFirst())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(PENDING_VIEW_URLS, ArrayList(pendingViewUrls))
        outState.putBoolean(EXTERNAL_LAUNCH, externalLaunch)
        super.onSaveInstanceState(outState)
    }

    private fun toastBridgeError(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (::host.isInitialized) updateSecureWindowFlag(host.currentSnapshot())
    }

    private fun updateSecureWindowFlag(snapshot: dev.m0browser.browser.core.BrowserSnapshotDto) {
        val selectedPrivate = snapshot.tabs.any {
            it.tabId == snapshot.selectedTabId && it.mode == 1u
        }
        // Recheck multi-window split-screen visibility.
        val hasVisiblePrivateView = host.instancesSnapshot().values.any { inst ->
            !inst.destroyed && inst.mode == 1 && inst.webView.visibility == android.view.View.VISIBLE
        }
        if (selectedPrivate || hasVisiblePrivateView || privatePreviewVisible ||
            (::viewModel.isInitialized && viewModel.sensitivePasswords)) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveIntent(intent)
        openPendingUrls()
    }

    override fun onResume() {
        super.onResume()
        openPendingUrls()
        val snap = if (::host.isInitialized) host.currentSnapshot() else return
        updateSecureWindowFlag(snap)
    }

    override fun onPause() {
        val authenticating = passwordAuthentication.pause()
        if (::viewModel.isInitialized) viewModel.pausePasswords(authenticating)
        viewModel.dismissAppLink()
        if (::host.isInitialized) host.cancelWindowLink()
        if (::host.isInitialized) host.saveNormalTabsNow()
        super.onPause()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (!isFinishing && !isDestroyed) passwordAuthentication.resume()
    }

    override fun onDestroy() {
        cancelPasswordAuthentication()
        legacyPasswordRequest = null
        if (::viewModel.isInitialized) viewModel.lockVault()
        destroyedForHost = true
        if (::host.isInitialized) {
            val app = application as M0Application
            val pc = app.ensureProfileController()
            val realBridge = app.peekBrowserBridge()
            val attachedToRealBridge = realBridge != null && host.bridgeForLifecycleCheck() === realBridge
            if (isChangingConfigurations && attachedToRealBridge) {
                viewModel.retainInitialNavigation(host)
            }
            if (isFinishing && !isChangingConfigurations && attachedToRealBridge) {
                // User left the browser screen on the real bridge: close private sessions explicitly so they
                // never resurrect from the process-shared Rust core on next launch. Never close on a placeholder bridge.
                app.downloads.endAllPrivateSessions()
                runCatching { host.closeAllPrivateTabs() }
            }
            host.detachActivity(this)
            if (attachedToRealBridge) host.saveNormalTabsNow()
            // Release this Activity's WebViews on destroy (including rotation / config change),
            // otherwise they stay attached to the old Activity's container and keep renderer processes alive.
            // Rust unbindView checks viewId, so a newer Activity's bindings are never unbound by this.
            host.releaseAll()
            // Reconcile session openTabIds ONLY against the authoritative real Rust core bridge.
            // If the real bridge is not open yet, skip reconciliation rather than passing an empty set
            // that would wrongly close private sessions owned by the process.
            val survivingPrivate: Set<String>? = realBridge?.let { rb ->
                runCatching { rb.snapshot().tabs.filter { it.mode == 1u }.map { it.tabId }.toSet() }.getOrNull()
            }
            if (survivingPrivate != null) {
                runCatching { pc.reconcileWithOpenTabs(survivingPrivate) }
            }
        }
        placeholderBridgeRef?.let { pb -> runCatching { pb.close() } }
        placeholderBridgeRef = null
        if ((application as M0Application).pendingActivity === this) {
            (application as M0Application).pendingActivity = null
        }
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE && ::host.isInitialized) {
            viewModel.previews.clear()
            host.onTrimMemory()
        }
    }
}
