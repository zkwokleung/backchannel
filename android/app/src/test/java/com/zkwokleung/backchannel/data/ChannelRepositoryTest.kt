package com.zkwokleung.backchannel.data

import com.zkwokleung.backchannel.data.db.ChannelDao
import com.zkwokleung.backchannel.data.db.ChannelEntity
import com.zkwokleung.backchannel.data.db.VideoDao
import com.zkwokleung.backchannel.data.db.VideoEntity
import com.zkwokleung.backchannel.engine.ChannelMeta
import com.zkwokleung.backchannel.engine.ChannelSource
import com.zkwokleung.backchannel.engine.VideoMeta
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

private class FakeChannelSource(
    var meta: ChannelMeta = ChannelMeta("UC1", "@chan", "Chan", null),
    var uploads: List<VideoMeta> = emptyList(),
    var failRefresh: Boolean = false,
) : ChannelSource {
    override suspend fun resolveChannel(handleOrUrl: String) = meta
    override suspend fun listChannelVideos(channelYoutubeId: String, limit: Int): List<VideoMeta> {
        if (failRefresh) throw java.io.IOException("offline")
        return uploads
    }
}

private class FakeChannelDao : ChannelDao {
    val rows = linkedMapOf<String, ChannelEntity>()
    override suspend fun upsert(channel: ChannelEntity) { rows[channel.youtubeId] = channel }
    override fun observeAll(): Flow<List<ChannelEntity>> = flowOf(rows.values.toList())
    override suspend fun getById(youtubeId: String) = rows[youtubeId]
    override fun observeById(youtubeId: String): Flow<ChannelEntity?> = flowOf(rows[youtubeId])
    override suspend fun delete(youtubeId: String) { rows.remove(youtubeId) }
}

private class FakeVideoDao : VideoDao {
    val rows = mutableListOf<VideoEntity>()
    override suspend fun insertAll(videos: List<VideoEntity>) { rows.addAll(videos) }
    override suspend fun deleteForChannel(channelYoutubeId: String) {
        rows.removeAll { it.channelYoutubeId == channelYoutubeId }
    }
    override fun observeForChannel(channelYoutubeId: String): Flow<List<VideoEntity>> =
        flowOf(rows.filter { it.channelYoutubeId == channelYoutubeId })
    override suspend fun getById(youtubeId: String) = rows.firstOrNull { it.youtubeId == youtubeId }
    override suspend fun countForChannel(channelYoutubeId: String) =
        rows.count { it.channelYoutubeId == channelYoutubeId }
}

class ChannelRepositoryTest {

    private val source = FakeChannelSource()
    private val channelDao = FakeChannelDao()
    private val videoDao = FakeVideoDao()
    private val repository = ChannelRepository(source, channelDao, videoDao)

    @Test
    fun `registration is independent of the first upload fetch`() = runBlocking {
        source.uploads = listOf(upload("a"))
        source.failRefresh = true
        val saved = repository.addChannel("@chan")
        assertThrows(java.io.IOException::class.java) {
            runBlocking { repository.refreshVideos(saved.youtubeId) }
        }
        assertEquals(UploadStatus.Failed, repository.uploads.value[saved.youtubeId])
        source.failRefresh = false
        assertEquals(1, channelDao.rows.size)
        assertEquals(0, videoDao.countForChannel(saved.youtubeId))
        assertEquals(1, repository.refreshVideos(saved.youtubeId))
        assertEquals(null, repository.uploads.value[saved.youtubeId])
    }

    @Test
    fun `a cancelled lookup cannot register a late result`() = runBlocking {
        val lateSource = object : ChannelSource by source {
            override suspend fun resolveChannel(handleOrUrl: String): ChannelMeta {
                currentCoroutineContext().cancel()
                return source.meta
            }
        }
        val lateRepository = ChannelRepository(lateSource, channelDao, videoDao)
        launch { lateRepository.addChannel("@chan") }.join()
        assertEquals(0, channelDao.rows.size)
    }

    @Test
    fun `a second refresh cannot race the first and cancellation releases the channel`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val delayed = object : ChannelSource by source {
            override suspend fun listChannelVideos(channelYoutubeId: String, limit: Int): List<VideoMeta> {
                calls++
                started.complete(Unit)
                release.await()
                return listOf(upload("new"))
            }
        }
        val repo = ChannelRepository(delayed, channelDao, videoDao)
        val first = launch { repo.refreshVideos("UC1") }
        started.await()
        assertEquals(UploadStatus.Loading, repo.uploads.value["UC1"])
        assertEquals(null, kotlinx.coroutines.withTimeout(1000) { repo.refreshVideos("UC1") })
        assertEquals(1, calls)
        first.cancel()
        first.join()
        assertEquals(null, repo.uploads.value["UC1"])
        assertEquals(0, videoDao.countForChannel("UC1"))
        release.complete(Unit)
        assertEquals(1, repo.refreshVideos("UC1"))
        assertEquals(2, calls)
    }

    private fun upload(id: String) = VideoMeta(id, "Title $id", 100, null, null)

    @Test
    fun `an empty extraction keeps the existing cache instead of wiping it`() = runBlocking {
        source.uploads = listOf(upload("a"), upload("b"))
        repository.addChannel("@chan")
        repository.refreshVideos("UC1")
        assertEquals(2, videoDao.countForChannel("UC1"))

        // Stale yt-dlp / YouTube change: parses fine, yields nothing, raises no error.
        source.uploads = emptyList()
        assertThrows(EmptyRefreshException::class.java) {
            runBlocking { repository.refreshVideos("UC1") }
        }

        assertEquals(2, videoDao.countForChannel("UC1"))
    }

    @Test
    fun `a successful refresh still replaces the cache`() = runBlocking {
        source.uploads = listOf(upload("a"), upload("b"))
        repository.addChannel("@chan")
        repository.refreshVideos("UC1")

        source.uploads = listOf(upload("c"))
        assertEquals(1, repository.refreshVideos("UC1"))
        assertEquals(listOf("c"), videoDao.rows.map { it.youtubeId })
    }

    @Test
    fun `a channel with genuinely no uploads is allowed`() = runBlocking {
        source.uploads = emptyList()
        repository.addChannel("@chan")
        repository.refreshVideos("UC1")
        assertEquals(0, videoDao.countForChannel("UC1"))
    }

    @Test
    fun `adding an already-saved channel is rejected and leaves it untouched`() = runBlocking {
        source.uploads = listOf(upload("a"))
        val first = repository.addChannel("@chan")
        repository.refreshVideos("UC1")

        // Same channel entered a second time, e.g. by its UC… URL rather than the handle.
        assertThrows(ChannelAlreadySavedException::class.java) {
            runBlocking { repository.addChannel("https://www.youtube.com/channel/UC1") }
        }

        assertEquals(first.addedAt, channelDao.rows.getValue("UC1").addedAt)
        assertEquals(1, videoDao.countForChannel("UC1"))
    }

    @Test
    fun `uploads are cached newest-first via sortIndex`() = runBlocking {
        source.uploads = listOf(upload("newest"), upload("older"))
        repository.addChannel("@chan")
        repository.refreshVideos("UC1")
        assertEquals(listOf(0, 1), videoDao.rows.map { it.sortIndex })
    }
}
