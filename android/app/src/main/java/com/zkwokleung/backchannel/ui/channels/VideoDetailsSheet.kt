package com.zkwokleung.backchannel.ui.channels

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.zkwokleung.backchannel.data.BrowseRepository
import com.zkwokleung.backchannel.data.db.VideoEntity
import com.zkwokleung.backchannel.engine.StreamMode
import com.zkwokleung.backchannel.engine.VideoDetails
import com.zkwokleung.backchannel.ui.common.formatDate
import com.zkwokleung.backchannel.ui.common.formatDuration
import kotlinx.coroutines.CancellationException
import java.text.NumberFormat
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoDetailsSheet(
    video: VideoEntity,
    channel: String?,
    repository: BrowseRepository,
    dismiss: () -> Unit,
    play: (StreamMode) -> Unit,
) {
    var info by remember(video.youtubeId) { mutableStateOf<VideoDetails?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(video.youtubeId, attempt) {
        loading = true
        failed = false
        try {
            info = repository.details(video.youtubeId) { info = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(info?.title?.takeUnless { it.isBlank() || it == video.youtubeId } ?: video.title,
                style = MaterialTheme.typography.titleLarge)
            (info?.channelTitle ?: channel)?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.titleSmall)
            }
            val metadata = listOfNotNull(
                (info?.publishedAt ?: video.publishedAt)?.let { formatDate(it, ZoneOffset.UTC) },
                (info?.durationSeconds ?: video.durationSeconds)?.takeIf { it >= 0 }?.let { formatDuration(it) },
                info?.viewCount?.let { if (it == 1L) "1 view" else "${NumberFormat.getIntegerInstance().format(it)} views" },
            )
            if (metadata.isNotEmpty()) {
                Text(metadata.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ play(StreamMode.AUDIO) }, Modifier.weight(1f)) { Text("Listen") }
                OutlinedButton({ play(StreamMode.VIDEO) }, Modifier.weight(1f)) { Text("Watch") }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) TextButton(onClick = { attempt++ }) { Text("Couldn’t refresh details. Retry") }
            info?.description?.takeIf { it.isNotBlank() }?.let { description ->
                HorizontalDivider()
                Text("Description", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
                val color = MaterialTheme.colorScheme.primary
                val body = remember(description, color) {
                    buildAnnotatedString {
                        append(description)
                        Regex("""https?://[^\s<>]+""").findAll(description).forEach { match ->
                            val url = match.value.trimEnd('.', ',', ')', ';')
                            val style = SpanStyle(color, textDecoration = TextDecoration.Underline)
                            addLink(LinkAnnotation.Url(url, TextLinkStyles(style)),
                                match.range.first, match.range.first + url.length)
                        }
                    }
                }
                SelectionContainer { Text(body, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}
