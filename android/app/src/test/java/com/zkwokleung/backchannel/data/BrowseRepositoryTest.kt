package com.zkwokleung.backchannel.data

import com.zkwokleung.backchannel.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowseRepositoryTest {
    private val cache = mutableMapOf<String, BrowseCache>()
    private val requests = mutableListOf<IntRange>()
    private val repo = BrowseRepository(object : BrowseSource {
        override suspend fun getVideoInfo(videoId: String) =
            VideoDetails(videoId, "A title", "Description", null, null, null, null, null, 0)

        override suspend fun listChannelPlaylists(channelId: String, start: Int, end: Int) =
            if (channelId == "mixed") (start..minOf(end, 52)).map {
                if (it == 2) null else PlaylistMeta("id$it", "List $it", null, null)
            } else emptyList()

        override suspend fun listPlaylistVideos(playlistId: String, start: Int, end: Int): List<PlaylistVideo> {
            requests.add(start..end)
            return (start..minOf(52, end)).map {
                PlaylistVideo("duplicate", "Track $it", null, null, null, null, null)
            }
        }
    }, object : BrowseDao {
        override suspend fun read(key: String) = cache[key]
        override suspend fun write(cache: BrowseCache) { this@BrowseRepositoryTest.cache[cache.key] = cache }
    })

    @Test fun missingPlaylistDoesNotTruncateNextPage() = runBlocking {
        val first = repo.playlists("mixed", null) { fail() }
        assertTrue(first.hasMore)
        assertEquals(49, first.items.filterNotNull().size)
        val all = repo.playlists("mixed", first, null)
        assertEquals("id51", all.items[50]?.id)
        assertEquals("id52", all.items.last()?.id)
        assertFalse(all.hasMore)
    }

    @Test fun corruptCacheIsReplaced() = runBlocking {
        cache["video:id"] = BrowseCache("video:id", "{", System.currentTimeMillis())
        val fresh = repo.details("id") { fail() }
        assertEquals("Description", fresh.description)
        assertTrue(cache.getValue("video:id").payload.contains("Description"))
    }

    @Test fun pagesRetainOrderAndDuplicatesWithoutLosingTheLookahead() = runBlocking {
        val first = repo.videos("p", null) { fail() }
        assertTrue(first.hasMore)
        assertEquals(50, first.items.size)
        val all = repo.videos("p", first, null)
        assertFalse(all.hasMore)
        assertEquals((1..52).map { "Track $it" }, all.items.map { it.title })
        assertEquals(all, repo.videos("p", null) { assertEquals(all, it) })
        assertEquals(listOf(1..51, 51..101), requests)
    }

    @Test fun cachedMetadataIsIndependentOfEmptyPlaylists() = runBlocking {
        val details = repo.details("id") { fail() }
        assertTrue(repo.playlists("id", null) { fail() }.items.isEmpty())
        var hit = false
        repo.details("id") { hit = it == details }
        assertTrue(hit)
    }
}
