package dev.m0browser.test

import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebResourceResponse
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.browser.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** Invoked only with an explicit fixture argument on the disposable API 35 CI emulator. */
@RunWith(AndroidJUnit4::class)
class EmulatorPasswordVaultTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun <T> main(body: () -> T) = M0TestSupport.runOnMainSyncReturn(body)
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun credentialEntry(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val ids = when (root.packageName?.toString()) {
            "com.android.settings" -> listOf("com.android.settings:id/password_entry")
            "com.android.systemui" -> listOf("com.android.systemui:id/pinEntry", "com.android.systemui:id/lockPassword")
            else -> return null
        }
        return ids.asSequence().flatMap { root.findAccessibilityNodeInfosByViewId(it).asSequence() }
            .firstOrNull { it.isVisibleToUser && it.isEnabled }
    }

    // A successful prompt callback can precede the removal of its window. In the
    // animated CI image a new prompt could otherwise overlap the old IME session.
    private fun awaitStableWindow(label: String, ready: (AccessibilityNodeInfo) -> Boolean): Int {
        var windowId = -1
        var since = 0L
        M0TestSupport.waitUntil(label, 15_000) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root == null || root.windowId < 0 || !ready(root)) {
                windowId = -1
                return@waitUntil false
            }
            val now = SystemClock.uptimeMillis()
            if (windowId != root.windowId) {
                windowId = root.windowId
                since = now
            }
            now - since >= 600L
        }
        return windowId
    }

    private fun awaitCredentialWindow() = awaitStableWindow("focused system credential entry") { root ->
        val entry = credentialEntry(root) ?: return@awaitStableWindow false
        if (!entry.isFocused) {
            entry.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return@awaitStableWindow false
        }
        true
    }

    private fun awaitRabWindow() {
        val appPackage = M0TestSupport.context().packageName
        awaitStableWindow("Rab activity focus after system verification") { root ->
            root.packageName?.toString() == appPackage && main { rule.activity.hasWindowFocus() }
        }
    }

    private fun cancelFixtureAuthentication() {
        val systemWindow = awaitCredentialWindow()
        shell("input keyevent KEYCODE_BACK")
        val firstBack = SystemClock.uptimeMillis()
        var retried = false
        val appPackage = M0TestSupport.context().packageName
        M0TestSupport.waitUntil("return to Rab after cancelling verification", 15_000) {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@waitUntil false
            if (root.packageName?.toString() == appPackage) return@waitUntil true
            // The IME can consume Back. Retry once, only in the same visible credential window.
            if (!retried && SystemClock.uptimeMillis() - firstBack >= 3_000 &&
                root.windowId == systemWindow && credentialEntry(root)?.isFocused == true) {
                retried = true
                shell("input keyevent KEYCODE_BACK")
            }
            false
        }
    }

    private fun enterFixturePin() {
        val systemWindow = awaitCredentialWindow()
        // Single attempt on the disposable emulator. Never submit into another window.
        shell("input text 624891")
        val root = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
        check(root.windowId == systemWindow && credentialEntry(root)?.isFocused == true) {
            "System credential window changed before confirmation"
        }
        shell("input keyevent KEYCODE_ENTER")
    }

    private fun authenticate() {
        awaitRabWindow()
        val result = AtomicReference<Boolean?>(null)
        main { rule.activity.authenticatePasswords { result.set(it) } }
        enterFixturePin()
        M0TestSupport.waitUntil("credential verification returned", 20_000) { result.get() != null }
        assertEquals(true, result.get())
        awaitRabWindow()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private data class VaultReadySnapshot(
        val bridge: Boolean,
        val focus: Boolean,
        val lifecycle: String,
        val pending: Boolean,
        val finishing: Boolean,
        val destroyed: Boolean,
    ) {
        fun protocolValue(): String {
            fun bit(value: Boolean) = if (value) "1" else "0"
            return "b${bit(bridge)}f${bit(focus)}l${lifecycle}p${bit(pending)}x${bit(finishing)}d${bit(destroyed)}"
        }
    }

    private fun awaitVaultUpgradeActivity(phase: String) {
        var samples = 0
        var transitions = 0
        var first: VaultReadySnapshot? = null
        var last: VaultReadySnapshot? = null
        var waitFailure: Throwable? = null
        try {
            M0TestSupport.waitUntil("vault upgrade activity ready", 30_000L) {
                val sample = main {
                    val activity = rule.activity
                    VaultReadySnapshot(
                        bridge = activity.isRealBridgeReadyForTest(),
                        focus = activity.hasWindowFocus(),
                        lifecycle = when (activity.lifecycle.currentState) {
                            Lifecycle.State.INITIALIZED -> "INITIALIZED"
                            Lifecycle.State.CREATED -> "CREATED"
                            Lifecycle.State.STARTED -> "STARTED"
                            Lifecycle.State.RESUMED -> "RESUMED"
                            Lifecycle.State.DESTROYED -> "DESTROYED"
                        },
                        pending = M0TestSupport.app().pendingActivity === activity,
                        finishing = activity.isFinishing,
                        destroyed = activity.isDestroyed,
                    )
                }
                samples = minOf(samples + 1, 999_999)
                if (last != null && last != sample) transitions = minOf(transitions + 1, 999_998)
                if (first == null) first = sample
                last = sample
                sample.bridge && sample.focus
            }
        } catch (error: Throwable) {
            waitFailure = error
            throw error
        } finally {
            try {
                // Fixed enums/bits and bounded counters keep this ASCII-only report below 512 bytes.
                val outcome = if (waitFailure == null) "ready" else "failed"
                val report = "phase=$phase outcome=$outcome samples=$samples transitions=$transitions " +
                    "first=${first?.protocolValue() ?: "unknown"} last=${last?.protocolValue() ?: "unknown"}"
                instrumentation.sendStatus(0, Bundle().apply { putString("rabVaultReady", report) })
            } catch (reportFailure: Throwable) {
                val original = waitFailure
                if (original == null) throw reportFailure
                if (reportFailure !== original) original.addSuppressed(reportFailure)
            }
        }
    }

    // The same test APK runs against the old and new apps on a dedicated emulator.
    // The runner compares UID and both digests across the in-place installation.
    private fun vaultUpgrade(args: Bundle) {
        check(!args.containsKey("vaultFixture")) { "Vault fixtures cannot run together" }
        val phase = args.getString("vaultUpgradePhase")
        require(phase == "seed" || phase == "verify")
        val seed = phase == "seed"
        val target = requireNotNull(args.getString("vaultUpgradeCode")?.toIntOrNull())
        require(target > 20_107 && args.getString("vaultUpgradeCode") == target.toString())
        val marker = requireNotNull(args.getString("vaultUpgradeId"))
        require(marker.matches(Regex("[0-9a-f]{32}")))
        check(android.os.Build.VERSION.SDK_INT == 35 && android.os.Build.HARDWARE.contains("ranchu"))
        val context = M0TestSupport.context()
        check(context.packageName == "dev.m0browser" && instrumentation.context.packageName == "dev.m0browser.test")
        val uid = context.applicationInfo.uid
        check(uid == android.os.Process.myUid())
        @Suppress("DEPRECATION")
        val code = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        check(code == if (seed) 20_102L else target.toLong()) { "Unexpected installed vault fixture version" }

        val file = File(context.noBackupFilesDir, "rab-passwords-v1.bin")
        val alias = "rab.passwords.aes.v1"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun noPendingWrite() = !File(file.path + ".bak").exists() && !File(file.path + ".new").exists()
        fun ciphertext(): ByteArray {
            check(noPendingWrite() && file.isFile && file.length() in 29L..2_097_152L && keys.containsAlias(alias)) {
                "Expected the complete vault file and original key"
            }
            return file.readBytes()
        }
        // Check state before prepareUnlock() can create a key or AtomicFile can recover a backup.
        val original = if (seed) {
            check(noPendingWrite() && !file.exists() && !keys.containsAlias(alias)) { "Seed requires an empty vault" }
            null
        } else ciphertext()
        val origin = "https://vault-upgrade.example.test"
        val username = "test-user-$marker"
        val password = "test-password-$marker"
        val vault = RabPasswordVault(context)
        check(!vault.isUnlocked && vault.hasSecureLock)
        val ui = instrumentation.uiAutomation
        val service = requireNotNull(ui.serviceInfo)
        val flags = service.flags
        val (fileHash, rowHash) = try {
            service.flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            ui.serviceInfo = service
            awaitVaultUpgradeActivity(if (seed) "seed" else "verify")
            vault.prepareUnlock()
            authenticate()
            vault.unlock()
            val written = if (seed) {
                check(vault.summaries().isEmpty() && !file.exists() && noPendingWrite())
                vault.save(origin, username, password)
                ciphertext()
            } else requireNotNull(original)
            val row = vault.summaries().single()
            check(row.id.isNotBlank() && row.origin == origin && row.username == username)
            val entry = requireNotNull(vault.credential(row.id, origin))
            check(entry.id == row.id && entry.origin == origin && entry.username == username && entry.password == password)
            sha256(written) to sha256(row.id.toByteArray(Charsets.UTF_8))
        } finally {
            vault.lock()
            service.flags = flags
            ui.serviceInfo = service
        }
        check(!vault.isUnlocked && runCatching { vault.summaries() }.isFailure)
        check(fileHash == sha256(ciphertext())) { "Reading the vault changed its ciphertext" }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("rabVaultUpgrade", "phase=$phase code=$code uid=$uid ciphertext=$fileHash row=$rowHash " +
                "authenticated=true read=true locked=true")
        })
    }

    @Test fun localVaultAuthenticatesEncryptsFillsAndPreservesDamagedData() {
        val args = InstrumentationRegistry.getArguments()
        if (args.containsKey("vaultUpgradePhase") || args.containsKey("vaultUpgradeCode") || args.containsKey("vaultUpgradeId")) {
            return vaultUpgrade(args)
        }
        assumeTrue(args.getString("vaultFixture") == "true")
        check(android.os.Build.VERSION.SDK_INT == 35 && android.os.Build.HARDWARE.contains("ranchu"))
        val context = M0TestSupport.context()
        val file = File(context.noBackupFilesDir, "rab-passwords-v1.bin")
        val vaultFiles = listOf(file, File(file.path + ".bak"), File(file.path + ".new"))
        val alias = "rab.passwords.aes.v1"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        check(vaultFiles.none { it.exists() } && !keys.containsAlias(alias)) { "Fixture requires an empty disposable vault" }
        // First accessed after saving, so verification uses a new instance independent of the UI's vault.
        val vault by lazy { RabPasswordVault(context) }
        val previousUi = requireNotNull(instrumentation.uiAutomation.serviceInfo)
        instrumentation.uiAutomation.serviceInfo = requireNotNull(instrumentation.uiAutomation.serviceInfo).apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        M0TestSupport.waitUntil("real browser resumed", 30_000) {
            main { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        val host = main { rule.activity.hostForTest() }
        val beforeVault = main { host.vaultEnabled }
        val beforeForms = main { host.autofillEnabled }
        val tab = main { host.openTab(0) }
        val page = TestPages.BASE + "rab-vault.html"
        try {
            main { host.setVaultEnabled(true); host.setAutofillEnabled(false) }
            TestPages.setTestResponseOverrideForInstrumentation { path ->
                if (path.trimStart('/') == "rab-vault.html") WebResourceResponse("text/html", "UTF-8", """
                    <!doctype html><meta name='viewport' content='width=device-width'>
                    <form method='post' action='p9869.html'>
                    <input id='user' name='username' autocomplete='username' value='rab-fixture-account'>
                    <input id='pass' name='password' autocomplete='current-password' type='password' value='rab-fixture-secret'>
                    <button>Sign in</button></form>
                """.trimIndent().byteInputStream()) else null
            }
            M0TestSupport.loadUrlBlocking(host, tab, page)
            M0TestSupport.waitForJsTrue(host, tab,
                "document.readyState==='complete' && document.forms.length===1 && location.origin==='${TestPages.ORIGIN}'",
                "synthetic HTTPS form loaded")
            M0TestSupport.waitUntil("selected document shown and committed", 20_000) {
                // Drive the test clock through AndroidView.update before reading visibility.
                rule.waitForIdle()
                main {
                    val inst = requireNotNull(host.getViewInstance(tab))
                    val current = host.currentSnapshot().tabs.single { it.isSelected }
                    check(current.tabId == tab && !current.loading && current.confirmedUrl == page &&
                        inst.webView.isShown && inst.webView.hasWindowFocus() &&
                        inst.committedSeq == inst.binding.navSeq && inst.lastManualError == null) {
                        "selected=" + (current.tabId == tab) + " loading=" + current.loading +
                            " committed=" + (current.confirmedUrl == page) + " visible=" + inst.webView.isShown +
                            " focused=" + inst.webView.hasWindowFocus() + " error=" + (inst.lastManualError != null)
                    }
                    true
                }
            }
            M0TestSupport.waitForJsTrue(host, tab, "!!window.__rabCredentialDocument", "password hook installed")
            val view = main { host.getViewInstance(tab)!!.webView }
            main { view.visibility = android.view.View.INVISIBLE }
            try {
                assertFalse(main { host.capturePassword() })
                assertFalse(main { host.fillPassword(RabCredential("fixture", TestPages.ORIGIN, "fixture", "fixture")) })
            } finally { main { view.visibility = android.view.View.VISIBLE } }
            check(androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER))
            main { host.getViewInstance(tab)!!.webView.evaluateJavascript("""
                rabCredentialSubmit.postMessage(JSON.stringify({token:'wrong-document',username:'blocked',password:'blocked'}));
                try { rabCredentialSubmit.postMessage(new ArrayBuffer(8)); } catch(e) {}
                const frame=document.createElement('iframe');
                frame.srcdoc='<script>rabCredentialSubmit.postMessage(JSON.stringify({token:parent.__rabCredentialDocument,username:"blocked",password:"blocked"}));</script>';
                frame.onload=()=>document.body.dataset.rabFrameChecked='yes';
                document.body.appendChild(frame);
            """.trimIndent(), null) }
            M0TestSupport.waitForJsTrue(host, tab, "document.body.dataset.rabFrameChecked==='yes'", "untrusted messages processed")
            rule.waitForIdle()
            rule.onNodeWithTag("vault_save_prompt").assertDoesNotExist()
            main { host.getViewInstance(tab)!!.webView.evaluateJavascript(
                "document.forms[0].dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));", null) }
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("vault_save_prompt").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(main { rule.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 })
            rule.onNodeWithTag("vault_save_confirm").performClick()
            cancelFixtureAuthentication()
            rule.waitUntil(10_000) {
                rule.onAllNodes(hasTestTag("vault_save_confirm") and isEnabled()).fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithTag("vault_save_prompt").assertIsDisplayed()
            rule.onNodeWithTag("vault_save_error").assertIsDisplayed().assertTextContains("尚未保存", substring = true)
            assertTrue(main { rule.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 })
            assertTrue("Cancelled save must not write vault data", vaultFiles.none { it.exists() })
            rule.onNodeWithTag("vault_save_confirm").assertIsEnabled().performClick()
            enterFixturePin()
            rule.waitUntil(20_000) {
                file.isFile && file.length() > 0 && rule.onAllNodesWithTag("vault_save_prompt").fetchSemanticsNodes().isEmpty()
            }
            assertTrue(file.isFile)
            val key = keys.getKey(alias, null) as SecretKey
            val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
                .getKeySpec(key, KeyInfo::class.java) as KeyInfo
            assertTrue(info.isUserAuthenticationRequired)
            assertEquals(KeyProperties.AUTH_DEVICE_CREDENTIAL, info.userAuthenticationType)
            assertEquals(256, info.keySize)
            val encoded = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(encoded.contains("rab-fixture-secret"))
            assertFalse(encoded.contains("rab-fixture-account"))
            assertFalse(encoded.contains(TestPages.ORIGIN))
            // Preserve coverage of the explicit fallback as well as the automatic channel.
            Thread.sleep(10_100)
            assertTrue(main { host.capturePassword() })
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("vault_save_prompt").fetchSemanticsNodes().isNotEmpty() }
            val saved = file.readBytes()
            rule.onNodeWithText("暂不保存").assertIsDisplayed().assertIsEnabled().performClick()
            // The save prompt owns a separate Compose window. Let the test clock
            // remove it before polling the activity focus on the system clock.
            rule.waitUntil(10_000) {
                rule.onAllNodesWithTag("vault_save_prompt").fetchSemanticsNodes().isEmpty()
            }
            rule.waitForIdle()
            assertArrayEquals("Dismissing the manual offer changed the vault", saved, file.readBytes())
            assertFalse(vault.isUnlocked)
            vault.prepareUnlock(); authenticate(); vault.unlock()
            val row = vault.summaries().single()
            assertEquals(TestPages.ORIGIN, row.origin)
            assertEquals("rab-fixture-account", row.username)
            assertNull(vault.credential(row.id, "https://other.example.test"))
            val credential = requireNotNull(vault.credential(row.id, TestPages.ORIGIN))
            assertTrue("New vault instance must recover the saved fixture", credential.password == "rab-fixture-secret")
            main { host.getViewInstance(tab)!!.webView.evaluateJavascript("document.getElementById('user').value='';document.getElementById('pass').value='';", null) }
            assertTrue(main { host.fillPassword(credential) })
            M0TestSupport.waitForJsTrue(host, tab,
                "document.getElementById('user').value==='rab-fixture-account'&&document.getElementById('pass').value==='rab-fixture-secret'", "explicit fill")
            assertEquals(page, main { host.getViewInstance(tab)?.webView?.url })
            assertFalse(main { host.fillPassword(RabCredential("other", "https://other.example.test", "user", "secret")) })
            vault.save(TestPages.ORIGIN, row.username, "updated-fixture-secret")
            assertEquals(1, vault.summaries().size)
            assertEquals("updated-fixture-secret", vault.credential(row.id, TestPages.ORIGIN)?.password)
            vault.lock()
            assertTrue(runCatching { vault.summaries() }.isFailure)
            authenticate(); vault.unlock()
            assertTrue("Reopening must recover the updated fixture",
                vault.credential(row.id, TestPages.ORIGIN)?.password == "updated-fixture-secret")
            val original = file.readBytes()
            val damaged = original.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            file.writeBytes(damaged)
            assertTrue(runCatching { RabPasswordVault(context).unlock() }.isFailure)
            assertArrayEquals(damaged, file.readBytes())
            file.writeBytes(original)
            vault.unlock(); vault.delete(row.id)
            assertTrue(vault.summaries().isEmpty())
            vault.save(TestPages.ORIGIN, row.username, "restored-fixture-secret")
            val retained = file.readBytes()
            keys.deleteEntry(alias)
            assertTrue(runCatching { RabPasswordVault(context).prepareUnlock() }.isFailure)
            assertArrayEquals(retained, file.readBytes())
            instrumentation.sendStatus(0, Bundle().apply { putString("rabVaultSave",
                "credentialOnly=true cancelledCleanly=true retry=true reopened=true updatedReopened=true") })
            instrumentation.sendStatus(0, Bundle().apply { putString("rabVault",
                "auth=true encrypted=true metadataEncrypted=true fill=true originBound=true update=true locked=true tamperRetained=true missingKeyRetained=true") })
        } finally {
            vault.lock()
            instrumentation.uiAutomation.serviceInfo = previousUi
            TestPages.setTestResponseOverrideForInstrumentation(null)
            // The precondition above ensures these are solely this fixture's files and key.
            vaultFiles.forEach { it.delete() }
            if (keys.containsAlias(alias)) keys.deleteEntry(alias)
            main { host.setVaultEnabled(beforeVault); host.setAutofillEnabled(beforeForms); host.closeTab(tab) }
        }
    }
}
