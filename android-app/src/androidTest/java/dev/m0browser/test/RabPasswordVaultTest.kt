package dev.m0browser.test

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.m0browser.browser.RabCredential
import dev.m0browser.browser.RabPasswordVault
import dev.m0browser.browser.VaultAuthentication
import dev.m0browser.browser.vaultFailureMessage
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import javax.crypto.AEADBadTagException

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

    @Test fun sealedRecordMustMatchExactlyAndVerificationIsBounded() {
        val iv = ByteArray(12) { (it * 29).toByte() }
        val encrypted = ByteArray(8193) { (it * 31).toByte() }
        val record = byteArrayOf(1) + iv + encrypted
        RabPasswordVault.verifyCommit(record.inputStream(), iv, encrypted)
        fun reject(bytes: ByteArray) {
            val error = runCatching { RabPasswordVault.verifyCommit(bytes.inputStream(), iv, encrypted) }.exceptionOrNull()
            assertTrue(error is Exception && vaultFailureMessage(error, true).contains("未能确认写入"))
        }
        for (offset in listOf(0, 1, 12, 13, 13 + 4096, record.lastIndex)) {
            reject(record.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
        }
        for (length in listOf(0, 12, 13, record.lastIndex)) reject(record.copyOf(length))
        val trailing = (record + ByteArray(256)).inputStream()
        assertTrue(runCatching { RabPasswordVault.verifyCommit(trailing, iv, encrypted) }.isFailure)
        assertEquals(255, trailing.available())
    }

    @Test fun onlyTheCurrentForegroundAuthenticationDeliversOneResult() {
        M0TestSupport.runOnMainSync {
            val auth = VaultAuthentication()
            val results = mutableListOf<Pair<Int, Boolean>>()
            fun start(id: Int) = requireNotNull(auth.start { results.add(id to it) })
            assertNull(auth.start { fail("Started before resume") })
            auth.resume()
            val foreground = start(1)
            assertNull(auth.start { fail("Started a second prompt") })
            auth.complete(foreground, true)
            auth.complete(foreground, false)
            assertEquals(listOf(1 to true), results)
            assertFalse(auth.pause())
            auth.resume()

            val deferred = start(2)
            assertTrue(auth.pause())
            auth.complete(deferred, false)
            auth.complete(deferred, true)
            assertEquals(1, results.size)
            auth.resume()
            auth.resume()
            assertEquals(listOf(1 to true, 2 to false), results)

            val late = start(3)
            assertTrue(auth.pause())
            auth.resume()
            assertEquals(2, results.size)
            auth.complete(late, true)
            assertEquals(3 to true, results.last())

            val cancelled = start(4)
            cancelled.cancellation.setOnCancelListener { auth.complete(cancelled, true) }
            auth.cancel()
            assertTrue(cancelled.cancellation.isCanceled)
            assertNull(cancelled.callback)
            val queued = start(5)
            auth.complete(cancelled, true)
            assertTrue(auth.pause())
            auth.complete(queued, true)
            auth.cancel()
            auth.resume()
            val current = start(6)
            auth.complete(queued, true)
            auth.complete(current, false)
            assertEquals(listOf(1 to true, 2 to false, 3 to true, 6 to false), results)
        }
    }

    @Test fun lockedVaultCannotReadOrWriteAndSecretsHaveRedactedDiagnostics() {
        val vault = RabPasswordVault(M0TestSupport.context())
        vault.lock()
        assertFalse(vault.isUnlocked)
        assertTrue(runCatching { vault.summaries() }.isFailure)
        assertTrue(runCatching { vault.save("https://example.test", "account", "private-test-value") }.isFailure)
        assertTrue(runCatching { vault.delete("missing") }.isFailure)
        assertFalse(RabCredential("id", "https://example.test", "account", "private-test-value").toString().contains("private-test-value"))
        val secret = "private-test-value"
        val errors = listOf(
            RuntimeException(secret, UserNotAuthenticatedException()) to "锁屏",
            KeyPermanentlyInvalidatedException() to "系统密钥",
            AEADBadTagException(secret) to "原文件已保留",
            JSONException(secret) to "原文件已保留",
            IOException(secret) to "可用空间",
            IllegalStateException(secret) to "请稍后重新验证"
        )
        for ((error, detail) in errors) {
            val message = vaultFailureMessage(error, true)
            assertTrue(message.contains(detail))
            assertFalse(message.contains(secret))
            assertTrue(vaultFailureMessage(error, false).contains("设置系统锁屏密码"))
        }
    }
}
