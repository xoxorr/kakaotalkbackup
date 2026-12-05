package com.kakaomediabackup.auth

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.kakaomediabackup.BuildConfig
import com.kakaomediabackup.data.GoogleAccountState
import com.kakaomediabackup.util.SafeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 백그라운드 업로드 워커가 토큰을 요청·갱신할 때 사용하는 추상 인터페이스.
 * 실제 앱에서는 GoogleAuthManager가 구현하며, 테스트에서는 만료/갱신 시나리오를 검증한다.
 */
interface AuthTokenProvider {
    suspend fun getValidAccessToken(forceRefresh: Boolean = false): TokenOutcome
}

sealed class TokenOutcome {
    data class Available(val accessToken: String) : TokenOutcome()
    data class NeedsUserConsent(val reason: String, val resolutionIntentSender: IntentSender? = null) : TokenOutcome()
    data class Unavailable(val reason: String) : TokenOutcome()
}

/**
 * Google Identity Services (AuthorizationClient) 기반 OAuth 2.0 인증 매니저.
 *
 * 핵심 보안 및 정책 원칙:
 * 1. 사용자가 API 키를 입력하거나 별도 회원가입·비밀번호 입력을 하지 않는다.
 * 2. 최소 범위 권한(photoslibrary.appendonly 및 계정 표시용 email)만 요청한다.
 * 3. 자체 백엔드 서버나 하드코딩된 Client Secret을 사용하지 않는다.
 * 4. 실제 Google Cloud OAuth 클라이언트(패키지명 + SHA-1)가 등록되지 않은 환경에서는
 *    절대 인증 성공을 가장하지 않고 정직하게 안내하며 무료 로컬 백업 모드로 전환을 돕는다.
 */
