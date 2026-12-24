package com.example.ultralightrecorder.storage

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.example.ultralightrecorder.settings.SortOption
import java.io.File

data class OutputTarget(
    val uri: Uri,
    val displayName: String,
    val fileDescriptor: ParcelFileDescriptor
)

data class RecordingEntry(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateAddedSec: Long
)

/**
 * Akses MediaStore yang hemat memori:
 * - Tidak memindai penyimpanan secara terus-menerus.
 * - Menggunakan IS_PENDING pada Android 10+ agar file belum final tidak tampil rusak di galeri.
 * - Thumbnail dibuat hanya saat diminta (lazy) dan dibatasi oleh LruCache kecil.
 */
class MediaStoreRepository(private val context: Context) {

    private val resolver: ContentResolver = context.contentResolver

    // Cache thumbnail terbatas agar RAM tetap rendah saat scroll daftar rekaman.
    private val thumbnailCache = object : LruCache<Long, Bitmap>(24) {}

    fun availableStorageBytes(): Long {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        return try {
            val stat = StatFs(dir.path)
            stat.availableBytes
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
    }

    fun hasSufficientStorage(minBytes: Long = 100L * 1024L * 1024L): Boolean {
        return availableStorageBytes() >= minBytes
    }

    fun createVideoOutput(fileNameBase: String, albumName: String): OutputTarget? {
        val displayName = if (fileNameBase.endsWith(".mp4", ignoreCase = true)) {
            fileNameBase
        } else {
            "$fileNameBase.mp4"
        }

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$albumName")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            } else {
                val moviesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    albumName
                )
                if (!moviesDir.exists()) moviesDir.mkdirs()
                put(MediaStore.Video.Media.DATA, File(moviesDir, displayName).absolutePath)
            }
        }

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val uri = resolver.insert(collection, values) ?: return null
        return try {
            val pfd = resolver.openFileDescriptor(uri, "rw") ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            OutputTarget(uri = uri, displayName = displayName, fileDescriptor = pfd)
        } catch (_: Throwable) {
            resolver.delete(uri, null, null)
            null
        }
    }

    fun finalizeOutput(uri: Uri, success: Boolean) {
        if (!success) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {}
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            try {
                resolver.update(uri, values, null, null)
            } catch (_: Throwable) {}
        }
    }

    fun listRecordings(albumName: String, sort: SortOption): List<RecordingEntry> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED
        )

        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Video.Media.DATA} LIKE ?"
        }
        val selectionArgs = arrayOf("%$albumName%")

        val sortOrder = when (sort) {
            SortOption.DATE_DESC -> "${MediaStore.Video.Media.DATE_ADDED} DESC"
            SortOption.NAME_ASC -> "${MediaStore.Video.Media.DISPLAY_NAME} ASC"
            SortOption.SIZE_DESC -> "${MediaStore.Video.Media.SIZE} DESC"
        }

        val items = mutableListOf<RecordingEntry>()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        resolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id)
                items += RecordingEntry(
                    id = id,
                    uri = uri,
                    displayName = cursor.getString(nameCol) ?: "recording.mp4",
                    sizeBytes = cursor.getLong(sizeCol),
                    durationMs = cursor.getLong(durCol),
                    dateAddedSec = cursor.getLong(dateCol)
                )
            }
        }
        return items
    }

    fun loadThumbnailLazy(entry: RecordingEntry, widthPx: Int = 240, heightPx: Int = 135): Bitmap? {
        thumbnailCache.get(entry.id)?.let { return it }
        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.loadThumbnail(entry.uri, Size(widthPx, heightPx), null)
            } else {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, entry.uri)
                    retriever.getFrameAtTime(0L)
                } finally {
                    retriever.release()
                }
            }
        } catch (_: Throwable) {
            null
        }
        if (bmp != null) {
            thumbnailCache.put(entry.id, bmp)
        }
        return bmp
    }

    fun deleteRecording(entry: RecordingEntry): Boolean {
        thumbnailCache.remove(entry.id)
        return try {
            resolver.delete(entry.uri, null, null) > 0
        } catch (_: Throwable) {
            false
        }
    }

    fun clearThumbnailCache() {
        thumbnailCache.evictAll()
    }
}
