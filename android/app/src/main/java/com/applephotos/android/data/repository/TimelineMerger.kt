package com.applephotos.android.data.repository

import com.applephotos.android.data.local.LocalLinkEntity
import com.applephotos.android.data.local.ServerAssetEntity
import com.applephotos.android.model.DeletePlan
import com.applephotos.android.model.LocalMediaItem
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.TimelineFilter
import com.applephotos.android.model.UnifiedPhoto
import kotlin.math.abs

object TimelineMerger {

    /**
     * Merges Mac `.photoslibrary` server assets with Android `MediaStore` local items into one deduplicated timeline.
     * Matching order:
     *  1. Explicit upload/download mapping in `LocalLinkEntity` (`serverId <-> localMediaId`)
     *  2. Heuristic match: identical normalized filename + capture timestamp within ±3s (+ matching mediaType)
     */
    fun merge(
        serverAssets: List<ServerAssetEntity>,
        localItems: List<LocalMediaItem>,
        explicitLinks: List<LocalLinkEntity>,
        sortDirection: SortDirection = SortDirection.NEWEST_TOP,
        filter: TimelineFilter = TimelineFilter.ALL
    ): List<UnifiedPhoto> {
        val localById = localItems.associateBy { it.localId }
        val linkByServerId = explicitLinks.associateBy { it.serverId }
        val consumedLocalIds = HashSet<Long>(explicitLinks.size)

        // Index local items by lowercase filename for fast O(1) candidate lookup
        val localByFilename = HashMap<String, MutableList<LocalMediaItem>>()
        for (loc in localItems) {
            localByFilename.getOrPut(normalizeFilename(loc.filename)) { mutableListOf() }.add(loc)
        }

        val merged = ArrayList<UnifiedPhoto>(serverAssets.size + localItems.size)

        for (srv in serverAssets) {
            val isVideo = srv.mediaType == "video"
            var matchedLocal: LocalMediaItem? = null

            val explicit = linkByServerId[srv.id]
            if (explicit != null) {
                matchedLocal = localById[explicit.localMediaId]
            }

            if (matchedLocal == null) {
                val candidates = localByFilename[normalizeFilename(srv.filename)]
                if (candidates != null) {
                    matchedLocal = candidates.firstOrNull { cand ->
                        !consumedLocalIds.contains(cand.localId) &&
                            cand.isVideo == isVideo &&
                            abs(cand.createdAt - srv.createdAt) <= 3_000L
                    }
                }
            }

            val subtypes = srv.subtypesCsv.split(',').filter { it.isNotBlank() }.toSet()
            val scenes = srv.sceneLabelsCsv.split(',').filter { it.isNotBlank() }

            if (matchedLocal != null) {
                consumedLocalIds.add(matchedLocal.localId)
                merged.add(
                    UnifiedPhoto(
                        uid = "srv:${srv.id}",
                        serverId = srv.id,
                        localId = matchedLocal.localId,
                        localContentUri = matchedLocal.contentUri,
                        storageState = StorageState.SYNCED_BOTH,
                        filename = srv.filename,
                        isVideo = isVideo,
                        isLivePhoto = "livePhoto" in subtypes,
                        isScreenshot = "screenshot" in subtypes,
                        isPanorama = "panorama" in subtypes,
                        isSelfie = "selfie" in subtypes,
                        isFavorite = srv.isFavorite,
                        width = if (srv.width > 0) srv.width else matchedLocal.width,
                        height = if (srv.height > 0) srv.height else matchedLocal.height,
                        createdAt = srv.createdAt,
                        durationMs = if (srv.durationMs > 0) srv.durationMs else matchedLocal.durationMs,
                        fileSize = if (srv.fileSize > 0) srv.fileSize else matchedLocal.fileSize,
                        localFileSize = matchedLocal.fileSize,
                        latitude = srv.latitude,
                        longitude = srv.longitude,
                        locationName = srv.locationName,
                        cameraMake = srv.cameraMake,
                        cameraModel = srv.cameraModel,
                        sceneLabels = scenes,
                        localBucketName = matchedLocal.bucketName
                    )
                )
            } else {
                merged.add(
                    UnifiedPhoto(
                        uid = "srv:${srv.id}",
                        serverId = srv.id,
                        localId = null,
                        localContentUri = null,
                        storageState = StorageState.SERVER_ONLY,
                        filename = srv.filename,
                        isVideo = isVideo,
                        isLivePhoto = "livePhoto" in subtypes,
                        isScreenshot = "screenshot" in subtypes,
                        isPanorama = "panorama" in subtypes,
                        isSelfie = "selfie" in subtypes,
                        isFavorite = srv.isFavorite,
                        width = srv.width,
                        height = srv.height,
                        createdAt = srv.createdAt,
                        durationMs = srv.durationMs,
                        fileSize = srv.fileSize,
                        localFileSize = 0L,
                        latitude = srv.latitude,
                        longitude = srv.longitude,
                        locationName = srv.locationName,
                        cameraMake = srv.cameraMake,
                        cameraModel = srv.cameraModel,
                        sceneLabels = scenes
                    )
                )
            }
        }

        // Add remaining unuploaded local Android photos
        for (loc in localItems) {
            if (consumedLocalIds.contains(loc.localId)) continue
            val isScreenshot = loc.bucketName.contains("screenshot", ignoreCase = true) ||
                loc.filename.contains("screenshot", ignoreCase = true)
            merged.add(
                UnifiedPhoto(
                    uid = "loc:${loc.localId}",
                    serverId = null,
                    localId = loc.localId,
                    localContentUri = loc.contentUri,
                    storageState = StorageState.LOCAL_ONLY,
                    filename = loc.filename,
                    isVideo = loc.isVideo,
                    isLivePhoto = false,
                    isScreenshot = isScreenshot,
                    isPanorama = false,
                    isSelfie = false,
                    isFavorite = false,
                    width = loc.width,
                    height = loc.height,
                    createdAt = loc.createdAt,
                    durationMs = loc.durationMs,
                    fileSize = loc.fileSize,
                    localFileSize = loc.fileSize,
                    localBucketName = loc.bucketName
                )
            )
        }

        val filtered = when (filter) {
            TimelineFilter.ALL -> merged
            TimelineFilter.SERVER -> merged.filter { it.storageState != StorageState.LOCAL_ONLY }
            TimelineFilter.LOCAL_UNUPLOADED -> merged.filter { it.storageState == StorageState.LOCAL_ONLY }
        }

        return when (sortDirection) {
            SortDirection.NEWEST_TOP -> filtered.sortedWith(compareByDescending<UnifiedPhoto> { it.createdAt }.thenBy { it.uid })
            SortDirection.NEWEST_BOTTOM -> filtered.sortedWith(compareBy<UnifiedPhoto> { it.createdAt }.thenBy { it.uid })
        }
    }

