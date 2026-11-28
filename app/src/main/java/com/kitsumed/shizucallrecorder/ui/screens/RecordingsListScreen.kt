/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.kitsumed.shizucallrecorder.ui.screens

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kitsumed.shizucallrecorder.R
import com.kitsumed.shizucallrecorder.data.call.CallDirection
import com.kitsumed.shizucallrecorder.ui.viewmodels.RecordingsViewModel
import com.kitsumed.shizucallrecorder.ui.viewmodels.RecordingItem
import com.kitsumed.shizucallrecorder.ui.viewmodels.RecordingSort
import com.kitsumed.shizucallrecorder.ui.viewmodels.formatBytes
import com.kitsumed.shizucallrecorder.utils.AppLogger
import kotlinx.coroutines.delay

/**
 * Screen showing the list of recordings with filtering and playback.
 */
@Composable
fun RecordingsListScreen() {
    val context = LocalContext.current
    val viewModel: RecordingsViewModel = viewModel()

    val recordings by viewModel.filteredRecordings.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()

    var showDeleteConfirm by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<List<RecordingItem>>(emptyList()) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedUris by remember { mutableStateOf<Set<String>>(emptySet()) }
    var playing by remember { mutableStateOf<RecordingItem?>(null) }
    var isPaused by remember { mutableStateOf(false) }
    var playPosition by remember { mutableStateOf(0) }
    var playDuration by remember { mutableStateOf(0) }
    var playbackSpeed by remember { mutableStateOf(1f) }
    val playbackSpeeds = listOf(1f, 1.25f, 1.5f, 2f)
    val player = remember { MediaPlayer() }

    // Re-scan on every visit so recordings saved while the app was open appear immediately.
    LaunchedEffect(Unit) { viewModel.scanRecordings() }

    DisposableEffect(Unit) {
        onDispose { player.release() }
    }

    fun stopPlayback() {
        try { player.reset() } catch (e: Exception) { AppLogger.w("Playback reset failed: ${e.message}") }
        playing = null
        isPaused = false
        playPosition = 0
        playDuration = 0
        playbackSpeed = 1f
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed
        runCatching { player.setPlaybackParams(PlaybackParams().setSpeed(speed).setPitch(1f)) }
            .onFailure { AppLogger.w("Playback speed change failed: ${it.message}") }
    }

    fun enterSelection(item: RecordingItem? = null) {
        stopPlayback()
        selectionMode = true
        selectedUris = if (item != null) setOf(item.uri) else emptySet()
    }

    fun exitSelection() {
        selectionMode = false
        selectedUris = emptySet()
    }

    fun toggleSelection(item: RecordingItem) {
        selectedUris = if (item.uri in selectedUris) selectedUris - item.uri else selectedUris + item.uri
    }

    LaunchedEffect(playing?.uri, isPaused) {
        if (playing != null && !isPaused) {
            while (true) {
                delay(500)
                playPosition = runCatching { player.currentPosition }.getOrNull() ?: break
            }
        }
    }

    // Stats
    val totalCount = viewModel.getTotalCount()
    val totalSize = viewModel.getTotalSize()
    val statsText = "${stringResource(R.string.recordings_count, totalCount)} · ${formatBytes(totalSize)}"

    Column(modifier = Modifier.fillMaxSize()) {
        // Keep the header visible so the filter chips never shift under the status bar on an empty result.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Text(
                text = statsText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (selectionMode) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.selected_count, selectedUris.size),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    selectedUris = if (selectedUris.size == recordings.size) emptySet() else recordings.map { it.uri }.toSet()
                }) {
                    Text(stringResource(if (selectedUris.size == recordings.size) R.string.contact_unselect_all else R.string.contact_select_all))
                }
                TextButton(
                    onClick = {
                        pendingDelete = recordings.filter { it.uri in selectedUris }
                        showDeleteConfirm = true
                    },
                    enabled = selectedUris.isNotEmpty()
                ) {
                    Text(stringResource(R.string.general_delete))
                }
                TextButton(onClick = { exitSelection() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        } else {
            // Filters: all recordings are shown by default; newest first.
            val chipColors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                labelColor = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = filter.direction == null && !filter.importantOnly,
                    onClick = { viewModel.updateFilter(filter.copyWith(direction = null, importantOnly = false)) },
                    label = { Text(stringResource(R.string.filter_all)) },
                    colors = chipColors
                )
                FilterChip(
                    selected = filter.direction == CallDirection.INCOMING,
                    onClick = { viewModel.updateFilter(filter.copyWith(direction = CallDirection.INCOMING, importantOnly = false)) },
                    label = { Text(stringResource(R.string.general_incoming)) },
                    colors = chipColors
                )
                FilterChip(
                    selected = filter.direction == CallDirection.OUTGOING,
                    onClick = { viewModel.updateFilter(filter.copyWith(direction = CallDirection.OUTGOING, importantOnly = false)) },
                    label = { Text(stringResource(R.string.general_outgoing)) },
                    colors = chipColors
                )
                FilterChip(
                    selected = filter.importantOnly,
                    onClick = { viewModel.updateFilter(filter.copyWith(importantOnly = !filter.importantOnly, direction = null)) },
                    label = { Text(stringResource(R.string.filter_important)) },
                    colors = chipColors
                )
                FilterChip(
                    selected = false,
                    onClick = { enterSelection() },
                    label = { Text(stringResource(R.string.select_recordings)) },
                    colors = chipColors
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        viewModel.setSort(
                            when (sort) {
                                RecordingSort.NEWEST -> RecordingSort.OLDEST
                                RecordingSort.OLDEST -> RecordingSort.NAME
                                RecordingSort.NAME -> RecordingSort.NEWEST
                            }
                        )
                    },
                    label = {
                        Text(
                            stringResource(
                                when (sort) {
                                    RecordingSort.NEWEST -> R.string.sort_newest
                                    RecordingSort.OLDEST -> R.string.sort_oldest
                                    RecordingSort.NAME -> R.string.sort_name
                                }
                            )
                        )
                    },
                    colors = chipColors
                )
            }
            OutlinedTextField(
                value = filter.query ?: "",
                onValueChange = { viewModel.updateFilter(filter.copyWith(query = it)) },
                label = { Text(stringResource(R.string.filter_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // Content
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
            if (isLoading) {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            } else if (error != null) {
                ErrorState(message = error!!, onRetry = { viewModel.scanRecordings() })
            } else if (recordings.isEmpty()) {
                EmptyState(onRefresh = { viewModel.scanRecordings() })
            } else {
                RecordingsList(
                    recordings = recordings,
                    selectionMode = selectionMode,
                    selectedUris = selectedUris,
                    onItemClick = { item ->
                        if (selectionMode) {
                            toggleSelection(item)
                        } else if (playing?.uri == item.uri) {
                            stopPlayback()
                        } else {
                            try {
                                player.reset()
                                player.setDataSource(context, Uri.parse(item.uri))
                                player.setOnPreparedListener {
                                    playDuration = it.duration
                                    playPosition = 0
                                    isPaused = false
                                    setPlaybackSpeed(playbackSpeed)
                                    it.start()
                                }
                                player.setOnCompletionListener { stopPlayback() }
                                player.setOnErrorListener { _, what, extra ->
                                    AppLogger.w("Playback failed ($what/$extra): ${item.uri}")
                                    stopPlayback()
                                    true
                                }
                                player.prepareAsync()
                                playing = item
                            } catch (e: Exception) {
                                AppLogger.e("Failed to play recording: ${item.uri}", e)
                            }
                        }
                    },
                    onItemLongClick = { item ->
                        if (selectionMode) toggleSelection(item) else enterSelection(item)
                    },
                    onShareClick = { item ->
                        shareRecording(context, item)
                    },
                    onToggleImportant = { item ->
                        viewModel.toggleImportant(item)
                    }
                )
            }

            playing?.let { current ->
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 88.dp, bottom = 88.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${stringResource(R.string.now_playing)}: ${current.displayName}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            setPlaybackSpeed(playbackSpeeds.firstOrNull { it > playbackSpeed } ?: playbackSpeeds.first())
                        }) {
                            Text("${playbackSpeed}x")
                        }
                        TextButton(onClick = {
                            if (isPaused) {
                                player.start()
                                isPaused = false
                            } else {
                                player.pause()
                                isPaused = true
                            }
                        }) {
                            Text(stringResource(if (isPaused) R.string.playback_resume else R.string.playback_pause))
                        }
                        TextButton(onClick = { stopPlayback() }) {
                            Text(stringResource(R.string.playback_stop))
                        }
                    }
                    val seekRange = 0f..playDuration.coerceAtLeast(1).toFloat()
                    Slider(
                        value = playPosition.toFloat().coerceIn(seekRange),
                        onValueChange = {
                            playPosition = it.toInt()
                            runCatching { player.seekTo(it.toInt()) }
                        },
                        valueRange = seekRange,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            FloatingActionButton(
                onClick = { viewModel.scanRecordings() },
                modifier = Modifier.padding(bottom = 88.dp, end = 16.dp),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh_recordings))
            }
        }
    }

    // Delete confirmation dialog
    if (showDeleteConfirm) {
        DeleteConfirmationDialog(
            message = stringResource(R.string.delete_recordings_confirm, pendingDelete.size),
            onConfirm = {
                stopPlayback() // release the file descriptor before deleting
                viewModel.deleteRecordings(pendingDelete)
                exitSelection()
            },
            onDismiss = {
                showDeleteConfirm = false
                pendingDelete = emptyList()
            }
        )
    }
}