class GoogleAuthManager(
    private val context: Context,
    private val tokenStore: SecureTokenStore,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) : AuthTokenProvider {

    sealed class InteractiveAuthStep {
        data class Authorized(val email: String?) : InteractiveAuthStep()
        data class LaunchConsentSheet(val intentSender: IntentSender) : InteractiveAuthStep()
        data class OAuthClientNotConfigured(val userMessage: String) : InteractiveAuthStep()
        data class Failed(val userMessage: String) : InteractiveAuthStep()
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val _accountState = MutableStateFlow(loadInitialState())
    val accountState: StateFlow<GoogleAccountState> = _accountState.asStateFlow()

    private fun loadInitialState(): GoogleAccountState {
        val stored = tokenStore.loadSession()
        return if (stored != null && stored.grantedAppendScope) {
            GoogleAccountState(
                isConnected = true,
                email = stored.email,
                hasPhotosAppendScope = true,
                tokenExpiresAtEpochMs = stored.expiresAtEpochMs,
                statusMessage = if (stored.email != null) {
                    "${stored.email} 계정이 연결되어 있습니다."
                } else {
                    "Google 포토 백업 계정이 연결되어 있습니다."
                }
            )
        } else {
            val rememberedEmail = tokenStore.loadConnectedEmailOnly()
            GoogleAccountState(
                isConnected = false,
                email = rememberedEmail,
                hasPhotosAppendScope = false,
                statusMessage = if (rememberedEmail != null) {
                    "권한이 만료되었습니다. 다시 연결해 주세요."
                } else {
                    "계정 연결이 필요합니다."
                }
            )
        }
    }

    /**
     * 사용자가 'Google 계정 연결하기' 버튼을 눌렀을 때 OAuth 권한 요청을 시작한다.
     */
    suspend fun beginInteractiveAuthorization(): InteractiveAuthStep {
        val playStatus = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        if (playStatus != ConnectionResult.SUCCESS) {
            return InteractiveAuthStep.Failed(
                "이 기기에서 Google Play 서비스를 사용할 수 없습니다. 무료 휴대폰 폴더 백업 모드를 이용해 주세요."
            )
        }

        val request = buildAuthorizationRequest(accountEmailHint = tokenStore.loadConnectedEmailOnly())
        return try {
            val result = Identity.getAuthorizationClient(context).authorize(request).await()
            if (result.hasResolution()) {
                val sender = result.pendingIntent?.intentSender
                if (sender != null) {
                    InteractiveAuthStep.LaunchConsentSheet(sender)
                } else {
                    InteractiveAuthStep.Failed("Google 권한 동의 화면을 열 수 없습니다. 잠시 후 다시 시도해 주세요.")
                }
            } else {
                completeAuthorizationResult(result)
            }
        } catch (e: ApiException) {
            SafeLog.w("Auth", "Authorization API exception code=${e.statusCode}")
            mapApiExceptionToUserStep(e)
        } catch (e: Exception) {
            SafeLog.e("Auth", "Unexpected error starting authorization", e)
            InteractiveAuthStep.Failed("Google 계정 연결 중 일시적인 오류가 발생했습니다. 인터넷 연결을 확인해 주세요.")
        }
    }

    /**
     * 시스템 Google 계정 선택·동의 창에서 돌아온 Intent 결과를 처리한다.
     */
    suspend fun handleAuthorizationIntentResult(data: Intent?): InteractiveAuthStep {
        if (data == null) {
            return InteractiveAuthStep.Failed("계정 연결이 취소되었습니다. 다시 시도하거나 휴대폰 폴더 백업을 사용할 수 있습니다.")
        }
        return try {
            val result = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            completeAuthorizationResult(result)
        } catch (e: ApiException) {
            SafeLog.w("Auth", "Consent result ApiException code=${e.statusCode}")
            mapApiExceptionToUserStep(e)
        } catch (e: Exception) {
            SafeLog.e("Auth", "Consent result handling failed", e)
            InteractiveAuthStep.Failed("Google 권한 확인 중 오류가 발생했습니다. 다시 연결해 주세요.")
        }
    }

    /**
     * 업로드 작업 전/도중 유효한 액세스 토큰을 반환하며, 만료 시 Google Play 서비스를 통해 자동 갱신한다.
     */
    override suspend fun getValidAccessToken(forceRefresh: Boolean): TokenOutcome {
        val cached = tokenStore.loadSession()
        if (!forceRefresh && cached != null && !cached.isExpired() && cached.grantedAppendScope) {
            return TokenOutcome.Available(cached.accessToken)
        }

        val emailHint = cached?.email ?: tokenStore.loadConnectedEmailOnly()

        if (forceRefresh && cached != null && cached.accessToken.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, cached.accessToken) }
            }
            tokenStore.invalidateAccessTokenKeepAccount()
        }

        val playStatus = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        }.getOrDefault(ConnectionResult.INTERNAL_ERROR)

        if (playStatus != ConnectionResult.SUCCESS) {
            return TokenOutcome.Unavailable("Google Play 서비스를 사용할 수 없어 토큰을 갱신할 수 없습니다.")
        }

        return try {
            val request = buildAuthorizationRequest(emailHint)
            val result = Identity.getAuthorizationClient(context).authorize(request).await()
            if (result.hasResolution()) {
                tokenStore.invalidateAccessTokenKeepAccount()
                _accountState.value = GoogleAccountState(
                    isConnected = false,
                    email = emailHint,
                    hasPhotosAppendScope = false,
                    statusMessage = "Google 권한 재확인이 필요합니다. 'Google 계정 다시 연결하기'를 눌러 주세요."
                )
                TokenOutcome.NeedsUserConsent(
                    reason = "Google 계정 권한이 만료되었거나 해제되었습니다. 화면에서 계정을 다시 연결해 주세요.",
                    resolutionIntentSender = result.pendingIntent?.intentSender
                )
            } else {
                val token = result.accessToken
                if (token.isNullOrBlank()) {
                    TokenOutcome.Unavailable("Google 인증 토큰을 발급받지 못했습니다.")
                } else {
                    val expiresAt = System.currentTimeMillis() + DEFAULT_ACCESS_TOKEN_TTL_MS
                    val resolvedEmail = emailHint ?: fetchUserEmailSafely(token)
                    tokenStore.saveSession(
                        accessToken = token,
                        email = resolvedEmail,
                        expiresAtEpochMs = expiresAt,
                        grantedAppendScope = true
                    )
                    _accountState.value = GoogleAccountState(
                        isConnected = true,
                        email = resolvedEmail,
                        hasPhotosAppendScope = true,
                        tokenExpiresAtEpochMs = expiresAt,
                        statusMessage = if (resolvedEmail != null) {
                            "$resolvedEmail 계정이 연결되어 있습니다."
                        } else {
                            "Google 포토 백업 계정이 연결되어 있습니다."
                        }
                    )
                    TokenOutcome.Available(token)
                }
            }
        } catch (e: ApiException) {
            SafeLog.w("Auth", "Background token refresh failed code=${e.statusCode}")
            tokenStore.invalidateAccessTokenKeepAccount()
            _accountState.value = _accountState.value.copy(
                isConnected = false,
                statusMessage = "Google 계정 연결 확인이 필요합니다."
            )
            TokenOutcome.NeedsUserConsent("Google 인증이 만료되었습니다. 계정을 다시 연결해 주세요.")
        } catch (e: Exception) {
            SafeLog.e("Auth", "Background token refresh error", e)
            TokenOutcome.Unavailable("네트워크 문제로 인증 토큰을 갱신하지 못했습니다.")
        }
    }

    /**
     * 연결된 Google 계정을 해제하고 기기에 저장된 암호화 토큰을 즉시 삭제한다.
     */
    suspend fun disconnectAccount() {
        val current = tokenStore.loadSession()
        if (current != null && current.accessToken.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, current.accessToken) }
            }
        }
        runCatching {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        }
        tokenStore.clearSession()
        _accountState.value = GoogleAccountState(
            isConnected = false,
            email = null,
            hasPhotosAppendScope = false,
            statusMessage = "계정 연결이 해제되었습니다."
        )
    }

    private suspend fun completeAuthorizationResult(result: AuthorizationResult): InteractiveAuthStep {
        val token = result.accessToken
        if (token.isNullOrBlank()) {
            return InteractiveAuthStep.Failed("Google 인증 토큰을 받지 못했습니다. 다시 시도해 주세요.")
        }

        val grantedScopes = result.grantedScopes ?: emptyList()
        val hasPhotosScope = grantedScopes.isEmpty() || grantedScopes.any {
            it.contains("photoslibrary.appendonly", ignoreCase = true)
        }
        if (!hasPhotosScope) {
            return InteractiveAuthStep.Failed(
                "Google 포토 사진 추가 권한 허용이 필요합니다. 다시 연결할 때 권한 체크박스를 선택해 주세요."
            )
        }

        val email = fetchUserEmailSafely(token) ?: tokenStore.loadConnectedEmailOnly()
        val expiresAt = System.currentTimeMillis() + DEFAULT_ACCESS_TOKEN_TTL_MS

        tokenStore.saveSession(
            accessToken = token,
            email = email,
            expiresAtEpochMs = expiresAt,
            grantedAppendScope = true
        )

        _accountState.value = GoogleAccountState(
            isConnected = true,
            email = email,
            hasPhotosAppendScope = true,
            tokenExpiresAtEpochMs = expiresAt,
            statusMessage = if (email != null) {
                "$email 계정이 연결되어 있습니다."
            } else {
                "Google 포토 계정이 연결되었습니다."
            },
            isOAuthConfiguredHint = true
        )

        return InteractiveAuthStep.Authorized(email)
    }

    private fun buildAuthorizationRequest(accountEmailHint: String?): AuthorizationRequest {
        val scopes = listOf(
            Scope(PHOTOS_APPEND_SCOPE),
            Scope(EMAIL_SCOPE)
        )
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(scopes)

        if (!accountEmailHint.isNullOrBlank()) {
            builder.setAccount(Account(accountEmailHint, "com.google"))
        }
        return builder.build()
    }

    private fun mapApiExceptionToUserStep(e: ApiException): InteractiveAuthStep {
        return when (e.statusCode) {
            CommonStatusCodes.CANCELED, 16, 28433 -> {
                InteractiveAuthStep.Failed("계정 선택이 취소되었습니다.")
            }
            CommonStatusCodes.NETWORK_ERROR -> {
                InteractiveAuthStep.Failed("인터넷 연결이 불안정합니다. Wi-Fi 또는 데이터를 확인해 주세요.")
            }
            CommonStatusCodes.DEVELOPER_ERROR, 28444, 12500 -> {
                // OAuth 클라이언트(SHA-1 / 패키지명)가 아직 Google Cloud Console에 등록되지 않은 상태.
                // 절대 인증 성공을 가장하지 않고 정직하게 안내한다.
                _accountState.value = GoogleAccountState(
                    isConnected = false,
                    email = null,
                    hasPhotosAppendScope = false,
                    statusMessage = "Google 클라우드 앱 등록 전 상태입니다 (휴대폰 폴더 무료 백업 사용 가능).",
                    isOAuthConfiguredHint = false
                )
                InteractiveAuthStep.OAuthClientNotConfigured(
                    "현재 설치된 앱의 서명(SHA-1)이 Google Cloud OAuth 클라이언트에 아직 등록되지 않아 Google 직접 업로드를 사용할 수 없습니다.\n\n지금 바로 '무료 휴대폰 폴더 저장 모드'로 모든 사진과 동영상을 안전하게 백업하실 수 있습니다."
                )
            }
            else -> {
                InteractiveAuthStep.Failed(
                    "Google 계정 연결에 실패했습니다 (코드: ${e.statusCode}). 잠시 후 다시 시도하거나 휴대폰 폴더 저장 모드를 이용해 주세요."
                )
            }
        }
    }

    /**
     * 발급받은 액세스 토큰으로 연결된 이메일 주소만 조회하여 화면 카드에 표시한다 (비밀번호나 연락처 수집 없음).
     */
    private suspend fun fetchUserEmailSafely(accessToken: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(USERINFO_ENDPOINT)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string() ?: return@use null
                json.decodeFromString<UserInfoResponse>(body).email?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    @Serializable
    private data class UserInfoResponse(
        val email: String? = null
    )

    companion object {
        const val PHOTOS_APPEND_SCOPE = BuildConfig.PHOTOS_APPEND_SCOPE
        private const val EMAIL_SCOPE = "email"
        private const val USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v2/userinfo"
        private const val DEFAULT_ACCESS_TOKEN_TTL_MS = 50L * 60L * 1000L // 50분 안전 유효기간
    }
}
