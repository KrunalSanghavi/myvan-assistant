package io.github.krunalsanghavi.myvan.core.sync

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.krunalsanghavi.myvan.core.data.MyVanDatabase
import io.github.krunalsanghavi.myvan.core.domain.CloudSync
import io.github.krunalsanghavi.myvan.core.domain.SyncState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Cloud sync to the owner's own Google Drive (section 4). Runs at drive end, on opening the app and every
 * 15 minutes, only with a network and only after the owner signed in. It never touches the adapter, so it
 * runs while recording too. Nothing is sent until the owner signs in.
 */
object SyncController : CloudSync {
    private const val TAG = "MyVanSync"
    private const val SOON = "myvan-sync-soon"
    private const val PERIODIC = "myvan-sync-periodic"

    private lateinit var app: Context
    private lateinit var db: MyVanDatabase
    private lateinit var appVersion: String
    private lateinit var pass: Passphrase
    private val prefs by lazy { app.getSharedPreferences("myvan-sync", Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val _state = MutableStateFlow(SyncState())
    override val state: StateFlow<SyncState> = _state

    fun init(context: Context, database: MyVanDatabase, version: String) {
        app = context.applicationContext
        db = database
        appVersion = version
        pass = Passphrase(app)
        _state.value = SyncState(account = prefs.getString("account", null), lastSync = prefs.getLong("lastSync", 0).takeIf { it > 0 }, hasPassphrase = pass.get() != null)
        if (signedIn) schedulePeriodic()
    }

    private val signedIn get() = prefs.getString("account", null) != null

    /**
     * Signing in, started from Settings. If Google needs to ask the owner, [ask] shows its screen and the
     * Activity calls [finishSignIn] with the answer.
     */
    fun signIn(ask: (PendingIntent) -> Unit) {
        _state.update { it.copy(busy = true, message = null, warn = false) }
        scope.launch {
            try {
                when (val o = GoogleAuth.authorize(app)) {
                    is GoogleAuth.Outcome.Ask -> scope.launch(Dispatchers.Main) { ask(o.intent) }
                    is GoogleAuth.Outcome.Token -> afterToken(o.value)
                }
            } catch (e: Exception) {
                Log.w(TAG, "sign-in failed", e)
                _state.update { it.copy(busy = false, warn = true, message = "Google sign-in didn't finish. Check that this phone is online and has Google Play services, then try again.") }
            }
        }
    }

    fun finishSignIn(data: android.content.Intent?) {
        val token = GoogleAuth.result(app, data)
        if (token == null) { _state.update { it.copy(busy = false, warn = true, message = "Google sign-in was cancelled. Nothing was synced.") }; return }
        scope.launch { afterToken(token) }
    }

    private suspend fun afterToken(token: String) {
        val email = try { DriveAppData { token }.who() } catch (e: Exception) {
            _state.update { it.copy(busy = false, warn = true, message = "Signed in, but Google Drive didn't answer. Try again in a moment.") }
            return
        }
        prefs.edit().putString("account", email.ifEmpty { "your Google account" }).apply()
        _state.update { it.copy(account = prefs.getString("account", null), busy = false) }
        schedulePeriodic()
        run(manual = true)
    }

    override fun syncNow() { scope.launch { run(manual = true) } }

    override fun replaceCloudCopy() { scope.launch { run(manual = true, replace = true) } }

    override fun setPassphrase(pass: String?) {
        this.pass.set(pass)
        _state.update { it.copy(hasPassphrase = !pass.isNullOrEmpty(), locked = false) }
        syncNow()
    }

    override fun signOut() {
        scope.launch {
            lock.withLock {
                runCatching { GoogleAuth.silentToken(app) }.getOrNull()?.let { DriveAppData.revoke(it) }
                prefs.edit().clear().apply()
                pass.set(null)
                WorkManager.getInstance(app).cancelUniqueWork(PERIODIC)
                WorkManager.getInstance(app).cancelUniqueWork(SOON)
                _state.value = SyncState(message = "Signed out. Your data on this phone is unchanged, and the copy in Google Drive stays there.")
            }
        }
    }

    /** After a drive is saved or data changes: sync shortly, once there is a network. */
    fun soon() {
        if (!::app.isInitialized || !signedIn) return
        val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setInitialDelay(10, TimeUnit.SECONDS).build()
        WorkManager.getInstance(app).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, req)
    }

    private val online get() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun schedulePeriodic() {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    internal suspend fun run(manual: Boolean, replace: Boolean = false) = lock.withLock {
        if (!signedIn) return@withLock
        _state.update { it.copy(busy = true, message = null, warn = false, canReplace = false) }
        val token = try { GoogleAuth.silentToken(app) } catch (e: Exception) { null }
        if (token == null) {
            _state.update { it.copy(busy = false, warn = true, message = "Google needs you to sign in again. Tap Sign in with Google.") }
            return@withLock
        }
        try {
            val r = SyncEngine(RoomLocalData(db), DriveAppData { token }, pass::get, appVersion, System::currentTimeMillis).sync(replace)
            val now = System.currentTimeMillis()
            prefs.edit().putLong("lastSync", now).apply()
            _state.update {
                it.copy(busy = false, lastSync = now, locked = false, message = if (r.drivesAdded > 0) "Synced. Added ${r.drivesAdded} drive${if (r.drivesAdded == 1) "" else "s"} from your other devices." else null)
            }
        } catch (e: SyncError) {
            _state.update { it.copy(busy = false, warn = true, message = e.friendly, locked = e.locked, canReplace = e.reset) }
        } catch (e: IOException) {
            Log.w(TAG, "sync failed", e)
            _state.update { it.copy(busy = false, warn = manual, message = if (manual) "Google Drive didn't answer. Check the connection and try again. Your data on this phone is safe." else it.message) }
        }
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        SyncController.run(manual = false)
        return Result.success()
    }
}
