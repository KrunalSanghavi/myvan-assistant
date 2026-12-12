package io.github.krunalsanghavi.myvan.core.domain

import kotlinx.coroutines.flow.StateFlow

/** What Settings shows about cloud sync (the owner's own Google Drive). */
data class SyncState(
    val account: String? = null,
    val busy: Boolean = false,
    val lastSync: Long? = null,
    val message: String? = null,
    val warn: Boolean = false,
    /** The Drive copy needs a passphrase this phone doesn't have (or has wrong). */
    val locked: Boolean = false,
    /** Offer to replace the Drive copy with this phone's data (it is damaged or can't be unlocked). */
    val canReplace: Boolean = false,
    val hasPassphrase: Boolean = false,
)

/** Sync controls for the screens. Signing in needs an Activity, so the app does that part. */
interface CloudSync {
    val state: StateFlow<SyncState>
    fun syncNow()
    fun replaceCloudCopy()
    fun setPassphrase(pass: String?)
    fun signOut()
}
