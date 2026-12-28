package com.zkwokleung.backchannel.engine

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseSourceTest {
    @Test fun mapsPlaylistMetadata() {
        val page = Json.decodeFromString<YtPlaylistJson>(
            """{"entries":[{"id":"PL1","title":"Mix","playlist_count":3,"thumbnails":[{"url":"cover"}]},null,{"id":"PL2"}]}"""
        )
        assertEquals(listOf(PlaylistMeta("PL1", "Mix", "cover", 3), null, PlaylistMeta("PL2", "PL2", null, null)), page.playlists())
    }

    @Test fun preservesSlotsAndDuplicates() {
        val videos = Json.decodeFromString<YtPlaylistJson>(
            """{"entries":[
                {"id":"A","title":"First","channel_id":"UC1","channel":"Artist","duration":12.5,"upload_date":"19700102","thumbnail":"img"},
                {"id":"B","title":"[Deleted video]"},null,{"id":"C","availability":"private"},
                {"id":"A","uploader":"Artist","timestamp":123},{"id":"D","availability":"unlisted"}
            ]}"""
        ).playlistVideos()
        assertEquals(listOf("A", null, null, null, "A", "D"), videos.map { it.id })
        assertEquals(PlaylistVideo("A", "First", "img", 12, 86400000, "UC1", "Artist"), videos.first())
        assertEquals("Artist", videos[4].channelTitle)
        assertEquals(123000L, videos[4].publishedAt)
    }
}
