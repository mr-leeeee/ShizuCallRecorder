/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.kitsumed.shizucallrecorder.ui.viewmodels

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kitsumed.shizucallrecorder.R
import com.kitsumed.shizucallrecorder.data.AppPreferences
import com.kitsumed.shizucallrecorder.data.call.CallDirection
import com.kitsumed.shizucallrecorder.system.storage.SafHelper
import com.kitsumed.shizucallrecorder.utils.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TEMPLATE_TOKENS = Regex("\\{[^}]+\\}|[^_]+")

/**
 * ViewModel for the recordings list screen.
 * Scans the SAF recording folder and exposes a reactive list of recordings.
 */
class RecordingsViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val preferences = AppPreferences(appContext)

    // ----- State -----

    /** All recordings found in the SAF folder, newest first. */
    private val _recordings = MutableStateFlow<List<RecordingItem>>(emptyList())
    val recordings: StateFlow<List<RecordingItem>> = _recordings.asStateFlow()

    /** Whether a scan is in progress. */
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** Error message if scan failed. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Filter state. */
    private val _filter = MutableStateFlow(RecordingFilter(direction = CallDirection.INCOMING))
    val filter: StateFlow<RecordingFilter> = _filter.asStateFlow()

    /** Sort order applied to the visible list. */
    private val _sort = MutableStateFlow(RecordingSort.NEWEST)
    val sort: StateFlow<RecordingSort> = _sort.asStateFlow()

    /** Filtered and sorted recordings based on current settings. */
    val filteredRecordings: StateFlow<List<RecordingItem>> = combine(recordings, filter, sort) { list: List<RecordingItem>, f: RecordingFilter, s: RecordingSort ->
        val visible = list.filter { it.matches(f) }
        when (s) {
            RecordingSort.NEWEST -> visible.sortedByDescending { it.dateMillis }
            RecordingSort.OLDEST -> visible.sortedBy { it.dateMillis }
            RecordingSort.NAME -> visible.sortedBy { it.fileName.lowercase() }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())

    init {
        _filter.value = RecordingFilter(
            direction = when (preferences.getRecordingsDefaultFilter()) {
                "all" -> null
                "out" -> CallDirection.OUTGOING
                else -> CallDirection.INCOMING
            }
        )
    }

    // ----- Public API -----

    /** Refreshes the recordings list by re-scanning the SAF folder. */
    fun scanRecordings() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            val result = try {
                withContext(Dispatchers.IO) { scanRecordingsSync() }
            } catch (e: Exception) {
                AppLogger.e("Failed to scan recordings", e)
                _error.value = appContext.getString(R.string.recordings_folder_error)
                emptyList()
            }
            _recordings.value = result
            _isLoading.value = false
        }
    }

    /** Updates the filter and triggers recomputation. */
    fun updateFilter(newFilter: RecordingFilter) {
        _filter.value = newFilter
    }

    fun setSort(newSort: RecordingSort) {
        _sort.value = newSort
    }

    /** Marks or unmarks a recording as important so auto-delete skips it. */
    fun toggleImportant(item: RecordingItem) {
        val next = !item.isImportant
        val ids = preferences.getImportantRecordings().toMutableSet()
        if (next) ids.add(item.documentId) else ids.remove(item.documentId)
        ids.remove(item.fileName) // migrate entries saved before the document-ID key change
        preferences.setImportantRecordings(ids)
        _recordings.value = _recordings.value.map {
            if (it.uri == item.uri) it.copy(isImportant = next) else it
        }
    }

    /** Deletes the selected recordings from SAF storage and removes them from the list. */
    fun deleteRecordings(items: List<RecordingItem>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                items.filter { item ->
                    runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, Uri.parse(item.uri)) }
                        .getOrElse {
                            AppLogger.e("Failed to delete recording: ${item.uri}", it)
                            false
                        }
                }
            }
            if (deleted.isNotEmpty()) {
                val ids = preferences.getImportantRecordings().toMutableSet()
                deleted.forEach {
                    ids.remove(it.documentId)
                    ids.remove(it.fileName)
                }
                preferences.setImportantRecordings(ids)
                val deletedUris = deleted.map { it.uri }.toSet()
                _recordings.value = _recordings.value.filterNot { it.uri in deletedUris }
            }
        }
    }

    /** Gets total size of all recordings. */
    fun getTotalSize(): Long {
        return _recordings.value.sumOf { it.sizeBytes }
    }

    /** Gets total count of recordings. */
    fun getTotalCount(): Int {
        return _recordings.value.size
    }

    // ----- Private scanning logic -----

    private suspend fun scanRecordingsSync(): List<RecordingItem> {
        val folderUri = preferences.getRecordingFolderUri()
        if (folderUri == null || !SafHelper.isFolderValid(appContext, folderUri)) {
            _error.value = appContext.getString(R.string.recordings_folder_error)
            return emptyList()
        }

        val template = preferences.getFileNameTemplate()
        val important = preferences.getImportantRecordings()
        // One query returns every child with size/date instead of two binder calls per file.
        // Recordings are always written directly into the chosen folder, so subfolders are skipped.
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            folderUri,
            DocumentsContract.getTreeDocumentId(folderUri)
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val results = mutableListOf<RecordingItem>()

        appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val dateCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)

            while (cursor.moveToNext()) {
                val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                if (name == null || !isRecordingFile(name)) continue
                val id = if (idCol >= 0) cursor.getString(idCol) else continue
                val parsed = parseByTemplate(template, name)
                results.add(
                    RecordingItem(
                        uri = DocumentsContract.buildDocumentUriUsingTree(folderUri, id).toString(),
                        documentId = id,
                        fileName = name,
                        sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                        dateMillis = if (dateCol >= 0) cursor.getLong(dateCol) else 0L,
                        mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "audio/*" else "audio/*",
                        callerName = parsed.callerName,
                        phoneNumber = parsed.phoneNumber,
                        direction = parsed.direction,
                        isImportant = name in important || id in important
                    )
                )
            }
        } ?: run {
            _error.value = appContext.getString(R.string.recordings_folder_error)
            return emptyList()
        }

        return results.sortedByDescending { it.dateMillis }
    }

    private data class ParsedName(
        val callerName: String?,
        val phoneNumber: String?,
        val direction: CallDirection?
    )

    /** Extracts metadata by aligning the saved file name with the configured template. */
    private fun parseByTemplate(template: String, fileName: String): ParsedName {
        val parts = fileName.substringBeforeLast('.').split('_')
        // Split on "_" but keep "{caller_name}" and friends as single tokens.
        val tokens = TEMPLATE_TOKENS.findAll(template).map { it.value }.toList()
        // The formatter collapses "__" when the contact name is unknown, so one slot disappears.
        val slots = tokens.sumOf { if (it == "{date}") 2 else 1 }
        val callerSlotMissing = template.contains("{caller_name}") && parts.size == slots - 1
        var index = 0
        var callerName: String? = null
        var phoneNumber: String? = null
        var direction: CallDirection? = null

        for (token in tokens) {
            when (token) {
                "{date}" -> index += 2 // yyyyMMdd_HHmmss.SSSZ contains one underscore
                "{caller_name}" -> if (!callerSlotMissing) callerName = parts.getOrNull(index++).takeIf { !it.isNullOrEmpty() }
                "{phone_number}" -> phoneNumber = parts.getOrNull(index++).takeIf { !it.isNullOrEmpty() }
                "{direction}" -> direction = when (parts.getOrNull(index++)) {
                    "in" -> CallDirection.INCOMING
                    "out" -> CallDirection.OUTGOING
                    else -> null
                }
                else -> index++
            }
            if (index >= parts.size) break
        }

        // Fallback for files recorded with a different template than the current one.
        if (direction == null) {
            direction = when {
                fileName.contains("_in_") || fileName.contains("_in.") -> CallDirection.INCOMING
                fileName.contains("_out_") || fileName.contains("_out.") -> CallDirection.OUTGOING
                else -> null
            }
        }
        return ParsedName(callerName, phoneNumber, direction)
    }

    private fun isRecordingFile(name: String): Boolean {
        // The file-name template may omit {direction}, so any audio file in the chosen folder is a recording.
        return name.endsWith(".ogg") || name.endsWith(".m4a") || name.endsWith(".aac") || name.endsWith(".3gp")
    }
}

