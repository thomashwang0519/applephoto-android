package com.applephotos.android

import com.applephotos.android.data.local.LocalLinkEntity
import com.applephotos.android.data.local.ServerAssetEntity
import com.applephotos.android.data.repository.TimelineMerger
import com.applephotos.android.model.LocalMediaItem
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.TimelineFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineMergerAndDeletePlanTest {

    private fun serverAsset(
        id: String,
        filename: String,
        createdAt: Long,
        fileSize: Long = 4_000_000L
    ) = ServerAssetEntity(
        id = id,
        filename = filename,
        mediaType = "image",
        subtypesCsv = "livePhoto",
        width = 4032,
        height = 3024,
        createdAt = createdAt,
        modifiedAt = createdAt,
        durationMs = 0L,
        fileSize = fileSize,
        isFavorite = true,
        latitude = null,
        longitude = null,
        locationName = "서울",
        cameraMake = "Apple",
        cameraModel = "iPhone 15 Pro",
        sceneLabelsCsv = "바다,여행"
    )

    private fun localItem(
        localId: Long,
        filename: String,
        createdAt: Long,
        fileSize: Long = 3_500_000L
    ) = LocalMediaItem(
        localId = localId,
        contentUri = "content://media/external/images/media/$localId",
        filename = filename,
        isVideo = false,
        width = 4032,
        height = 3024,
        createdAt = createdAt,
        durationMs = 0L,
        fileSize = fileSize,
        bucketName = "Camera"
    )

    @Test
    fun `merges server and local items without duplicating uploaded or matching photos`() {
        val srv1 = serverAsset("UUID-1/L0/001", "IMG_0001.HEIC", createdAt = 1_700_000_000_000L)
        val srv2 = serverAsset("UUID-2/L0/001", "IMG_0002.JPG", createdAt = 1_700_000_100_000L)

        // loc1 is explicitly linked via upload record even though filename differs
        val loc1 = localItem(101L, "PXL_UPLOADED.JPG", createdAt = 1_699_000_000_000L, fileSize = 5_000_000L)
        // loc2 matches srv2 by filename + timestamp heuristic (±2s)
        val loc2 = localItem(102L, "img_0002.jpg", createdAt = 1_700_000_101_500L, fileSize = 2_000_000L)
        // loc3 is a brand-new local Android photo not uploaded yet
        val loc3 = localItem(103L, "PXL_NEW_LOCAL.JPG", createdAt = 1_700_000_200_000L, fileSize = 6_000_000L)

        val links = listOf(
            LocalLinkEntity(
                serverId = srv1.id,
                localMediaId = 101L,
                localUri = loc1.contentUri,
                filename = loc1.filename,
                fileSize = loc1.fileSize
            )
        )

        val merged = TimelineMerger.merge(
            serverAssets = listOf(srv1, srv2),
            localItems = listOf(loc1, loc2, loc3),
            explicitLinks = links,
            sortDirection = SortDirection.NEWEST_TOP,
            filter = TimelineFilter.ALL
        )

        // Should contain 3 unified items (not 5!) sorted newest-first
        assertEquals(3, merged.size)
        assertEquals(StorageState.LOCAL_ONLY, merged[0].storageState)
        assertEquals(103L, merged[0].localId)

        assertEquals(StorageState.SYNCED_BOTH, merged[1].storageState)
        assertEquals("UUID-2/L0/001", merged[1].serverId)
        assertEquals(102L, merged[1].localId)

        assertEquals(StorageState.SYNCED_BOTH, merged[2].storageState)
        assertEquals("UUID-1/L0/001", merged[2].serverId)
        assertEquals(101L, merged[2].localId)

        // Apple bottom-start ordering reverses chronological direction
        val bottomSorted = TimelineMerger.merge(
            serverAssets = listOf(srv1, srv2),
            localItems = listOf(loc1, loc2, loc3),
            explicitLinks = links,
            sortDirection = SortDirection.NEWEST_BOTTOM
        )
        assertEquals(103L, bottomSorted.last().localId)
    }

    @Test
    fun `dual delete plan protects unuploaded local items on device-only delete and deletes all on full delete`() {
        val srvOnly = serverAsset("SRV-ONLY", "IMG_SRV.HEIC", 1_000L)
        val srvSynced = serverAsset("SRV-SYNCED", "IMG_SYNC.JPG", 2_000L)
        val locSynced = localItem(201L, "IMG_SYNC.JPG", 2_000L, fileSize = 8_000_000L)
        val locUnuploaded = localItem(202L, "PXL_UNUPLOADED.JPG", 3_000L, fileSize = 12_000_000L)

        val unified = TimelineMerger.merge(
            serverAssets = listOf(srvOnly, srvSynced),
            localItems = listOf(locSynced, locUnuploaded),
            explicitLinks = emptyList()
        )
        assertEquals(3, unified.size)

        // Mixed selection: 1 SERVER_ONLY + 1 SYNCED_BOTH + 1 LOCAL_ONLY
        val plan = TimelineMerger.buildDeletePlan(unified)
        assertTrue(plan.canDeleteFromDeviceOnly)
        // Device-only delete MUST only remove locSynced (201L) and protect locUnuploaded (202L)
        assertEquals(1, plan.deviceOnlyTargets.size)
        assertEquals(201L, plan.deviceOnlyTargets.first().localId)
        assertEquals(8_000_000L, plan.deviceOnlyBytesFreed)
        assertEquals(1, plan.deviceOnlyProtectedLocalCount)

        // Full delete ("서버와 안드로이드 모두 삭제") targets both server IDs and both local URIs
        assertEquals(listOf("SRV-SYNCED", "SRV-ONLY").toSet(), plan.deleteEverywhereServerIds.toSet())
        assertEquals(setOf(201L, 202L), plan.deleteEverywhereLocalIds.toSet())
        assertEquals(1, plan.deleteEverywhereUnuploadedCount)

        // Selecting ONLY unuploaded local photo disables "device-only delete" to prevent accidental data loss
        val onlyUnuploadedPlan = TimelineMerger.buildDeletePlan(
            unified.filter { it.storageState == StorageState.LOCAL_ONLY }
        )
        assertFalse(onlyUnuploadedPlan.canDeleteFromDeviceOnly)
        assertEquals(1, onlyUnuploadedPlan.deviceOnlyProtectedLocalCount)
        assertEquals(1, onlyUnuploadedPlan.deleteEverywhereUnuploadedCount)
    }
}
