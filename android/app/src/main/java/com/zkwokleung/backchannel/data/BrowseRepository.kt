package com.zkwokleung.backchannel.data

import androidx.room.*
import com.zkwokleung.backchannel.engine.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// A snapshot belongs to one feed. Upload replacement cannot delete playlist entries.
@Entity(tableName = "browse_cache")
data class BrowseCache(@PrimaryKey val key: String, val payload: String, val fetchedAt: Long)

@Dao
interface BrowseDao {
    @Query("SELECT * FROM browse_cache WHERE `key` = :key")
    suspend fun read(key: String): BrowseCache?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun write(cache: BrowseCache)
}

@Serializable
data class Feed<T>(val items: List<T>, val hasMore: Boolean)

class BrowseRepository(private val source: BrowseSource, private val dao: BrowseDao) {
    suspend fun details(id: String, cached: (VideoDetails) -> Unit): VideoDetails =
        load("video:$id", cached) { source.getVideoInfo(id) }

    suspend fun playlists(id: String, previous: Feed<PlaylistMeta?>?, cached: ((Feed<PlaylistMeta?>) -> Unit)?) =
        page("channel:$id", previous, cached) { start, end -> source.listChannelPlaylists(id, start, end) }

    suspend fun videos(id: String, previous: Feed<PlaylistVideo>?, cached: ((Feed<PlaylistVideo>) -> Unit)?) =
        page("playlist:$id", previous, cached) { start, end -> source.listPlaylistVideos(id, start, end) }

    private suspend inline fun <reified T> page(
        key: String, previous: Feed<T>?, noinline cached: ((Feed<T>) -> Unit)?,
        crossinline fetch: suspend (Int, Int) -> List<T>,
    ): Feed<T> = load(key, cached) {
        val existing = previous?.items.orEmpty()
        val next = fetch(existing.size + 1, existing.size + 51)
        Feed(existing + next.take(50), next.size > 50)
    }

    private suspend inline fun <reified T> load(
        key: String, noinline cached: ((T) -> Unit)?, crossinline fetch: suspend () -> T,
    ): T {
        if (cached != null) {
            cacheOperation { dao.read(key) }?.let { row ->
                val value = withContext(Dispatchers.Default) {
                    runCatching { Json.decodeFromString<T>(row.payload) }.getOrNull()
                }
                if (value != null) {
                    cached(value)
                    if (System.currentTimeMillis() - row.fetchedAt in 0L until 3_600_000L) return value
                }
            }
        }
        val result = fetch()
        val json = withContext(Dispatchers.Default) { Json.encodeToString(result) }
        cacheOperation { dao.write(BrowseCache(key, json, System.currentTimeMillis())) }
        return result
    }

    // Storage errors must not prevent online browsing or discard a successful response.
    private suspend fun <T> cacheOperation(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: android.database.sqlite.SQLiteException) {
        null
    }
}
