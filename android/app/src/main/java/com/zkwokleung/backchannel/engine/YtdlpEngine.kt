package com.zkwokleung.backchannel.engine

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.zkwokleung.backchannel.download.DownloadCancelledException
import com.zkwokleung.backchannel.download.DownloadFailure
import com.zkwokleung.backchannel.download.MediaDownloader
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * On-device yt-dlp. All calls are suspend functions on [dispatcher]; results are parsed
 * with kotlinx.serialization. Stream URLs are cached in memory with a short TTL and are
 * never persisted (they expire upstream after ~6h and are device-bound).
 */
class YtdlpEngine(
    private val appContext: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ChannelSource, BrowseSource, MediaDownloader {
    sealed interface InitState {
        data object NotStarted : InitState
        data object Initializing : InitState
        data class Ready(val ytdlpVersion: String?) : InitState
        data class Failed(val message: String) : InitState
    }

    private val _initState = MutableStateFlow<InitState>(InitState.NotStarted)
    val initState: StateFlow<InitState> = _initState.asStateFlow()

    private val prefs = EnginePrefs(appContext)
    private val initMutex = Mutex()
    private val updateMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val streamCache = ConcurrentHashMap<String, ResolvedStream>()

    /** ffmpeg only muxes video downloads; streaming and audio saves work without it. */
    @Volatile
    private var ffmpegReady = false

    /** Idempotent; safe to call from multiple places. */
    suspend fun initialize(): InitState = initMutex.withLock {
        val current = _initState.value
        if (current is InitState.Ready) return current
        _initState.value = InitState.Initializing
        return withContext(dispatcher) {
            try {
                YoutubeDL.getInstance().init(appContext)
                ffmpegReady = runCatching { FFmpeg.getInstance().init(appContext) }
                    .onFailure { Log.w(TAG, "ffmpeg init failed; video downloads disabled", it) }
                    .isSuccess
                val ready = InitState.Ready(currentVersion())
                _initState.value = ready
                Log.i(TAG, "yt-dlp ready, version=${ready.ytdlpVersion}")
                ready
            } catch (t: Throwable) {
                val failed = InitState.Failed(t.message ?: "yt-dlp init failed")
                _initState.value = failed
                Log.e(TAG, "yt-dlp init failed", t)
                failed
            }
        }
    }

    fun currentVersion(): String? = try {
        YoutubeDL.getInstance().version(appContext)
    } catch (t: Throwable) {
        null
    }

    /** Updates the bundled yt-dlp binary (stable channel). Returns the new version. */
    suspend fun update(): String? {
        requireReady()
        return performUpdate()
    }

    private suspend fun performUpdate(): String? = updateMutex.withLock {
        withContext(dispatcher) {
            // Recorded before the attempt so a failure still counts, keeping a broken update
            // endpoint from re-downloading ahead of every extraction.
            prefs.lastAttemptMillis = System.currentTimeMillis()
            try {
                YoutubeDL.getInstance().updateYoutubeDL(appContext, YoutubeDL.UpdateChannel.STABLE)
            } catch (t: Throwable) {
                throw EngineException(friendlyMessage(t.message), t)
            }
            val version = currentVersion()
            prefs.lastUpdateCheckMillis = System.currentTimeMillis()
            _initState.value = InitState.Ready(version)
            Log.i(TAG, "yt-dlp updated to $version")
            version
        }
    }

    /**
     * Refreshes yt-dlp when it has never been updated (the shipped binary lags YouTube's
     * changes and typically extracts nothing) or when the daily check is due. Failures are
     * non-fatal — the app keeps working with whatever binary is present.
     */
    suspend fun updateIfDue(): String? {
        val now = System.currentTimeMillis()
        val due = prefs.neverUpdated || prefs.isCheckDue(now)
        if (!due || !prefs.isRetryDue(now)) return null
        return try {
            update()
        } catch (t: Throwable) {
            Log.w(TAG, "background yt-dlp update failed", t)
            null
        }
    }

    // ── Extraction ────────────────────────────────────────────────────────────

    override suspend fun resolveChannel(handleOrUrl: String): ChannelMeta = withContext(dispatcher) {
        val url = normalizeChannelUrl(handleOrUrl) + "/videos"
        val parsed = runFlatPlaylist(url, playlistEnd = 1, cancellableLookup = true)
        val channelId = parsed.channelId
            ?: throw EngineException("Couldn't find that channel — check the handle or URL.")
        ChannelMeta(
            youtubeId = channelId,
            handle = parsed.uploaderId,
            title = parsed.channel ?: parsed.title ?: handleOrUrl,
            thumbnail = pickAvatar(parsed.thumbnails),
        )
    }

    override suspend fun listChannelVideos(
        channelYoutubeId: String,
        limit: Int,
    ): List<VideoMeta> = withContext(dispatcher) {
        val url = "https://www.youtube.com/channel/$channelYoutubeId/videos"
        val parsed = runFlatPlaylist(url, playlistEnd = limit, cancellableLookup = true)
        parsed.entries.mapNotNull { entry ->
            val id = entry?.id ?: return@mapNotNull null
            VideoMeta(
                youtubeId = id,
                title = entry.title ?: id,
                durationSeconds = entry.duration?.toLong(),
                thumbnail = entry.thumbnails.lastOrNull()?.url
                    ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                publishedAt = parseUploadDate(entry.uploadDate),
            )
        }
    }

    override suspend fun listChannelPlaylists(channelId: String, start: Int, end: Int): List<PlaylistMeta?> =
        withContext(dispatcher) {
            val url = "https://www.youtube.com/channel/$channelId/playlists"
            try {
                runFlatPlaylist(url, playlistEnd = end, playlistStart = start).playlists()
            } catch (e: EngineException) {
                if (e.cause?.message?.contains("does not have a playlists tab", ignoreCase = true) == true) {
                    emptyList()
                } else throw e
            }
        }

    override suspend fun listPlaylistVideos(playlistId: String, start: Int, end: Int): List<PlaylistVideo> =
        withContext(dispatcher) {
            val url = "https://www.youtube.com/playlist?list=$playlistId"
            runFlatPlaylist(url, playlistEnd = end, playlistStart = start).playlistVideos()
        }

    override suspend fun getVideoInfo(videoId: String): VideoDetails = withContext(dispatcher) {
        val raw = execute(watchUrl(videoId)) {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            // Public metadata may still be available when no media format is playable.
            addOption("--ignore-no-formats-error")
            addOption("--skip-download")
        }
        val parsed = parse<YtVideoJson>(raw, "video $videoId")
        VideoDetails(
            youtubeId = parsed.id,
            title = parsed.title ?: parsed.id,
            description = parsed.description,
            durationSeconds = parsed.duration?.toLong(),
            thumbnail = parsed.thumbnail,
            publishedAt = parseUploadDate(parsed.uploadDate),
            channelYoutubeId = parsed.channelId,
            channelTitle = parsed.channel,
            viewCount = parsed.viewCount,
        )
    }

    /** Drops a cached stream URL so the next resolve hits yt-dlp again (used on HTTP 403). */
    fun invalidateStream(videoId: String, mode: StreamMode) {
        streamCache.remove(cacheKey(videoId, mode))
    }

    /** Resolves a direct stream URL. Cached in-memory for [STREAM_TTL_MILLIS]. */
    suspend fun resolveStream(
        videoId: String,
        mode: StreamMode,
        forceRefresh: Boolean = false,
    ): ResolvedStream {
        val key = cacheKey(videoId, mode)
        if (forceRefresh) {
            streamCache.remove(key)
        } else {
            streamCache[key]?.let { cached ->
                if (cached.expiresAtMillis > System.currentTimeMillis()) return cached
                streamCache.remove(key)
            }
        }
        return withContext(dispatcher) {
            val format = when (mode) {
                StreamMode.AUDIO -> AUDIO_FORMAT
                StreamMode.VIDEO -> VIDEO_FORMAT
            }
            // No player_client pin: which YouTube clients hand out working URLs shifts under
            // yt-dlp's feet (android_vr, once the reliable choice, now returns only a dead
            // muxed format), and its maintainers keep the default set current. Pinning is how
            // this app breaks while up to date.
            val raw = execute(watchUrl(videoId), allowFirstRunUpdate = false) {
                addOption("--dump-single-json")
                addOption("--no-playlist")
                addOption("--skip-download")
                addOption("-f", format)
            }
            val parsed = parse<YtVideoJson>(raw, "stream $videoId")
            val stream = when (mode) {
                StreamMode.AUDIO -> audioStream(videoId, parsed)
                StreamMode.VIDEO -> videoStream(videoId, parsed)
            }
            streamCache[key] = stream
            stream
        }
    }

    private fun audioStream(videoId: String, parsed: YtVideoJson): ResolvedStream {
        val url = parsed.url ?: throw EngineException("No playable stream for that video.")
        return ResolvedStream(
            videoId = videoId,
            mode = StreamMode.AUDIO,
            url = url,
            httpHeaders = parsed.httpHeaders,
            mimeType = if (parsed.ext == "m4a") "audio/mp4" else null,
            expiresAtMillis = System.currentTimeMillis() + STREAM_TTL_MILLIS,
        )
    }

    /**
     * A `video+audio` selection puts its two tracks in `requested_formats`. The audio track is
     * cached under [StreamMode.AUDIO] as well, so the audio leg of a merged video item resolves
     * without a second yt-dlp run.
     */
    private fun videoStream(videoId: String, parsed: YtVideoJson): ResolvedStream {
        val expiresAtMillis = System.currentTimeMillis() + STREAM_TTL_MILLIS
        val video = parsed.requestedFormats.firstOrNull { it.url != null && it.hasVideo }
            ?: throw EngineException("No playable video stream for that video.")
        parsed.requestedFormats.firstOrNull { it.url != null && it.hasAudio && !it.hasVideo }
            ?.let { audio ->
                streamCache[cacheKey(videoId, StreamMode.AUDIO)] = ResolvedStream(
                    videoId = videoId,
                    mode = StreamMode.AUDIO,
                    url = audio.url!!,
                    httpHeaders = audio.httpHeaders,
                    mimeType = if (audio.ext == "m4a") "audio/mp4" else null,
                    expiresAtMillis = expiresAtMillis,
                )
            }
        return ResolvedStream(
            videoId = videoId,
            mode = StreamMode.VIDEO,
            url = video.url!!,
            httpHeaders = video.httpHeaders,
            mimeType = if (video.ext == "mp4") "video/mp4" else null,
            expiresAtMillis = expiresAtMillis,
        )
    }

    private fun cacheKey(videoId: String, mode: StreamMode) = "$videoId:$mode"

    // ── Internals ────────────────────────────────────────────────────────────

    private suspend fun runFlatPlaylist(
        url: String,
        playlistEnd: Int,
        playlistStart: Int = 1,
        cancellableLookup: Boolean = false,
    ): YtPlaylistJson {
        require(playlistStart >= 1 && playlistEnd >= playlistStart)
        val raw = execute(url, cancellableLookup = cancellableLookup) {
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--playlist-start", playlistStart.toString())
            addOption("--playlist-end", playlistEnd.toString())
            addOption("--skip-download")
        }
        val parsed = parse<YtPlaylistJson>(raw, "playlist $url")
        Log.i(TAG, "flat playlist $url -> ${raw.length} chars, ${parsed.entries.size} entries")
        return parsed
    }

    // ── Downloads ─────────────────────────────────────────────────────────────

    override suspend fun download(
        videoId: String,
        mode: StreamMode,
        targetDir: File,
        processId: String,
        onProgress: (percent: Int, etaSeconds: Long) -> Unit,
    ): File = withContext(dispatcher) {
        requireFreshEngine()
        if (mode == StreamMode.VIDEO && !ffmpegReady) {
            throw EngineException(DownloadFailure.VideoToolsUnavailable.message)
        }
        targetDir.mkdirs()
        val request = YoutubeDLRequest(watchUrl(videoId)).apply {
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--no-playlist")
            addOption("--force-overwrites")
            addOption("--retries", 3)
            addOption("--fragment-retries", 3)
            addOption("-f", if (mode == StreamMode.VIDEO) VIDEO_FORMAT else AUDIO_FORMAT)
            if (mode == StreamMode.VIDEO) addOption("--merge-output-format", "mp4")
            addOption("-o", File(targetDir, "$videoId.%(ext)s").path)
            addOption("--print", "after_move:filepath")
        }
        val response = try {
            YoutubeDL.getInstance().execute(request, processId) { progress, eta, _ ->
                onProgress(progress.roundToInt(), eta)
            }
        } catch (e: YoutubeDL.CanceledException) {
            throw DownloadCancelledException()
        } catch (t: Throwable) {
            Log.e(TAG, "yt-dlp download failed for $videoId", t)
            throw EngineException(friendlyMessage(t.message), t)
        }
        if (response.err.isNotBlank()) {
            Log.w(TAG, "yt-dlp stderr for download $videoId: ${response.err.take(500)}")
        }
        finishedFile(response.out, targetDir, videoId)
            ?: throw EngineException("The download finished but no file was produced.")
    }

    override fun cancelDownload(processId: String): Boolean =
        YoutubeDL.getInstance().destroyProcessById(processId)

    /**
     * `--print after_move:filepath` is the last stdout line, but progress lines share that
     * stream, so fall back to the largest finished file with the video's prefix.
     */
    private fun finishedFile(stdout: String, targetDir: File, videoId: String): File? {
        val printed = stdout.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            ?.let(::File)
        if (printed != null && printed.isFile && printed.parentFile == targetDir) return printed
        return targetDir.listFiles { file ->
            file.name.substringBefore('.') == videoId && !file.name.endsWith(".part")
        }?.maxByOrNull { it.length() }
    }

    private suspend fun execute(
        url: String,
        allowFirstRunUpdate: Boolean = true,
        cancellableLookup: Boolean = false,
        configure: YoutubeDLRequest.() -> Unit,
    ): String {
        if (allowFirstRunUpdate) requireFreshEngine() else requireReady()
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-warnings")
            addOption("--ignore-config")
            configure()
        }
        return try {
            val engine = YoutubeDL.getInstance()
            val response = if (cancellableLookup) {
                // This runs on the extraction dispatcher. Stop only this lookup's child process.
                currentCoroutineContext().ensureActive()
                val id = "lookup-${UUID.randomUUID()}"
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { runCatching { engine.destroyProcessById(id) } }
                    if (continuation.isActive) {
                        continuation.resumeWith(runCatching { engine.execute(request, id) { _, _, _ -> } })
                    }
                }
            } else engine.execute(request)
            if (response.err.isNotBlank()) Log.w(TAG, "yt-dlp stderr for $url: ${response.err.take(500)}")
            response.out
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.e(TAG, "yt-dlp failed for $url", t)
            throw EngineException(friendlyMessage(t.message), t)
        }
    }

    private inline fun <reified T> parse(raw: String, what: String): T = try {
        json.decodeFromString<T>(raw.trim())
    } catch (t: Throwable) {
        Log.e(TAG, "could not parse yt-dlp output for $what", t)
        throw EngineException(
            "Couldn't read YouTube's response. Update yt-dlp in Settings and try again.",
            t,
        )
    }

    private suspend fun requireReady() {
        if (_initState.value !is InitState.Ready) {
            val state = initialize()
            if (state !is InitState.Ready) {
                throw EngineException("The yt-dlp engine failed to start. Check Settings.")
            }
        }
    }

    /**
     * Gate for extraction calls: the yt-dlp shipped inside youtubedl-android is normally months
     * old and silently returns empty results against current YouTube, so the very first
     * extraction waits for an update before running.
     */
    private suspend fun requireFreshEngine() {
        requireReady()
        if (prefs.neverUpdated && prefs.isRetryDue(System.currentTimeMillis())) {
            runCatching { performUpdate() }
                .onFailure { Log.w(TAG, "first-run yt-dlp update failed; using bundled binary", it) }
        }
    }

    private fun watchUrl(videoId: String) = "https://www.youtube.com/watch?v=$videoId"

    private fun pickAvatar(thumbnails: List<YtThumbnail>): String? =
        thumbnails.firstOrNull { it.id?.contains("avatar") == true }?.url
            ?: thumbnails.lastOrNull()?.url

    companion object {
        private const val TAG = "YtdlpEngine"
        const val DEFAULT_LIST_LIMIT = 100

        private const val AUDIO_FORMAT = "bestaudio[ext=m4a]/bestaudio"

        // YouTube no longer serves its combined audio+video files — their URLs still resolve
        // but every download returns 403 — so video is fetched as two adaptive tracks that the
        // player merges (see StreamMediaSourceFactory). AVC + m4a keep hardware decoding
        // available on older devices; 1080p caps bitrate at what a phone screen benefits from.
        private const val VIDEO_FORMAT =
            "bestvideo[ext=mp4][vcodec^=avc][height<=1080]+bestaudio[ext=m4a]/" +
                "bestvideo[ext=mp4][height<=1080]+bestaudio/bestvideo+bestaudio"

        private const val STREAM_TTL_MILLIS = 30L * 60 * 1000 // 30 min, well under ~6h expiry
    }
}

internal fun parseUploadDate(uploadDate: String?): Long? {
    if (uploadDate.isNullOrBlank()) return null
    return try {
        LocalDate.parse(uploadDate, DateTimeFormatter.BASIC_ISO_DATE)
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    } catch (_: java.time.format.DateTimeParseException) {
        null
    }
}
