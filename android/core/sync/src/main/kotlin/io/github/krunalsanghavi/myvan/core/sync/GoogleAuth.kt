package io.github.krunalsanghavi.myvan.core.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google's own authorization (Play services), scope `drive.appdata` only. Play services keeps and renews the
 * token, so there is no hourly sign-in like the web app's. No client ID in the app: Google matches this app's
 * package name and signing certificate to the Android OAuth client in the owner's Google Cloud project.
 */
object GoogleAuth {
    const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"

    sealed interface Outcome {
        data class Token(val value: String) : Outcome
        /** Google needs to ask the owner (first sign-in, or access was removed). Only an Activity can show it. */
        data class Ask(val intent: PendingIntent) : Outcome
    }

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    suspend fun authorize(context: Context): Outcome {
        val r = Identity.getAuthorizationClient(context).authorize(request()).await()
        val pi = r.pendingIntent
        return if (r.hasResolution() && pi != null) Outcome.Ask(pi) else Outcome.Token(r.accessToken ?: throw SyncError("Google didn't give access to Drive. Try signing in again."))
    }

    /** After the owner answered Google's screen. */
    fun result(context: Context, data: Intent?): String? = runCatching {
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data).accessToken
    }.getOrNull()

    /** A token for background syncs; null when the owner must sign in again. */
    suspend fun silentToken(context: Context): String? = (authorize(context) as? Outcome.Token)?.value

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { k ->
        addOnSuccessListener { k.resume(it) }
        addOnFailureListener { k.resumeWithException(it) }
        addOnCanceledListener { k.cancel() }
    }
}
