package com.kakaomediabackup.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore 하드웨어 보호 AES-256-GCM 키를 사용하여 OAuth 액세스 토큰과 연결 계정 정보를
 * 기기 내부에 암호화 저장하는 저장소.
 *
 * - 소스코드에 비밀 키를 하드코딩하지 않는다.
 * - 평문 토큰을 디스크나 로그에 기록하지 않는다.
 */
class SecureTokenStore(
    context: Context,
    private val cipherEngine: TokenCipherEngine = AndroidKeystoreCipherEngine()
) {

    interface TokenCipherEngine {
        fun encrypt(plainText: String): String
        fun decrypt(cipherPayload: String): String?
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class StoredAuthSession(
        val accessToken: String,
        val email: String?,
        val expiresAtEpochMs: Long,
        val grantedAppendScope: Boolean
    ) {
        fun isExpired(nowEpochMs: Long = System.currentTimeMillis(), safetyMarginMs: Long = 60_000L): Boolean {
            return accessToken.isBlank() || (expiresAtEpochMs > 0L && nowEpochMs + safetyMarginMs >= expiresAtEpochMs)
        }
    }

    @Synchronized
    fun saveSession(
        accessToken: String,
        email: String?,
        expiresAtEpochMs: Long,
        grantedAppendScope: Boolean
    ) {
        val encToken = cipherEngine.encrypt(accessToken)
        val encEmail = email?.takeIf { it.isNotBlank() }?.let { cipherEngine.encrypt(it) }
        prefs.edit()
            .putString(KEY_ENC_ACCESS_TOKEN, encToken)
            .putString(KEY_ENC_EMAIL, encEmail)
            .putLong(KEY_EXPIRES_AT_MS, expiresAtEpochMs)
            .putBoolean(KEY_APPEND_SCOPE, grantedAppendScope)
            .apply()
    }

    @Synchronized
    fun loadSession(): StoredAuthSession? {
        val encToken = prefs.getString(KEY_ENC_ACCESS_TOKEN, null) ?: return null
        val token = cipherEngine.decrypt(encToken) ?: run {
            clearSession()
            return null
        }
        val email = prefs.getString(KEY_ENC_EMAIL, null)?.let { cipherEngine.decrypt(it) }
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT_MS, 0L)
        val hasScope = prefs.getBoolean(KEY_APPEND_SCOPE, false)
        return StoredAuthSession(
            accessToken = token,
            email = email,
            expiresAtEpochMs = expiresAt,
            grantedAppendScope = hasScope
        )
    }

    @Synchronized
    fun loadConnectedEmailOnly(): String? {
        return prefs.getString(KEY_ENC_EMAIL, null)?.let { cipherEngine.decrypt(it) }
    }

    @Synchronized
    fun invalidateAccessTokenKeepAccount() {
        prefs.edit()
            .remove(KEY_ENC_ACCESS_TOKEN)
            .putLong(KEY_EXPIRES_AT_MS, 0L)
            .apply()
    }

    @Synchronized
    fun clearSession() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "kakao_backup_secure_auth"
        private const val KEY_ENC_ACCESS_TOKEN = "enc_access_token"
        private const val KEY_ENC_EMAIL = "enc_account_email"
        private const val KEY_EXPIRES_AT_MS = "token_expires_at_ms"
        private const val KEY_APPEND_SCOPE = "granted_append_scope"
    }
}

/**
 * Android Keystore 시스템의 비추출성 AES-GCM 키를 사용하는 기본 암호화 엔진.
 */
class AndroidKeystoreCipherEngine : SecureTokenStore.TokenCipherEngine {

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataBase64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        return "$ivBase64:$dataBase64"
    }

    override fun decrypt(cipherPayload: String): String? {
        return runCatching {
            val parts = cipherPayload.split(':')
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "KakaoMediaBackupAuthAesKey_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
