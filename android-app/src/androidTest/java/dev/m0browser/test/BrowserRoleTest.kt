package dev.m0browser.test

import android.app.Activity
import android.app.Instrumentation
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class BrowserRoleTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun acceptsBothWebSchemesWithoutRestrictingTheHost() {
        val context = M0TestSupport.context()
        for (scheme in listOf("http", "https")) {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://rab.example.test/path"))
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
            @Suppress("DEPRECATION")
            val targets = context.packageManager.queryIntentActivities(
                view, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER,
            )
            assertTrue(scheme, targets.any {
                it.activityInfo.exported && it.activityInfo.name == MainActivity::class.java.name &&
                    it.filter?.countDataAuthorities() == 0 && it.filter?.countDataPaths() == 0
            })
        }
    }

    @Test fun requestRequiresATapAndCancellationLeavesTheMenuUsable() {
        val context = M0TestSupport.context()
        val manager = requireNotNull(context.getSystemService(RoleManager::class.java))
        val browser = RoleManager.ROLE_BROWSER
        val held = manager.isRoleHeld(browser)
        val launches = CopyOnWriteArrayList<Intent>()
        // Return a real Activity result through the launcher without changing emulator defaults.
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent?): Instrumentation.ActivityResult {
                launches.add(Intent(requireNotNull(intent)))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        M0TestSupport.waitUntil("browser ready for the role request", 30_000) {
            M0TestSupport.runOnMainSyncReturn {
                rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus()
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            rule.onNodeWithTag("page_menu").performClick()
            rule.onNodeWithTag("menu_more").performScrollTo().assertIsDisplayed().performClick()
            val action = rule.onNodeWithTag("more_default_browser").performScrollTo().assertIsDisplayed()
            assertTrue(launches.isEmpty())
            if (held) {
                action.assertIsNotEnabled()
                return
            }
            action.assertIsEnabled().performClick()
            instrumentation.waitForIdleSync()
            rule.waitForIdle()
            val launch = launches.single()
            if (manager.isRoleAvailable(browser)) {
                val expected = manager.createRequestRoleIntent(browser)
                assertTrue(launch.filterEquals(expected))
                val roleKey = requireNotNull(expected.extras).keySet().single { expected.getStringExtra(it) == browser }
                assertEquals(browser, launch.getStringExtra(roleKey))
            } else {
                assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, launch.action)
            }
            assertEquals(held, manager.isRoleHeld(browser))
            action.assertIsDisplayed().assertIsEnabled()
            assertEquals(1, launches.size)

            // Replaying setup must be equally optional. A canceled role request
            // keeps both choices visible and never causes an automatic second prompt.
            rule.onNodeWithTag("more_welcome").performScrollTo().performClick()
            repeat(2) { rule.onNodeWithTag("welcome_next").assertIsDisplayed().performClick() }
            rule.onNodeWithTag("welcome_later").assertIsDisplayed().assertIsEnabled()
            assertEquals(1, launches.size)
            val setup = rule.onNodeWithTag("welcome_default").assertIsDisplayed()
            setup.assertIsEnabled().performClick()
            instrumentation.waitForIdleSync()
            rule.waitForIdle()
            assertEquals(2, launches.size)
            assertTrue(launch.filterEquals(launches.last()))
            setup.assertIsDisplayed().assertIsEnabled()
            rule.onNodeWithTag("welcome_later").assertIsDisplayed().assertIsEnabled().performClick()
            rule.onNodeWithTag("page_menu").assertIsDisplayed()
            assertEquals(2, launches.size)
            assertEquals(held, manager.isRoleHeld(browser))
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
