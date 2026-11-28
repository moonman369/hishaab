package `in`.moonman.hishaab.sync.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import expo.modules.kotlin.exception.CodedException

/**
 * Google ID token via AndroidX Credential Manager (SPEC-M010, decision 2026-11-26). The token is requested
 * for the **web** client id (`serverClientId`), which is the audience the backend checks.
 * Errors reach JS as `{code, message}`: CANCELLED | NO_CREDENTIAL | CONFIG_ERROR (R-M010-7).
 * The token itself is returned to JS for the exchange and never logged.
 */
object GoogleSignIn {
    suspend fun idToken(activity: Activity, webClientId: String): Map<String, String> {
        if (webClientId.isBlank()) throw CodedException("CONFIG_ERROR", "no web client id", null)
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()

        val credential = try {
            CredentialManager.create(activity).getCredential(activity, request).credential
        } catch (e: GetCredentialCancellationException) {
            throw CodedException("CANCELLED", "sign-in cancelled", null)
        } catch (e: NoCredentialException) {
            throw CodedException("NO_CREDENTIAL", "no Google account on this phone", null)
        } catch (e: GetCredentialException) {
            // Usually a package/SHA-1/project mismatch (R-M002-2). The type is a constant, safe to show.
            throw CodedException("CONFIG_ERROR", "credential error: ${e.type}", null)
        }

        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw CodedException("CONFIG_ERROR", "unexpected credential type", null)
        }
        val idToken = try {
            GoogleIdTokenCredential.createFrom(credential.data).idToken
        } catch (e: GoogleIdTokenParsingException) {
            throw CodedException("CONFIG_ERROR", "unreadable Google credential", null)
        }
        return mapOf("idToken" to idToken)
    }
}