/**
 * Represents a single recording file in the list.
 */
data class RecordingItem(
    val uri: String,
    val documentId: String,
    val fileName: String,
    val sizeBytes: Long,
    val dateMillis: Long,
    val mimeType: String,
    val callerName: String? = null,
    val phoneNumber: String? = null,
    val direction: CallDirection? = null,
    val isImportant: Boolean = false
) {
    val displayName: String
        get() = fileName.substringBeforeLast('.').takeIf { it.isNotEmpty() } ?: fileName

    val extension: String
        get() = fileName.substringAfterLast('.').takeIf { it.isNotEmpty() } ?: ""

    val formattedDate: String
        get() = Instant.ofEpochMilli(dateMillis).atZone(ZoneId.systemDefault()).format(DATE_FORMAT)

    companion object {
        // Shared because every row reads this on each recomposition; SimpleDateFormat is not thread-safe.
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())
    }

    val formattedSize: String
        get() = formatBytes(sizeBytes)

    fun matches(filter: RecordingFilter): Boolean {
        if (filter.direction != null && direction != filter.direction) return false
        val q = filter.query?.lowercase()
        if (!q.isNullOrEmpty() && !fileName.lowercase().contains(q) &&
            !callerName.orEmpty().lowercase().contains(q) &&
            !phoneNumber.orEmpty().lowercase().contains(q)) {
            return false
        }
        if (filter.importantOnly && !isImportant) return false
        return true
    }
}

internal fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        bytes < 1024 * 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}

/**
 * Filter criteria for the recordings list.
 */
enum class RecordingSort { NEWEST, OLDEST, NAME }

data class RecordingFilter(
    val direction: CallDirection? = null,
    val query: String? = null,        // search in filename, caller name, phone number
    val importantOnly: Boolean = false
) {
    fun copyWith(
        direction: CallDirection? = this.direction,
        query: String? = this.query,
        importantOnly: Boolean = this.importantOnly
    ): RecordingFilter = RecordingFilter(direction, query, importantOnly)
}