package com.seuapp.backup.data.remote

import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

object DriveAuthManager {
    const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"

    suspend fun authorize(context: Context): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
        return Identity.getAuthorizationClient(context).authorize(request).await()
    }

    /** O Google não encontrou este app (pacote + SHA-1) em nenhum projeto do Cloud Console. */
    fun isMissingSetup(error: Throwable) =
        (error as? ApiException)?.statusCode == CommonStatusCodes.DEVELOPER_ERROR

    fun describe(error: Throwable): String = when ((error as? ApiException)?.statusCode) {
        CommonStatusCodes.DEVELOPER_ERROR ->
            "O Google não reconheceu o app. Confira o pacote e a SHA-1 no Google Cloud Console."
        CommonStatusCodes.API_NOT_CONNECTED -> "Este celular precisa do Google Play Services atualizado."
        CommonStatusCodes.NETWORK_ERROR -> "Sem internet. Tente de novo quando houver conexão."
        CommonStatusCodes.CANCELED -> "Autorização cancelada."
        else -> "Não foi possível conectar: ${error.message ?: error.javaClass.simpleName}"
    }
}

/** Entrega o token do Google e o renova quando vence no meio de um backup longo. */
class GoogleTokenProvider(private val context: Context) : TokenProvider {
    private val mutex = Mutex()
    private var cached: String? = null

    override suspend fun token(): String = mutex.withLock {
        cached ?: fetch().also { cached = it }
    }

    override suspend fun invalidate(token: String) = mutex.withLock {
        if (cached == token) {
            cached = null
            withContext(Dispatchers.IO) { runCatching { GoogleAuthUtil.clearToken(context, token) } }
        }
    }

    private companion object {
        val NEEDS_USER = setOf(
            CommonStatusCodes.DEVELOPER_ERROR,
            CommonStatusCodes.SIGN_IN_REQUIRED,
            CommonStatusCodes.API_NOT_CONNECTED
        )
    }

    private suspend fun fetch(): String {
        val result = try {
            DriveAuthManager.authorize(context)
        } catch (e: ApiException) {
            if (e.statusCode in NEEDS_USER) {
                throw DriveAuthException(DriveAuthManager.describe(e))
            }
            throw TransientDriveException(DriveAuthManager.describe(e), e)
        }
        if (result.hasResolution()) throw DriveAuthException()
        return result.accessToken ?: throw DriveAuthException()
    }
}
