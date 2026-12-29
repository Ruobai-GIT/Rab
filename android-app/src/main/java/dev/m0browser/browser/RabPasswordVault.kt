package dev.m0browser.browser

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
        if (index < 0) { require(entries.size < MAX_ENTRIES) { "最多保存 200 个账号" }; entries.add(entry) }
        else entries[index] = entry
        write(entries)
    }

    @Synchronized fun delete(id: String) { write(read().filterNot { it.id == id }) }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(ALIAS)) return store.getKey(ALIAS, null) as SecretKey
        // Losing the key cannot silently replace a user's existing vault.
        check(!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) { "密码库密钥不可用，原数据已保留" }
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
        check(isUnlocked) { "密码库已锁定，请重新验证" }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (nonce == null) init(mode, key()) else init(mode, key(), GCMParameterSpec(128, nonce))
            updateAAD(AAD)
        }
    }

    private fun read(): List<RabCredential> {
        check(isUnlocked) { "密码库已锁定，请重新验证" }
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) {
            // A real Cipher.init also validates Keystore authentication for an empty vault.
            cipher(Cipher.ENCRYPT_MODE)
            return emptyList()
        }
        val bytes = file.openRead().use { input ->
            val result = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                result.write(buffer, 0, n)
                check(result.size() <= FILE_LIMIT) { "密码库文件超出限制，原数据已保留" }
            }
            result.toByteArray()
        }
        check(bytes.size in 29..FILE_LIMIT && bytes[0] == 1.toByte()) { "密码库格式错误，原数据已保留" }
        val plain = cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(1, 13)).doFinal(bytes, 13, bytes.size - 13)
        try {
            val array = JSONArray(String(plain, Charsets.UTF_8))
            check(array.length() <= MAX_ENTRIES)
            val entries = (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                RabCredential(row.getString("id"), row.getString("origin"), row.getString("username"), row.getString("password"))
            }
            check(entries.map { it.id }.distinct().size == entries.size)
            entries.forEach { validate(it.origin, it.username, it.password) }
            return entries
        } finally { plain.fill(0) }
    }

    private fun write(entries: List<RabCredential>) {
        val array = JSONArray()
        entries.forEach { row -> array.put(JSONObject().put("id", row.id).put("origin", row.origin)
            .put("username", row.username).put("password", row.password)) }
        val plain = array.toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = cipher(Cipher.ENCRYPT_MODE)
            val encrypted = cipher.doFinal(plain)
            require(cipher.iv.size == 12 && encrypted.size + 13 <= FILE_LIMIT)
            val output = file.startWrite()
            try {
                output.write(1); output.write(cipher.iv); output.write(encrypted)
                file.finishWrite(output)
            } catch (e: Exception) { file.failWrite(output); throw e }
        } finally { plain.fill(0) }
    }

    companion object {
        private const val ALIAS = "rab.passwords.aes.v1"
        private const val UNLOCK_MS = 30_000L
        private const val FILE_LIMIT = 2 * 1024 * 1024
        private const val MAX_ENTRIES = 200
        private val AAD = "Rab local password vault v1".toByteArray(Charsets.UTF_8)
        internal fun validate(origin: String, username: String, password: String) {
            require(origin.startsWith("https://") && webOrigin(origin) == origin) { "仅允许准确的 HTTPS 网站来源" }
            require(username.length in 1..1024 && password.length in 1..4096 && '\u0000' !in username && '\u0000' !in password)
        }
    }
}
