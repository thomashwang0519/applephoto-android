package com.applephotos.android.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.applephotos.android.model.AlbumDTO
import com.applephotos.android.model.AssetDTO
import com.applephotos.android.model.FolderDTO
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "server_assets")
data class ServerAssetEntity(
    @PrimaryKey val id: String,
    val filename: String,
    val mediaType: String,
    val subtypesCsv: String,
    val width: Int,
    val height: Int,
    val createdAt: Long,
    val modifiedAt: Long,
    val durationMs: Long,
    val fileSize: Long,
    val isFavorite: Boolean,
    val latitude: Double?,
    val longitude: Double?,
    val locationName: String?,
    val cameraMake: String?,
    val cameraModel: String?,
    val sceneLabelsCsv: String
) {
    companion object {
        fun fromDto(dto: AssetDTO): ServerAssetEntity = ServerAssetEntity(
            id = dto.id,
            filename = dto.filename,
            mediaType = dto.mediaType,
            subtypesCsv = dto.subtypes.joinToString(","),
            width = dto.width,
            height = dto.height,
            createdAt = dto.createdAt,
            modifiedAt = dto.modifiedAt,
            durationMs = dto.durationMs,
            fileSize = dto.fileSize,
            isFavorite = dto.isFavorite,
            latitude = dto.latitude,
            longitude = dto.longitude,
            locationName = dto.locationName,
            cameraMake = dto.cameraMake,
            cameraModel = dto.cameraModel,
            sceneLabelsCsv = dto.sceneLabels.joinToString(",")
        )
    }
}

@Entity(tableName = "server_albums")
data class ServerAlbumEntity(
    @PrimaryKey val id: String,
    val title: String,
    val folderId: String?,
    val count: Int,
    val coverAssetId: String?,
    val assetIdsSeparated: String
) {
    val assetIds: List<String>
        get() = if (assetIdsSeparated.isBlank()) emptyList() else assetIdsSeparated.split('\n')

    companion object {
        fun fromDto(dto: AlbumDTO): ServerAlbumEntity = ServerAlbumEntity(
            id = dto.id,
            title = dto.title,
            folderId = dto.folderId,
            count = dto.count,
            coverAssetId = dto.coverAssetId,
            assetIdsSeparated = dto.assetIds.joinToString("\n")
        )
    }
}

@Entity(tableName = "server_folders")
data class ServerFolderEntity(
    @PrimaryKey val id: String,
    val title: String,
    val parentId: String?,
    val subFolderIdsSeparated: String,
    val albumIdsSeparated: String,
    val previewAssetIdsSeparated: String
) {
    val subFolderIds: List<String>
        get() = if (subFolderIdsSeparated.isBlank()) emptyList() else subFolderIdsSeparated.split('\n')
    val albumIds: List<String>
        get() = if (albumIdsSeparated.isBlank()) emptyList() else albumIdsSeparated.split('\n')
    val previewAssetIds: List<String>
        get() = if (previewAssetIdsSeparated.isBlank()) emptyList() else previewAssetIdsSeparated.split('\n')

    companion object {
        fun fromDto(dto: FolderDTO): ServerFolderEntity = ServerFolderEntity(
            id = dto.id,
            title = dto.title,
            parentId = dto.parentId,
            subFolderIdsSeparated = dto.subFolderIds.joinToString("\n"),
            albumIdsSeparated = dto.albumIds.joinToString("\n"),
            previewAssetIdsSeparated = dto.previewAssetIds.joinToString("\n")
        )
    }
}

@Entity(tableName = "local_links")
data class LocalLinkEntity(
    @PrimaryKey val serverId: String,
    val localMediaId: Long,
    val localUri: String,
    val filename: String,
    val fileSize: Long
)

@Dao
interface PhotosDao {
    @Query("SELECT * FROM server_assets ORDER BY createdAt DESC")
    fun observeServerAssets(): Flow<List<ServerAssetEntity>>

    @Query("SELECT * FROM server_albums ORDER BY title COLLATE NOCASE ASC")
    fun observeAlbums(): Flow<List<ServerAlbumEntity>>

    @Query("SELECT * FROM server_folders ORDER BY title COLLATE NOCASE ASC")
    fun observeFolders(): Flow<List<ServerFolderEntity>>

    @Query("SELECT * FROM local_links")
    fun observeLocalLinks(): Flow<List<LocalLinkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAssets(assets: List<ServerAssetEntity>)

    @Query("DELETE FROM server_assets WHERE id IN (:ids)")
    suspend fun deleteAssetsByIdsInternal(ids: List<String>)

    @Transaction
    suspend fun deleteAssetsByIds(ids: List<String>) {
        ids.chunked(500).forEach { deleteAssetsByIdsInternal(it) }
    }

    @Query("DELETE FROM server_assets")
    suspend fun clearAllAssets()

    @Transaction
    suspend fun replaceAllAssets(assets: List<ServerAssetEntity>) {
        clearAllAssets()
        assets.chunked(500).forEach { upsertAssets(it) }
    }

    @Query("UPDATE server_assets SET isFavorite = :favorite WHERE id IN (:ids)")
    suspend fun updateFavoriteInternal(ids: List<String>, favorite: Boolean)

    @Transaction
    suspend fun updateFavorite(ids: List<String>, favorite: Boolean) {
        ids.chunked(500).forEach { updateFavoriteInternal(it, favorite) }
    }

    @Query("DELETE FROM server_albums")
    suspend fun clearAllAlbums()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlbums(albums: List<ServerAlbumEntity>)

    @Query("DELETE FROM server_folders")
    suspend fun clearAllFolders()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolders(folders: List<ServerFolderEntity>)

    @Transaction
    suspend fun replaceAlbumsAndFolders(
        albums: List<ServerAlbumEntity>,
        folders: List<ServerFolderEntity>
    ) {
        clearAllAlbums()
        clearAllFolders()
        insertAlbums(albums)
        insertFolders(folders)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocalLink(link: LocalLinkEntity)

    @Query("DELETE FROM local_links WHERE localMediaId IN (:localIds)")
    suspend fun deleteLinksByLocalIds(localIds: List<Long>)

    @Query("DELETE FROM local_links WHERE serverId IN (:serverIds)")
    suspend fun deleteLinksByServerIds(serverIds: List<String>)

    @Query("DELETE FROM local_links")
    suspend fun clearAllLinks()
}

@Database(
    entities = [
        ServerAssetEntity::class,
        ServerAlbumEntity::class,
        ServerFolderEntity::class,
        LocalLinkEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photosDao(): PhotosDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "mac_photos_cache.db"
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
        }
    }
}
