package dev.m0browser.browser

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.UUID
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val AUTH_REQUIRED = "请使用系统锁屏 PIN 码、图案或密码重新验证。"
private const val KEY_UNAVAILABLE = "原有的系统密钥已失效或无法使用，密码库文件已保留。"
private const val INVALID_FILE = "密码库文件损坏或格式不受支持，原文件已保留。"
private const val UNCONFIRMED_WRITE = "未能确认写入。请检查可用空间，重新解锁密码库核对后再试。"
private class VaultFailure(val userMessage: String) : IllegalStateException()

// Providers can wrap Keystore errors. Never surface their messages or a JSON parse excerpt.
internal fun vaultFailureMessage(error: Exception, hasSecureLock: Boolean): String {
    if (!hasSecureLock) return "请先设置系统锁屏密码，再使用本机密码库。"
    val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
    causes.filterIsInstance<VaultFailure>().firstOrNull()?.let { return it.userMessage }
    return when {
        causes.any { it is UserNotAuthenticatedException } -> AUTH_REQUIRED
        causes.any { it is KeyPermanentlyInvalidatedException || it is UnrecoverableKeyException } -> KEY_UNAVAILABLE
        causes.any { it is BadPaddingException || it is JSONException } -> INVALID_FILE
        causes.any { it is IOException } -> "暂时无法读写密码库，请检查设备可用空间后重试。"
        else -> "本机密码库操作未完成，请稍后重新验证。"
    }
}

data class RabCredentialSummary(val id: String, val origin: String, val username: String)

class RabCredential(val id: String, val origin: String, val username: String, val password: String) {
    override fun toString() = "RabCredential([redacted])"
    fun summary() = RabCredentialSummary(id, origin, username)
}

/** No decrypted collection is retained here. Every read uses an authenticated Keystore key. */
class RabPasswordVault(context: Context) {
    private val app = context.applicationContext
    private val file = AtomicFile(File(app.noBackupFilesDir, "rab-passwords-v1.bin"))
    @Volatile private var unlockedUntil = 0L
    val isUnlocked get() = SystemClock.elapsedRealtime() < unlockedUntil
    val hasSecureLock get() = app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    @Synchronized fun prepareUnlock() {
        check(hasSecureLock) { "请先在系统设置中设置锁屏密码" }
        key() // Create the auth-bound key before launching the system credential screen.
    }

    @Synchronized fun unlock() {
        unlockedUntil = SystemClock.elapsedRealtime() + UNLOCK_MS
        try { read().forEach { validate(it.origin, it.username, it.password) } }
        catch (e: Exception) { lock(); throw e }
    }

    @Synchronized fun lock() { unlockedUntil = 0L }

    @Synchronized fun summaries(): List<RabCredentialSummary> = read().map { it.summary() }

    @Synchronized fun credential(id: String, origin: String): RabCredential? {
        require(webOrigin(origin) == origin && origin.startsWith("https://"))
        return read().singleOrNull { it.id == id && it.origin == origin }
    }

    @Synchronized fun save(origin: String, username: String, password: String) {
        validate(origin, username, password)
        val entries = read().toMutableList()
        val index = entries.indexOfFirst { it.origin == origin && it.username == username }
        val entry = RabCredential(if (index < 0) UUID.randomUUID().toString() else entries[index].id, origin, username, password)
        if (index < 0) {
            if (entries.size >= MAX_ENTRIES) throw VaultFailure("最多保存 200 个账号。")
            entries.add(entry)
        } else entries[index] = entry
        write(entries)
    }