// ===== Components =====

@Composable
fun RecordingsList(
    recordings: List<RecordingItem>,
    selectionMode: Boolean,
    selectedUris: Set<String>,
    onItemClick: (RecordingItem) -> Unit,
    onItemLongClick: (RecordingItem) -> Unit,
    onShareClick: (RecordingItem) -> Unit,
    onToggleImportant: (RecordingItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items(recordings, key = { it.uri }) { item ->
            RecordingCard(
                item = item,
                selected = item.uri in selectedUris,
                selectionMode = selectionMode,
                onClick = { onItemClick(item) },
                onLongClick = { onItemLongClick(item) },
                onShare = { onShareClick(item) },
                onToggleImportant = { onToggleImportant(item) }
            )
        }
    }
}

@Composable
fun RecordingCard(
    item: RecordingItem,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onShare: () -> Unit,
    onToggleImportant: () -> Unit
) {
    val directionIcon = when (item.direction) {
        CallDirection.INCOMING -> Icons.Filled.PhoneInTalk
        CallDirection.OUTGOING -> Icons.Filled.Mic
        null -> Icons.Filled.PlayArrow
    }
    val directionColor = when (item.direction) {
        CallDirection.INCOMING -> MaterialTheme.colorScheme.primary
        CallDirection.OUTGOING -> MaterialTheme.colorScheme.tertiary
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                RoundedCornerShape(8.dp)
            )
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onClick() }, onLongPress = { onLongClick() })
            }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = directionIcon,
            contentDescription = null,
            tint = directionColor,
            modifier = Modifier.size(32.dp)
        )
        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = item.formattedSize,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = item.formattedDate,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!selectionMode) {
            IconButton(onClick = onToggleImportant, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (item.isImportant) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = stringResource(R.string.mark_important),
                    tint = if (item.isImportant) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.general_share),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun EmptyState(onRefresh: () -> Unit) {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                modifier = Modifier.size(64.dp)
            )
            Text(
                text = stringResource(R.string.no_recordings_found),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.no_recordings_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onRefresh,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Text(stringResource(R.string.refresh_recordings))
            }
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: () -> Unit) {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Error,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(64.dp)
            )
            Text(
                text = stringResource(R.string.recordings_load_error),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
fun DeleteConfirmationDialog(
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_recording)) },
        text = { Text(message) },
        confirmButton = {
            Button(
                onClick = { onConfirm(); onDismiss() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(stringResource(R.string.general_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

// ===== Helpers =====

private fun shareRecording(context: Context, item: RecordingItem) {
    try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        val chooser = Intent.createChooser(intent, context.getString(R.string.share_recording))
        context.startActivity(chooser)
    } catch (e: Exception) {
        AppLogger.e("Failed to share recording: ${item.uri}", e)
    }
}
