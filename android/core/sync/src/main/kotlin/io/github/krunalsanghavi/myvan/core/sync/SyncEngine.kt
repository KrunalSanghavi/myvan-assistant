package io.github.krunalsanghavi.myvan.core.sync

/** The cloud copy: Google Drive's hidden app folder, or a fake in tests. */
interface Cloud {
    /** The file's id, its revision and its text, or nulls when there is no file yet. */
    data class File(val id: String?, val revision: String?, val text: String?)

    suspend fun read(): File

    /** The current revision of [id], to notice another device writing in the meantime. */
    suspend fun revision(id: String): String?

    suspend fun write(id: String?, text: String)
}

/** This phone's synced data. */
interface LocalData {
    suspend fun snapshot(): SyncCopy

    /** Saves the merged copy. Returns how many drives were new here. */
    suspend fun apply(merged: SyncCopy, before: SyncCopy): Int
}

/**
 * Port of `syncNow` (section 4): read the cloud copy, merge it in, and write it back if anything changed.
 * Just before writing it re-reads the file's revision; if another device wrote in the meantime it merges
 * again. The merge gives the same answer however often it runs, so a lost race heals on the next sync.
 */
class SyncEngine(
    private val local: LocalData,
    private val cloud: Cloud,
    private val passphrase: () -> String?,
    private val appVersion: String,
    private val clock: () -> Long,
) {
    data class Result(val drivesAdded: Int, val wrote: Boolean)

    suspend fun sync(replace: Boolean = false): Result {
        val pass = passphrase()
        var added = 0
        repeat(3) {
            val file = cloud.read()
            val remote = if (file.text != null && !replace) SyncFormat.open(file.text, pass) else SyncCopy.EMPTY
            val before = local.snapshot()
            val merged = SyncFormat.merge(before, remote)
            added += local.apply(merged, before)
            val same = file.text != null && !replace && remote.sealed == !pass.isNullOrEmpty() && SyncFormat.canon(merged) == SyncFormat.canon(remote)
            if (same) return Result(added, wrote = false)
            if (file.id != null && cloud.revision(file.id) != file.revision) return@repeat   // another device wrote: merge again
            cloud.write(file.id, SyncFormat.seal(merged, pass, appVersion, java.time.Instant.ofEpochMilli(clock()).toString()))
            return Result(added, wrote = true)
        }
        throw SyncError("Another device kept changing the copy in Google Drive. Try again in a minute.")
    }
}
