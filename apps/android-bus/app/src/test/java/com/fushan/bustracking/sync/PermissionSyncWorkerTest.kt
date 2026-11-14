package com.fushan.bustracking.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionSyncWorkerTest {
    @Test
    fun refreshIsDueWhenNoSnapshotHasBeenDownloaded() {
        assertTrue(PermissionSyncWorker.isRefreshDue(lastSyncedAt = null, now = 1_000L))
    }

    @Test
    fun refreshIsNotDueBeforeFifteenMinutes() {
        val minute = 60_000L

        assertFalse(PermissionSyncWorker.isRefreshDue(lastSyncedAt = minute, now = 16 * minute - 1))
    }

    @Test
    fun refreshIsDueAtFifteenMinutes() {
        val minute = 60_000L

        assertTrue(PermissionSyncWorker.isRefreshDue(lastSyncedAt = minute, now = 16 * minute))
    }

    @Test
    fun refreshIsDueWhenClockMovesBackwards() {
        assertTrue(PermissionSyncWorker.isRefreshDue(lastSyncedAt = 2_000L, now = 1_000L))
    }
}
