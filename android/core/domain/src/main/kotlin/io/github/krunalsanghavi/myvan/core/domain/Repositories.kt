package io.github.krunalsanghavi.myvan.core.domain

import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import kotlinx.coroutines.flow.Flow

/** Saved drives, newest first. */
interface DriveRepository {
    val drives: Flow<List<DriveSummary>>
    suspend fun add(drive: DriveSummary)
}

/** The drive in progress, saved now and then so a killed app loses at most 30 seconds. */
interface CheckpointStore {
    suspend fun load(): ActiveDrive?
    suspend fun save(drive: ActiveDrive)
    suspend fun clear()
}