    @Synchronized fun delete(id: String) { write(read().filterNot { it.id == id }) }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(ALIAS)) return store.getKey(ALIAS, null) as? SecretKey ?: throw VaultFailure(KEY_UNAVAILABLE)
        // Losing the key cannot silently replace a user's existing vault.
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw VaultFailure(KEY_UNAVAILABLE)
        check(hasSecureLock) { "请先设置系统锁屏密码" }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(60, KeyProperties.AUTH_DEVICE_CREDENTIAL)
        else {
            @Suppress("DEPRECATION")
            spec.setUserAuthenticationValidityDurationSeconds(60)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec.build()) }.generateKey()
    }

    private fun cipher(mode: Int, nonce: ByteArray? = null): Cipher {
        if (!isUnlocked) throw VaultFailure(AUTH_REQUIRED)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (nonce == null) init(mode, key()) else init(mode, key(), GCMParameterSpec(128, nonce))
            updateAAD(AAD)
        }
    }

    private fun read(): List<RabCredential> {
        if (!isUnlocked) throw VaultFailure(AUTH_REQUIRED)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) {
            // Complete the authentication probe so an empty vault never leaves a Keystore operation pending.
            cipher(Cipher.ENCRYPT_MODE).doFinal(byteArrayOf(1))
            return emptyList()
        }
        val bytes = file.openRead().use { input ->
            val result = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                result.write(buffer, 0, n)
                if (result.size() > FILE_LIMIT) throw VaultFailure("密码库文件超出限制，原数据已保留。")
            }
            result.toByteArray()
        }
        if (bytes.size !in 29..FILE_LIMIT || bytes[0] != 1.toByte()) throw VaultFailure(INVALID_FILE)
        val plain = cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(1, 13)).doFinal(bytes, 13, bytes.size - 13)
        try {
            val array = JSONArray(String(plain, Charsets.UTF_8))
            if (array.length() > MAX_ENTRIES) throw VaultFailure(INVALID_FILE)
            val entries = (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                RabCredential(row.getString("id"), row.getString("origin"), row.getString("username"), row.getString("password"))
            }
            if (entries.map { it.id }.distinct().size != entries.size) throw VaultFailure(INVALID_FILE)
            entries.forEach { validate(it.origin, it.username, it.password) }
            return entries
        } catch (_: IllegalArgumentException) {
            throw VaultFailure(INVALID_FILE)
        } finally { plain.fill(0) }
    }

    private fun write(entries: List<RabCredential>) {
        val array = JSONArray()
        entries.forEach { row -> array.put(JSONObject().put("id", row.id).put("origin", row.origin)
            .put("username", row.username).put("password", row.password)) }
        val plain = array.toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = cipher(Cipher.ENCRYPT_MODE)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain)
            require(iv.size == 12 && encrypted.size >= 16)
            if (encrypted.size > FILE_LIMIT - 13) throw VaultFailure("密码库已达到 2 MiB 容量上限，本次更改未保存。")
            val output = file.startWrite()
            try {
                output.write(1); output.write(iv); output.write(encrypted)
                // Some AtomicFile implementations only log a sync or rename failure.
                output.fd.sync()
                file.finishWrite(output)
            } catch (e: Exception) { file.failWrite(output); throw e }
            // Never call failWrite after a completed commit: it can discard the base on older Android.
            file.openRead().use { verifyCommit(it, iv, encrypted) }
        } finally { plain.fill(0) }
    }

    companion object {
        private const val ALIAS = "rab.passwords.aes.v1"
        private const val UNLOCK_MS = 30_000L
        private const val FILE_LIMIT = 2 * 1024 * 1024
        private const val MAX_ENTRIES = 200
        private val AAD = "Rab local password vault v1".toByteArray(Charsets.UTF_8)

        // Compare only sealed bytes, reading at most the expected record and one trailing byte.
        internal fun verifyCommit(input: InputStream, iv: ByteArray, encrypted: ByteArray) {
            require(iv.size == 12 && encrypted.size in 16..(FILE_LIMIT - 13))
            if (input.read() != 1 || iv.any { input.read() != (it.toInt() and 0xff) }) throw VaultFailure(UNCONFIRMED_WRITE)
            val buffer = ByteArray(minOf(4096, encrypted.size))
            var offset = 0
            while (offset < encrypted.size) {
                val n = input.read(buffer, 0, minOf(buffer.size, encrypted.size - offset))
                if (n <= 0) throw VaultFailure(UNCONFIRMED_WRITE)
                for (i in 0 until n) if (buffer[i] != encrypted[offset + i]) throw VaultFailure(UNCONFIRMED_WRITE)
                offset += n
            }
            if (input.read() != -1) throw VaultFailure(UNCONFIRMED_WRITE)
        }

        internal fun validate(origin: String, username: String, password: String) {
            require(origin.startsWith("https://") && webOrigin(origin) == origin) { "仅允许准确的 HTTPS 网站来源" }
            require(username.length in 1..1024 && password.length in 1..4096 && '\u0000' !in username && '\u0000' !in password)
        }
    }
}
