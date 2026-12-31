package com.applephotos.android.data.local

import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.applephotos.android.model.LocalMediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

class LocalMediaManager(private val context: Context) {

    private val defaultIncludedBuckets = setOf(
        "camera",
        "screenshots",
        "pictures",
        "movies",
        "macphotos",
        "dcim"
    )

    fun observeChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        val resolver = context.contentResolver
        runCatching {
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        }
        trySend(Unit)
        awaitClose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }

    suspend fun queryLocalMedia(includeAllFolders: Boolean): List<LocalMediaItem> = withContext(Dispatchers.IO) {
        val results = ArrayList<LocalMediaItem>()
        queryCollection(
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
            includeAllFolders = includeAllFolders,
            into = results
        )
        queryCollection(
            collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
            includeAllFolders = includeAllFolders,
            into = results
        )
        results
    }

    private fun queryCollection(
        collectionUri: Uri,
        isVideo: Boolean,
        includeAllFolders: Boolean,
        into: MutableList<LocalMediaItem>
    ) {
        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
        )
        if (isVideo) {
            projection.add(MediaStore.Video.VideoColumns.DURATION)
        }

        val sortOrder = "${MediaStore.MediaColumns.DATE_TAKEN} DESC"
        runCatching {
            context.contentResolver.query(
                collectionUri,
                projection.toTypedArray(),
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                val takenCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val durCol = if (isVideo) cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION) else -1

                while (cursor.moveToNext()) {
                    val bucket = cursor.getString(bucketCol) ?: ""
                    if (!includeAllFolders && bucket.isNotBlank() && bucket.lowercase() !in defaultIncludedBuckets) {
                        continue
                    }
                    val id = cursor.getLong(idCol)
                    val filename = cursor.getString(nameCol) ?: "IMG_$id"
                    val width = cursor.getInt(wCol)
                    val height = cursor.getInt(hCol)
                    val taken = cursor.getLong(takenCol)
                    val addedSec = cursor.getLong(addedCol)
                    val createdAt = if (taken > 0L) taken else (addedSec * 1000L)
                    val size = cursor.getLong(sizeCol)
                    val duration = if (durCol >= 0) cursor.getLong(durCol) else 0L
                    val contentUri = ContentUris.withAppendedId(collectionUri, id).toString()

                    into.add(
                        LocalMediaItem(
                            localId = id,
                            contentUri = contentUri,
                            filename = filename,
                            isVideo = isVideo,
                            width = width,
                            height = height,
                            createdAt = createdAt,
                            durationMs = duration,
                            fileSize = size,
                            bucketName = bucket
                        )
                    )
                }
            }
        }
    }

    data class SavedLocalFile(
        val localId: Long,
        val contentUri: String,
        val bytesWritten: Long
    )

    suspend fun saveStreamToMediaStore(
        filename: String,
        isVideo: Boolean,
        createdAtMs: Long,
        mimeTypeHint: String?,
        inputStream: InputStream
    ): SavedLocalFile = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val ext = filename.substringAfterLast('.', if (isVideo) "mp4" else "jpg").lowercase()
        val mime = mimeTypeHint
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: if (isVideo) "video/mp4" else "image/jpeg"

        val collection = if (isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relPath = if (isVideo) {
            "${Environment.DIRECTORY_MOVIES}/MacPhotos"
        } else {
            "${Environment.DIRECTORY_PICTURES}/MacPhotos"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.DATE_TAKEN, createdAtMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val targetUri = resolver.insert(collection, values)
            ?: error("기기 갤러리에 파일을 생성하지 못했습니다.")

        var written = 0L
        try {
            resolver.openOutputStream(targetUri)?.use { out ->
                val buf = ByteArray(65_536)
                while (true) {
                    val read = inputStream.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    written += read
                }
            } ?: error("출력 스트림을 열 수 없습니다.")

            val finalizeValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(targetUri, finalizeValues, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(targetUri, null, null) }
            throw e
        }

        val localId = ContentUris.parseId(targetUri)
        SavedLocalFile(
            localId = localId,
            contentUri = targetUri.toString(),
            bytesWritten = written
        )
    }

    suspend fun saveStreamToShareCache(
        filename: String,
        inputStream: InputStream
    ): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val cleanName = filename.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, cleanName)
        file.outputStream().use { out ->
            inputStream.copyTo(out, bufferSize = 65_536)
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    /**
     * On Android 11+ (API 30+), creates the system permanent deletion request PendingIntent.
     * On Android 10 (API 29), deletes directly via ContentResolver and returns null when done.
     */
    suspend fun deleteOrRequestSystemConfirmation(uriStrings: List<String>): PendingIntent? =
        withContext(Dispatchers.IO) {
            val uris = uriStrings.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
            if (uris.isEmpty()) return@withContext null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                MediaStore.createDeleteRequest(context.contentResolver, uris)
            } else {
                for (u in uris) {
                    runCatching { context.contentResolver.delete(u, null, null) }
                }
                null
            }
        }

    data class PickedUriMeta(
        val filename: String,
        val isVideo: Boolean,
        val fileSize: Long,
        val createdAtMs: Long,
        val localMediaId: Long?
    )

    fun inspectUri(uri: Uri): PickedUriMeta {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "image/jpeg"
        val isVideo = mime.startsWith("video/")
        var name = "UPLOAD_${System.currentTimeMillis()}.${if (isVideo) "mp4" else "jpg"}"
        var size = -1L
        var taken = System.currentTimeMillis()

        runCatching {
            resolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_TAKEN
                ),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val tIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                    if (nIdx >= 0 && !c.isNull(nIdx)) name = c.getString(nIdx)
                    if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                    if (tIdx >= 0 && !c.isNull(tIdx)) {
                        val v = c.getLong(tIdx)
                        if (v > 0L) taken = v
                    }
                }
            }
        }

        val parsedId = runCatching { ContentUris.parseId(uri) }.getOrNull()
        return PickedUriMeta(
            filename = name,
            isVideo = isVideo,
            fileSize = size,
            createdAtMs = taken,
            localMediaId = parsedId
        )
    }
}