    /**
     * Builds a data-loss-safe dual-deletion plan:
     * - "안드로이드 기기에서만 삭제" only targets SYNCED_BOTH items (server retains a full copy),
     *   protecting LOCAL_ONLY (unuploaded) items from accidental permanent loss.
     * - "서버와 안드로이드 모두 삭제 (완전 삭제)" targets both server IDs and all local URIs,
     *   surfacing an explicit count when unuploaded local items are included.
     */
    fun buildDeletePlan(selected: List<UnifiedPhoto>): DeletePlan {
        val deviceOnlyTargets = selected.filter {
            it.storageState == StorageState.SYNCED_BOTH && !it.localContentUri.isNullOrBlank()
        }
        val unuploadedLocals = selected.filter { it.storageState == StorageState.LOCAL_ONLY }
        val bytesFreed = deviceOnlyTargets.sumOf { it.localFileSize }

        val serverIds = selected.mapNotNull { it.serverId }
        val localUris = selected.mapNotNull { it.localContentUri }
        val localIds = selected.mapNotNull { it.localId }

        return DeletePlan(
            totalSelectedCount = selected.size,
            deviceOnlyTargets = deviceOnlyTargets,
            deviceOnlyProtectedLocalCount = unuploadedLocals.size,
            deviceOnlyBytesFreed = bytesFreed,
            deleteEverywhereServerIds = serverIds,
            deleteEverywhereLocalUris = localUris,
            deleteEverywhereLocalIds = localIds,
            deleteEverywhereUnuploadedCount = unuploadedLocals.size
        )
    }

    private fun normalizeFilename(name: String): String = name.trim().lowercase()
}
