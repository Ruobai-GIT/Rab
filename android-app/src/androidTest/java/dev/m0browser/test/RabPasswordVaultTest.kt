package dev.m0browser.test

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.m0browser.browser.RabCredential
import dev.m0browser.browser.RabPasswordVault
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RabPasswordVaultTest {
    @Test fun invalidOriginsAndOversizedFieldsAreRejected() {
        for (origin in listOf("http://example.test", "https://example.test/path", "https://u@example.test",
            "file:///tmp/example", "https://example.test:0", "https://example.test#fragment"))
            assertTrue(runCatching { RabPasswordVault.validate(origin, "account", "password") }.isFailure)
        RabPasswordVault.validate("https://example.test", "account", "password")
        assertTrue(runCatching { RabPasswordVault.validate("https://example.test", "", "password") }.isFailure)
        assertTrue(runCatching { RabPasswordVault.validate("https://example.test", "account", "x".repeat(4097)) }.isFailure)
    }

    @Test fun lockedVaultCannotReadOrWriteAndSecretsHaveRedactedDiagnostics() {
        val vault = RabPasswordVault(M0TestSupport.context())
        vault.lock()
        assertFalse(vault.isUnlocked)
        assertTrue(runCatching { vault.summaries() }.isFailure)
        assertTrue(runCatching { vault.save("https://example.test", "account", "private-test-value") }.isFailure)
        assertTrue(runCatching { vault.delete("missing") }.isFailure)
        assertFalse(RabCredential("id", "https://example.test", "account", "private-test-value").toString().contains("private-test-value"))
    }
}
