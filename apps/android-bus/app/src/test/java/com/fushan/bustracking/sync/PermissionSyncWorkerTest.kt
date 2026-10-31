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
    fun refreshIsNotDueBeforeFourHours() {
        val hour = 60L * 60 * 1000

        assertFalse(PermissionSyncWorker.isRefreshDue(lastSyncedAt = hour, now = 5 * hour - 1))
    }

    @Test
    fun refreshIsDueAtFourHours() {
        val hour = 60L * 60 * 1000

        assertTrue(PermissionSyncWorker.isRefreshDue(lastSyncedAt = hour, now = 5 * hour))
    }

    @Test
    fun refreshIsDueWhenClockMovesBackwards() {
        assertTrue(PermissionSyncWorker.isRefreshDue(lastSyncedAt = 2_000L, now = 1_000L))
    }
}
