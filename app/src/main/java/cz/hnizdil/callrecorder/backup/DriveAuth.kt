package cz.hnizdil.callrecorder.backup

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest.ResourceParameter
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Přístup k Disku pro práci na pozadí. */
interface DriveAuth {
    /** Platný přístupový token; null, když musí uživatel přístup znovu potvrdit. */
    suspend fun token(account: String): String?
    /** Zahodí token, který Disk odmítl, ať příště nepřijde tentýž. */
    suspend fun clear(token: String)
}

sealed interface SignIn {
    /** [pickedId] = složka vybraná v okně Googlu, když se vybírala. */
    class Granted(val token: String, val pickedId: String? = null) : SignIn
    class NeedsConsent(val intent: PendingIntent) : SignIn
}

/** Tokeny vydává, obnovuje a uchovává Google Play services; aplikace je nikam neukládá. */
class GoogleDriveAuth(context: Context) : DriveAuth {
    private val client = Identity.getAuthorizationClient(context)

    override suspend fun token(account: String): String? = (signIn(account) as? SignIn.Granted)?.token

    override suspend fun clear(token: String) {
        // Když to nevyjde, další pokus nejvýš znovu skončí odmítnutím.
        runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }
    }

    /** Prázdný [account] nechá výběr účtu na uživateli. */
    suspend fun signIn(account: String = ""): SignIn {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_FILE)))
            .apply {
                if (account.isNotEmpty()) setAccount(Account(account, "com.google")) else setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            }
            .build()
        return explain { client.authorize(request).await().toSignIn() }
    }

    /** Okno Googlu pro výběr složky. Aplikace tím dostane přístup jen k té vybrané. */
    suspend fun pickFolder(account: String): SignIn {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_FILE)))
            .setAccount(Account(account, "com.google"))
            .setOptOutIncludingGrantedScopes(true)
            .setPrompt(AuthorizationRequest.Prompt.CONSENT)
            .addResourceParameter(ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
            .addResourceParameter(ResourceParameter.PICKER_ALLOW_FOLDER_SELECTION, "true")
            .addResourceParameter(ResourceParameter.PICKER_MIMETYPES, DriveClient.FOLDER_TYPE)
            .build()
        return explain { client.authorize(request).await().toSignIn() }
    }

    /** Výsledek okna se souhlasem nebo s výběrem složky. */
    suspend fun finish(data: Intent?): SignIn.Granted = explain {
        client.getAuthorizationResultFromIntent(data).toSignIn() as? SignIn.Granted ?: throw ServiceException.Rejected(UNFINISHED)
    }

    private fun AuthorizationResult.toSignIn(): SignIn {
        val consent = pendingIntent
        if (hasResolution() && consent != null) return SignIn.NeedsConsent(consent)
        val picked = tokenResponseParams?.getString("picked_file_ids")?.substringBefore(',')?.trim()?.ifEmpty { null }
        return SignIn.Granted(accessToken ?: throw ServiceException.Rejected(tr("Google nevydal přístup k Disku")), picked)
    }

    private suspend fun <T> explain(block: suspend () -> T): T = try {
        block()
    } catch (e: ApiException) {
        throw signInProblem(e.statusCode, e.message)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    private companion object {
        const val DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    }
}

private val UNFINISHED: String get() = tr("Přihlášení se nedokončilo. Když se okno zavřelo samo, zkontrolujte projekt Google")

/** Co uživateli říct k chybě přihlášení od Google Play services. */
internal fun signInProblem(statusCode: Int, details: String?): ServiceException = when {
    // Play services neznámou aplikaci hlásí pod obecným kódem 8, důvod je jen v textu.
    statusCode == CommonStatusCodes.DEVELOPER_ERROR || "UNREGISTERED_ON_API_CONSOLE" in details.orEmpty() ->
        ServiceException.Rejected(tr("Google tuto aplikaci nezná. Založte projekt Google podle návodu, nebo v něm opravte název balíčku a otisk SHA-1"))
    // Takhle může skončit zavřené okno i chybně založený projekt.
    statusCode == CommonStatusCodes.CANCELED -> ServiceException.Rejected(UNFINISHED)
    statusCode == CommonStatusCodes.NETWORK_ERROR || statusCode == CommonStatusCodes.TIMEOUT ->
        ServiceException.Temporary(tr("Spojení s Googlem se přerušilo"))
    statusCode == CommonStatusCodes.INTERNAL_ERROR ->
        ServiceException.Temporary(tr("Google přihlášení nedokončil. Zkuste to za chvíli; když to nepomůže, zkontrolujte projekt Google"))
    else -> ServiceException.Rejected(tr("Přihlášení ke Googlu selhalo ({0})", statusCode))
}

/** Vypršelý token jednou obnoví; celé [block] jde bezpečně opakovat. */
suspend fun <T> DriveAuth.withToken(account: String, block: suspend (String) -> T): T {
    val token = token(account) ?: throw ServiceException.SignedOut()
    return try {
        block(token)
    } catch (e: ServiceException.SignedOut) {
        clear(token)
        block(token(account) ?: throw e)
    }
}
