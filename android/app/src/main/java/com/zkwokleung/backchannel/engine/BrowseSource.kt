package com.zkwokleung.backchannel.engine

import kotlinx.serialization.Serializable

/** Both listing methods use one-based, inclusive ranges. */
interface BrowseSource {
    suspend fun getVideoInfo(videoId: String): VideoDetails
    suspend fun listChannelPlaylists(channelId: String, start: Int, end: Int): List<PlaylistMeta?>
    suspend fun listPlaylistVideos(playlistId: String, start: Int, end: Int): List<PlaylistVideo>
}

@Serializable
data class PlaylistMeta(val id: String, val title: String, val thumbnail: String?, val count: Int?)

@Serializable
data class PlaylistVideo(
    val id: String?,
    val title: String,
    val thumbnail: String?,
    val durationSeconds: Long?,
    val publishedAt: Long?,
    val channelId: String?,
    val channelTitle: String?,
)

private fun YtFlatEntry.cover() = thumbnail ?: thumbnails.lastOrNull()?.url

internal fun YtPlaylistJson.playlists() = entries.map { entry ->
    val id = entry?.id?.takeIf { it.isNotBlank() } ?: return@map null
    PlaylistMeta(id, entry.title ?: id, entry.cover(), entry.playlistCount)
}

internal fun YtPlaylistJson.playlistVideos() = entries.map { raw ->
    val entry = raw ?: YtFlatEntry()
    val unavailable = entry.availability in setOf("private", "premium_only", "subscriber_only", "needs_auth") ||
        entry.title in setOf("[Private video]", "[Deleted video]", "[Unavailable video]")
    val id = entry.id?.takeUnless { unavailable || it.isBlank() }
    PlaylistVideo(
        id = id,
        title = entry.title ?: id ?: "Unavailable video",
        thumbnail = entry.cover() ?: id?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
        durationSeconds = entry.duration?.toLong(),
        publishedAt = entry.timestamp?.times(1000L) ?: parseUploadDate(entry.uploadDate),
        channelId = entry.channelId,
        channelTitle = entry.channel ?: entry.uploader,
    )
}
