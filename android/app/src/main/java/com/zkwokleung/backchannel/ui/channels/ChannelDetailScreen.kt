package com.zkwokleung.backchannel.ui.channels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import com.zkwokleung.backchannel.engine.PlaylistMeta
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.window.DialogProperties
import com.zkwokleung.backchannel.data.UploadStatus
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.zkwokleung.backchannel.data.db.VideoEntity
import com.zkwokleung.backchannel.data.db.WatchlistEntity
import com.zkwokleung.backchannel.engine.StreamMode
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.alpha
import com.zkwokleung.backchannel.ui.common.DownloadMenuItems
import com.zkwokleung.backchannel.ui.common.DownloadProgressOverlay
import com.zkwokleung.backchannel.ui.common.DownloadStateUi
import com.zkwokleung.backchannel.ui.common.DownloadedBadge
import com.zkwokleung.backchannel.ui.common.EmptyState
import com.zkwokleung.backchannel.ui.common.rememberDownloadAction
import com.zkwokleung.backchannel.ui.common.EqualizerIndicator
import com.zkwokleung.backchannel.ui.common.MediaRow
import com.zkwokleung.backchannel.ui.common.PlaybackProgressUi
import com.zkwokleung.backchannel.ui.common.Thumbnail
import com.zkwokleung.backchannel.ui.player.sharedPlayerViewModel
import com.zkwokleung.backchannel.ui.common.appViewModel
import com.zkwokleung.backchannel.ui.common.formatDuration

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelDetailScreen(
    channelYoutubeId: String,
    onBack: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    onOpenVideo: () -> Unit,
    playlistId: String? = null,
    playlistTitle: String? = null,
    onPlaylist: (PlaylistMeta) -> Unit = {},
) {
    val viewModel = appViewModel {
        ChannelDetailViewModel(
            channelYoutubeId,
            it.channelRepository,
            it.watchlistRepository,
            it.playbackRepository,
            it.downloadRepository,
            it.downloadManager,
            it.queuePlayer,
            it.browseRepository,
            playlistId,
        )
    }
    val requestDownload = rememberDownloadAction()
    val channel by viewModel.channel.collectAsState()
    val rows by viewModel.rows.collectAsState()
    val playerState by sharedPlayerViewModel().uiState.collectAsState()
    val watchlists by viewModel.watchlists.collectAsState()
    var showPlaylists by rememberSaveable { mutableStateOf(false) }
    var details by remember { mutableStateOf<VideoEntity?>(null) }
    val uploadsState = rememberLazyListState()
    val playlistsState = rememberLazyListState()
    val playlists by viewModel.playlists.feed.collectAsState()
    val visiblePlaylists = remember(playlists) {
        playlists?.items.orEmpty().filterNotNull().distinctBy { it.id }
    }
    val loader = if (playlistId != null) viewModel.contents else viewModel.playlists
    val browsing = showPlaylists || playlistId != null
    val feed by loader.feed.collectAsState()
    val failed by loader.failed.collectAsState()
    val uploadStatus by viewModel.uploadStatus.collectAsState()
    val refreshing = if (browsing) loader.busy.collectAsState().value else uploadStatus == UploadStatus.Loading
    val refresh = { if (browsing) loader.load() else viewModel.refresh() }
    LaunchedEffect(browsing) { if (browsing) loader.open() }
    val message by viewModel.message.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    var watchlistTarget by remember { mutableStateOf<VideoEntity?>(null) }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(playlistTitle ?: channel?.title ?: "Channel", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = refresh, enabled = !refreshing) {
                        Icon(Icons.Filled.Refresh, contentDescription = when {
                            playlistId != null -> "Refresh playlist"
                            showPlaylists -> "Refresh playlists"
                            else -> "Refresh uploads"
                        })
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            if (playlistId == null) {
                PrimaryTabRow(selectedTabIndex = if (showPlaylists) 1 else 0) {
                    Tab(!showPlaylists, { showPlaylists = false }, text = { Text("Uploads") },
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                    Tab(showPlaylists, { showPlaylists = true }, text = { Text("Playlists") },
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = refresh) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = if (showPlaylists) playlistsState else uploadsState,
                ) {
                    if (browsing && failed && !loader.appending) {
                        item {
                            TextButton(onClick = loader::retry) { Text("Couldn’t load this list. Retry") }
                        }
                    }
                    if (showPlaylists) {
                        items(visiblePlaylists, key = { it.id }) { playlist ->
                            MediaRow(
                                title = playlist.title,
                                subtitle = playlist.count?.let { if (it == 1) "1 video" else "$it videos" },
                                leading = { Thumbnail(playlist.thumbnail) },
                                onClick = { onPlaylist(playlist) },
                                onClickLabel = "Open playlist",
                            )
                        }
                    } else {
                        items(rows, key = { "${it.video.sortIndex}:${it.video.youtubeId}" }) { row ->
                            val video = row.video
                            if (video.youtubeId.isEmpty()) {
                                MediaRow(title = video.title, subtitle = "Unavailable")
                                return@items
                            }
                            VideoRow(
                                video = video,
                                author = if (playlistId != null) viewModel.author(video) else null,
                                onDetails = { details = video },
                                progress = row.progress,
                                download = row.download,
                                isCurrent = playerState.mediaId == video.youtubeId,
                                isPlaying = playerState.isPlaying,
                                onPlayAudio = {
                                    viewModel.play(video, StreamMode.AUDIO)
                                    onOpenNowPlaying()
                                },
                                onPlayVideo = {
                                    viewModel.play(video, StreamMode.VIDEO)
                                    onOpenVideo()
                                },
                                onAddToWatchlist = { watchlistTarget = video },
                                onDownload = { mode -> requestDownload { viewModel.download(video, mode) } },
                                onCancelDownload = { viewModel.cancelDownload(video) },
                                onRemoveDownload = { viewModel.removeDownload(video) },
                            )
                        }
                    }
                    if (browsing && failed && loader.appending) {
                        item {
                            TextButton(onClick = loader::retry) { Text("Couldn’t load more. Retry") }
                        }
                    }
                    if (browsing && feed?.hasMore == true && !failed) {
                        item {
                            TextButton(enabled = !refreshing, onClick = { loader.load(more = true) }) {
                                Text("Load more")
                            }
                        }
                    }
                    if (!refreshing && (!browsing && rows.isEmpty() ||
                            browsing && !failed && feed?.hasMore == false &&
                            (if (showPlaylists) visiblePlaylists.isEmpty() else feed?.items?.isEmpty() == true))) {
                        item {
                            EmptyState(
                                modifier = Modifier.fillParentMaxSize(),
                                title = when {
                                    showPlaylists -> "No public playlists"
                                    browsing -> "This playlist is empty"
                                    uploadStatus == UploadStatus.Failed -> "Couldn’t load uploads"
                                    else -> "No videos cached"
                                },
                                message = "Pull down or tap refresh to check again.",
                                actionLabel = "Retry".takeIf { !browsing && uploadStatus == UploadStatus.Failed },
                                onAction = refresh,
                            )
                        }
                    }
                }
            }
        }
    }

    details?.let { video ->
        VideoDetailsSheet(video, viewModel.author(video), viewModel.browse, { details = null }) { mode ->
            details = null
            viewModel.play(video, mode)
            if (mode == StreamMode.AUDIO) onOpenNowPlaying() else onOpenVideo()
        }
    }

    watchlistTarget?.let { video ->
        WatchlistPickerDialog(
            watchlists = watchlists,
            onDismiss = { watchlistTarget = null },
            onPick = { watchlist ->
                viewModel.addToWatchlist(video, watchlist.id)
                watchlistTarget = null
            },
            onCreate = { name ->
                viewModel.createWatchlistAndAdd(name, video)
                watchlistTarget = null
            },
        )
    }
}

