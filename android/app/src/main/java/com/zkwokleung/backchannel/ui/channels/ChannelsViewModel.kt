package com.zkwokleung.backchannel.ui.channels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zkwokleung.backchannel.data.ChannelRepository
import com.zkwokleung.backchannel.data.PlaybackRepository
import com.zkwokleung.backchannel.data.db.ChannelEntity
import com.zkwokleung.backchannel.data.db.ResumeItem
import com.zkwokleung.backchannel.playback.QueueEntry
import com.zkwokleung.backchannel.playback.QueuePlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AddChannelState(
    val visible: Boolean = false,
    val inProgress: Boolean = false,
    val error: String? = null,
)

class ChannelsViewModel(
    private val repository: ChannelRepository,
    playback: PlaybackRepository,
    private val queuePlayer: QueuePlayer,
) : ViewModel() {
    val resumeItem = playback.observeResumeItem()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun resume(item: ResumeItem) {
        queuePlayer.playQueue(listOf(QueueEntry(item.videoId, item.title, item.channelTitle, item.thumbnail)), 0)
    }

    val channels: StateFlow<List<ChannelEntity>> = repository.observeChannels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _addState = MutableStateFlow(AddChannelState())
    val addState: StateFlow<AddChannelState> = _addState.asStateFlow()

    private var lookup: Job? = null
    private val refreshJobs = mutableMapOf<String, Job>()
    val uploads = repository.uploads

    fun openLookup() {
        _addState.value = AddChannelState(visible = true)
    }

    fun addChannel(input: String) {
        if (input.isBlank() || _addState.value.inProgress) return
        _addState.value = AddChannelState(visible = true, inProgress = true)
        lookup = viewModelScope.launch {
            val channel = try {
                repository.addChannel(input.trim())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _addState.value = AddChannelState(visible = true, error = error.message ?: "Could not add channel")
                return@launch
            }
            _addState.value = AddChannelState()
            loadUploads(channel.youtubeId)
        }
    }

    fun cancelLookup() {
        lookup?.cancel()
        _addState.value = AddChannelState()
    }

    fun loadUploads(id: String) {
        if (refreshJobs[id]?.isActive == true) return
        refreshJobs[id] = viewModelScope.launch {
            try {
                repository.refreshVideos(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The repository exposes the failure to both the list and detail screens.
            } finally {
                refreshJobs.remove(id)
            }
        }
    }

    fun removeChannel(youtubeId: String) {
        val job = refreshJobs.remove(youtubeId)
        job?.cancel()
        viewModelScope.launch {
            job?.join()
            repository.removeChannel(youtubeId)
        }
    }
}
