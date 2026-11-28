/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.kitsumed.shizucallrecorder.services.recording

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.kitsumed.shizucallrecorder.data.AppPreferences
import com.kitsumed.shizucallrecorder.system.storage.SafHelper
import com.kitsumed.shizucallrecorder.utils.AppLogger

/**
 * Deletes recordings older than the configured retention period from the user-selected recording folder.
 */
object RecordingCleanupManager {

    // Only files that carry the app's direction tag ("_in" / "_out") and an audio extension
    // used by this app are considered, so unrelated files in the folder are never touched.
    // The "_" after the tag is optional: anonymous calls produce names like "..._in.ogg".
    private val RECORDING_FILE_REGEX = Regex("^.*_(in|out)(_.*)?\\.(ogg|m4a|aac|3gp)$", RegexOption.IGNORE_CASE)

    /**
     * Removes recordings whose last-modified date is older than [days] from the selected folder.
     *
     * @param context App context used to resolve the recording folder URI.
     * @param days Retention period in days. Values <= 0 disable cleanup.
     * @return The number of deleted files.
     */
    private fun findOldRecordings(context: Context, days: Int): List<Pair<Uri, String>> {
        if (days <= 0) return emptyList()

        val folderUri = AppPreferences(context).getRecordingFolderUri()
        if (!SafHelper.isFolderValid(context, folderUri)) {
            AppLogger.w("Auto-delete skipped: recording folder is missing or not writable")
            return emptyList()
        }

        val cutoff = System.currentTimeMillis() - days * 86_400_000L
        val important = AppPreferences(context).getImportantRecordings()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            folderUri,
            DocumentsContract.getTreeDocumentId(folderUri)
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val results = mutableListOf<Pair<Uri, String>>()

        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val dateCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            while (cursor.moveToNext()) {
                val fileName = if (nameCol >= 0) cursor.getString(nameCol) else continue
                if (!RECORDING_FILE_REGEX.matches(fileName)) continue
                val id = if (idCol >= 0) cursor.getString(idCol) else continue
                // Legacy entries stored the file name; new entries use the stable document ID.
                if (fileName in important || id in important) continue
                val mtime = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                if (mtime == 0L || mtime >= cutoff) continue
                results += DocumentsContract.buildDocumentUriUsingTree(folderUri, id) to fileName
            }
        } ?: AppLogger.w("Auto-delete skipped: could not query the recording folder")

        return results
    }

    /** Number of files that would be deleted right now with the current retention setting. */
    fun countOldRecordings(context: Context, days: Int): Int = findOldRecordings(context, days).size

    fun cleanupOldRecordings(context: Context, days: Int): Int {
        var deletedCount = 0

        findOldRecordings(context, days).forEach { (uri, fileName) ->
            if (DocumentsContract.deleteDocument(context.contentResolver, uri)) {
                deletedCount++
                AppLogger.i("Auto-delete removed old recording: $fileName")
            } else {
                AppLogger.w("Auto-delete failed to remove: $fileName")
            }
        }

        AppLogger.i("Auto-delete finished: removed $deletedCount recording(s) older than $days day(s)")
        return deletedCount
    }
}