@Composable
private fun VideoRow(
    video: VideoEntity,
    author: String?,
    onDetails: () -> Unit,
    progress: PlaybackProgressUi,
    download: DownloadStateUi,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlayAudio: () -> Unit,
    onPlayVideo: () -> Unit,
    onAddToWatchlist: () -> Unit,
    onDownload: (StreamMode) -> Unit,
    onCancelDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val played = progress is PlaybackProgressUi.Played

    MediaRow(
        title = video.title,
        subtitle = listOfNotNull(
            video.durationSeconds?.let { formatDuration(it) },
            "Played".takeIf { played },
            download.label(),
            author,
        ).joinToString(" · "),
        titleColor = if (played && !isCurrent) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else if (isCurrent) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        highlighted = isCurrent,
        badge = when {
            isCurrent -> {
                { EqualizerIndicator(playing = isPlaying) }
            }
            download is DownloadStateUi.Downloaded -> {
                { DownloadedBadge() }
            }
            else -> null
        },
        leading = {
            Thumbnail(
                model = video.thumbnail,
                modifier = Modifier.alpha(if (played) 0.45f else 1f),
            ) {
                DownloadProgressOverlay(download)
                // Resume progress sits on the thumbnail's bottom edge, costing no row height.
                if (progress is PlaybackProgressUi.InProgress) {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(3.dp),
                        color = MaterialTheme.colorScheme.tertiary,
                        trackColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f),
                        drawStopIndicator = {},
                    )
                }
            }
        },
        onClick = onPlayAudio,
        onClickLabel = "Listen",
        trailing = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More options for ${video.title}")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Listen (audio)") },
                        leadingIcon = { Icon(Icons.Filled.PlayArrow, null) },
                        onClick = { menuOpen = false; onPlayAudio() },
                    )
                    DropdownMenuItem(
                        text = { Text("Watch (video)") },
                        leadingIcon = { Icon(Icons.Filled.OndemandVideo, null) },
                        onClick = { menuOpen = false; onPlayVideo() },
                    )
                    DropdownMenuItem(
                        text = { Text("Video details") },
                        leadingIcon = { Icon(Icons.Filled.Info, null) },
                        onClick = { menuOpen = false; onDetails() },
                    )
                    DropdownMenuItem(
                        text = { Text("Add to watchlist") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                        onClick = { menuOpen = false; onAddToWatchlist() },
                    )
                    DownloadMenuItems(
                        state = download,
                        onDownload = onDownload,
                        onCancel = onCancelDownload,
                        onRemove = onRemoveDownload,
                        dismiss = { menuOpen = false },
                    )
                }
            }
        },
    )
}

@Composable
fun WatchlistPickerDialog(
    watchlists: List<WatchlistEntity>,
    onDismiss: () -> Unit,
    onPick: (WatchlistEntity) -> Unit,
    onCreate: (String) -> Unit,
) {
    var creating by remember { mutableStateOf(watchlists.isEmpty()) }
    var name by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 16.dp),
        title = {
            Text(if (creating) "New watchlist" else "Add to watchlist",
                style = MaterialTheme.typography.titleMedium)
        },
        text = {
            if (creating) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LazyColumn {
                    items(watchlists, key = { it.id }) { watchlist ->
                        Text(
                            watchlist.name,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(watchlist) }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (creating) {
                TextButton(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) {
                    Text("Create & add")
                }
            } else {
                TextButton(onClick = { creating = true }) { Text("New watchlist") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
