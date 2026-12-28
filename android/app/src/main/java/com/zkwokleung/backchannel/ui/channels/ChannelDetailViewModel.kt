package com.zkwokleung.backchannel.ui.channels

import com.zkwokleung.backchannel.data.BrowseRepository
import com.zkwokleung.backchannel.engine.PlaylistMeta
import com.zkwokleung.backchannel.engine.PlaylistVideo
import kotlinx.coroutines.flow.map
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import com.zkwokleung.backchannel.data.ChannelRepository
import com.zkwokleung.backchannel.data.DownloadRepository
import com.zkwokleung.backchannel.data.DownloadRequest
import com.zkwokleung.backchannel.data.PlaybackRepository
import com.zkwokleung.backchannel.data.WatchlistRepository
import com.zkwokleung.backchannel.data.db.ChannelEntity
import com.zkwokleung.backchannel.data.db.VideoEntity
import com.zkwokleung.backchannel.data.db.WatchlistEntity
import com.zkwokleung.backchannel.download.DownloadManager
import com.zkwokleung.backchannel.engine.StreamMode
import com.zkwokleung.backchannel.playback.QueueEntry
import com.zkwokleung.backchannel.playback.QueuePlayer
import com.zkwokleung.backchannel.ui.common.DownloadStateUi
import com.zkwokleung.backchannel.ui.common.PlaybackProgressUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A cached upload plus how far through it the listener already is, and its saved copy. */
data class VideoRowUi(
    val video: VideoEntity,
    val progress: PlaybackProgressUi,
    val download: DownloadStateUi,
)

class ChannelDetailViewModel(
    private val channelYoutubeId: String,
    private val channelRepository: ChannelRepository,
    private val watchlistRepository: WatchlistRepository,
    private val playbackRepository: PlaybackRepository,
    private val downloadRepository: DownloadRepository,
    private val downloadManager: DownloadManager,
    private val queuePlayer: QueuePlayer,
    val browse: BrowseRepository,
    private val playlistId: String?,
) : ViewModel() {
    internal val playlists = FeedLoader<PlaylistMeta?>(viewModelScope) { previous, cached ->
        browse.playlists(channelYoutubeId, previous, cached)
    }
    internal val contents = FeedLoader<PlaylistVideo>(viewModelScope) { previous, cached ->
        browse.videos(requireNotNull(playlistId), previous, cached)
    }

    fun author(video: VideoEntity): String? = if (playlistId == null) channel.value?.title
        else contents.feed.value?.items?.let { items ->
            val entry = items.getOrNull(video.sortIndex)?.takeIf { it.id == video.youtubeId }
                ?: items.firstOrNull { it.id == video.youtubeId }
            entry?.channelTitle
        }

    private val videos = if (playlistId == null) channelRepository.observeVideos(channelYoutubeId)
        else contents.feed.map { feed ->
            feed?.items.orEmpty().mapIndexed { index, entry ->
                VideoEntity(entry.id.orEmpty(), entry.channelId.orEmpty(), entry.title,
                    entry.durationSeconds, entry.thumbnail, entry.publishedAt, index, 0L)
            }
        }


    val channel: StateFlow<ChannelEntity?> = channelRepository.observeChannel(channelYoutubeId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Uploads joined with playback history, so rows can show what has already been heard. */
    val rows: StateFlow<List<VideoRowUi>> = combine(
        videos,
        playbackRepository.observeAll(),
        downloadRepository.observeAll(),
    ) { videos, states, downloads ->
        val byId = states.associateBy { it.videoYoutubeId }
        val downloadById = downloads.associateBy { it.videoYoutubeId }
        videos.map { video ->
            VideoRowUi(
                video,
                PlaybackProgressUi.of(byId[video.youtubeId], video.durationSeconds),
                DownloadStateUi.of(downloadById[video.youtubeId]),
            )
        }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val watchlists: StateFlow<List<WatchlistEntity>> = watchlistRepository.observeWatchlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val uploadStatus = channelRepository.uploads.map { it[channelYoutubeId] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            try {
                channelRepository.refreshVideos(channelYoutubeId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _message.value = error.message ?: "Refresh failed"
            }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    /** Plays this channel's uploads as a queue starting at [video], in [mode]. */
    fun play(video: VideoEntity, mode: StreamMode) {
        // rows, not a second flow: the screen only collects rows, so an unsubscribed
        // WhileSubscribed flow would sit empty here and queue nothing.
        if (playlistId != null) {
            // Playlist browsing doesn't opt the listener into autoplaying the entire list.
            queuePlayer.playQueue(
                entries = listOf(QueueEntry(video.youtubeId, video.title, author(video), video.thumbnail)),
                startIndex = 0,
                mode = mode,
            )
            return
        }
        val list = rows.value.map { it.video }
        val index = list.indexOfFirst { it.youtubeId == video.youtubeId }.coerceAtLeast(0)
        val channelTitle = channel.value?.title
        queuePlayer.playQueue(
            entries = list.map {
                QueueEntry(it.youtubeId, it.title, channelTitle, it.thumbnail)
            },
            startIndex = index,
            mode = mode,
        )
    }

    fun download(video: VideoEntity, mode: StreamMode) {
        downloadManager.enqueue(
            DownloadRequest(
                videoId = video.youtubeId,
                title = video.title,
                channelTitle = author(video),
                thumbnail = video.thumbnail,
                durationSeconds = video.durationSeconds,
                mode = mode,
            )
        )
        _message.value = if (mode == StreamMode.VIDEO) "Saving video" else "Saving audio"
    }

    fun cancelDownload(video: VideoEntity) = downloadManager.cancel(video.youtubeId)

    fun removeDownload(video: VideoEntity) = downloadManager.remove(video.youtubeId)

    fun addToWatchlist(video: VideoEntity, watchlistId: Long) {
        viewModelScope.launch {
            val added = watchlistRepository.addVideo(watchlistId, video, author(video))
            _message.value = if (added) "Added to watchlist" else "Already in that watchlist"
        }
    }

    fun createWatchlistAndAdd(name: String, video: VideoEntity) {
        viewModelScope.launch {
            val id = watchlistRepository.create(name)
            watchlistRepository.addVideo(id, video, author(video))
            _message.value = "Added to \"$name\""
        }
    }
}
