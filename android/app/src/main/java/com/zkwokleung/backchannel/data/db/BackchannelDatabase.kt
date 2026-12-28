package com.zkwokleung.backchannel.data.db

import android.content.Context
import com.zkwokleung.backchannel.data.BrowseCache
import com.zkwokleung.backchannel.data.BrowseDao
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChannelEntity::class,
        VideoEntity::class,
        WatchlistEntity::class,
        WatchlistItemEntity::class,
        PlaybackStateEntity::class,
        DownloadEntity::class,
        BrowseCache::class,
    ],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
    exportSchema = true,
)
abstract class BackchannelDatabase : RoomDatabase() {
    abstract fun browseDao(): BrowseDao
    abstract fun channelDao(): ChannelDao
    abstract fun videoDao(): VideoDao
    abstract fun watchlistDao(): WatchlistDao
    abstract fun playbackDao(): PlaybackDao
    abstract fun downloadDao(): DownloadDao

    companion object {
        fun build(context: Context): BackchannelDatabase =
            Room.databaseBuilder(context, BackchannelDatabase::class.java, "backchannel.db")
                .build()
    }
}
