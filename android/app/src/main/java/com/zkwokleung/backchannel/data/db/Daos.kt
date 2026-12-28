package com.zkwokleung.backchannel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ChannelDao {
    @Upsert
    suspend fun upsert(channel: ChannelEntity)

    @Query("SELECT * FROM channels ORDER BY addedAt ASC")
    fun observeAll(): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE youtubeId = :youtubeId")
    suspend fun getById(youtubeId: String): ChannelEntity?

    @Query("SELECT * FROM channels WHERE youtubeId = :youtubeId")
    fun observeById(youtubeId: String): Flow<ChannelEntity?>

    @Query("DELETE FROM channels WHERE youtubeId = :youtubeId")
    suspend fun delete(youtubeId: String)
}

@Dao
interface VideoDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(videos: List<VideoEntity>)

    @Query("DELETE FROM videos WHERE channelYoutubeId = :channelYoutubeId")
    suspend fun deleteForChannel(channelYoutubeId: String)

    @Transaction
    suspend fun replaceForChannel(channelYoutubeId: String, videos: List<VideoEntity>) {
        deleteForChannel(channelYoutubeId)
        insertAll(videos)
    }

    @Query("SELECT * FROM videos WHERE channelYoutubeId = :channelYoutubeId ORDER BY sortIndex ASC")
    fun observeForChannel(channelYoutubeId: String): Flow<List<VideoEntity>>

    @Query("SELECT * FROM videos WHERE youtubeId = :youtubeId")
    suspend fun getById(youtubeId: String): VideoEntity?

    @Query("SELECT COUNT(*) FROM videos WHERE channelYoutubeId = :channelYoutubeId")
    suspend fun countForChannel(channelYoutubeId: String): Int
}

@Dao
interface WatchlistDao {
    @Insert
    suspend fun insert(watchlist: WatchlistEntity): Long

    @Query("UPDATE watchlists SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM watchlists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM watchlists ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<WatchlistEntity>>

    @Query("SELECT * FROM watchlists WHERE id = :id")
    fun observeById(id: Long): Flow<WatchlistEntity?>

    @Query("SELECT COUNT(*) FROM watchlist_items WHERE watchlistId = :watchlistId")
    fun observeItemCount(watchlistId: Long): Flow<Int>

    // ── items ──

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItem(item: WatchlistItemEntity): Long

    @Query("DELETE FROM watchlist_items WHERE id = :itemId")
    suspend fun deleteItem(itemId: Long)

    @Query("DELETE FROM watchlist_items WHERE watchlistId = :watchlistId")
    suspend fun deleteItemsFor(watchlistId: Long)

    @Query(
        "SELECT * FROM watchlist_items WHERE watchlistId = :watchlistId ORDER BY position ASC, id ASC"
    )
    fun observeItems(watchlistId: Long): Flow<List<WatchlistItemEntity>>

    @Query(
        "SELECT * FROM watchlist_items WHERE watchlistId = :watchlistId ORDER BY position ASC, id ASC"
    )
    suspend fun getItems(watchlistId: Long): List<WatchlistItemEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM watchlist_items WHERE watchlistId = :watchlistId")
    suspend fun maxPosition(watchlistId: Long): Int

    /**
     * Appends [item] at the end of its watchlist. Returns false when the video is already in
     * that watchlist (the unique index makes the insert a no-op). Transactional so two quick
     * adds can't read the same max position and collide.
     */
    @Transaction
    suspend fun appendItem(item: WatchlistItemEntity): Boolean {
        val position = maxPosition(item.watchlistId) + 1
        return insertItem(item.copy(position = position)) != -1L
    }

    @Transaction
    suspend fun restoreItem(item: WatchlistItemEntity, index: Int) {
        val ids = getItems(item.watchlistId).map { it.id }.toMutableList()
        if (insertItem(item) == -1L) return
        ids.add(index.coerceIn(0, ids.size), item.id)
        reorder(ids)
    }

    @Query("UPDATE watchlist_items SET position = :position WHERE id = :itemId")
    suspend fun updatePosition(itemId: Long, position: Int)

    @Transaction
    suspend fun reorder(orderedItemIds: List<Long>) {
        orderedItemIds.forEachIndexed { index, itemId -> updatePosition(itemId, index) }
    }
}

data class ResumeItem(
    val videoId: String,
    val title: String,
    val channelTitle: String?,
    val thumbnail: String?,
    val positionMillis: Long,
    val durationMillis: Long?,
)

@Dao
interface PlaybackDao {
    // Watchlist and download snapshots survive eviction from the channel cache.
    @Query("""
        SELECT p.videoYoutubeId AS videoId, COALESCE(v.title, d.title, w.title) AS title,
               COALESCE(c.title, d.channelTitle, w.channelTitle) AS channelTitle,
               COALESCE(v.thumbnail, d.thumbnail, w.thumbnail) AS thumbnail,
               p.positionMillis, p.durationMillis
        FROM playback_states p
        LEFT JOIN videos v ON v.youtubeId = p.videoYoutubeId
        LEFT JOIN channels c ON c.youtubeId = v.channelYoutubeId
        LEFT JOIN downloads d ON d.videoYoutubeId = p.videoYoutubeId
        LEFT JOIN watchlist_items w ON w.videoYoutubeId = p.videoYoutubeId
        WHERE p.completed = 0 AND p.positionMillis > 0
          AND (p.durationMillis IS NULL OR p.durationMillis <= 0 OR p.positionMillis < p.durationMillis - :tolerance)
          AND COALESCE(v.title, d.title, w.title) IS NOT NULL
        ORDER BY p.updatedAt DESC, w.addedAt DESC LIMIT 1
    """)
    fun observeResumeItem(tolerance: Long): Flow<ResumeItem?>

    @Upsert
    suspend fun upsert(state: PlaybackStateEntity)

    @Query("SELECT * FROM playback_states WHERE videoYoutubeId = :videoYoutubeId")
    suspend fun get(videoYoutubeId: String): PlaybackStateEntity?

    @Query("SELECT * FROM playback_states WHERE videoYoutubeId = :videoYoutubeId")
    fun observe(videoYoutubeId: String): Flow<PlaybackStateEntity?>

    @Query("SELECT * FROM playback_states")
    fun observeAll(): Flow<List<PlaybackStateEntity>>
}

@Dao
interface DownloadDao {
    @Upsert
    suspend fun upsert(download: DownloadEntity)

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE videoYoutubeId = :videoYoutubeId")
    fun observe(videoYoutubeId: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads WHERE videoYoutubeId = :videoYoutubeId")
    suspend fun get(videoYoutubeId: String): DownloadEntity?

    @Query("SELECT * FROM downloads")
    suspend fun getAll(): List<DownloadEntity>

    @Query(
        "SELECT * FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING') ORDER BY createdAt ASC LIMIT 1"
    )
    suspend fun nextPending(): DownloadEntity?

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM downloads WHERE status = 'COMPLETE'")
    fun observeTotalBytes(): Flow<Long>

    @Query(
        "UPDATE downloads SET status = :status, progressPercent = 0, error = NULL " +
            "WHERE videoYoutubeId = :videoYoutubeId"
    )
    suspend fun setStatus(videoYoutubeId: String, status: DownloadStatus)

    @Query("UPDATE downloads SET status = 'QUEUED', progressPercent = 0 WHERE status = 'DOWNLOADING'")
    suspend fun requeueInterrupted()

    @Query("UPDATE downloads SET progressPercent = :percent WHERE videoYoutubeId = :videoYoutubeId")
    suspend fun updateProgress(videoYoutubeId: String, percent: Int)

    @Query(
        "UPDATE downloads SET status = 'COMPLETE', filePath = :filePath, sizeBytes = :sizeBytes, " +
            "progressPercent = 100, error = NULL, completedAt = :completedAt " +
            "WHERE videoYoutubeId = :videoYoutubeId"
    )
    suspend fun markComplete(videoYoutubeId: String, filePath: String, sizeBytes: Long, completedAt: Long)

    @Query(
        "UPDATE downloads SET status = 'FAILED', filePath = NULL, sizeBytes = 0, error = :error " +
            "WHERE videoYoutubeId = :videoYoutubeId"
    )
    suspend fun markFailed(videoYoutubeId: String, error: String)

    @Query("DELETE FROM downloads WHERE videoYoutubeId = :videoYoutubeId")
    suspend fun delete(videoYoutubeId: String)

    @Query("DELETE FROM downloads")
    suspend fun deleteAll()
}
