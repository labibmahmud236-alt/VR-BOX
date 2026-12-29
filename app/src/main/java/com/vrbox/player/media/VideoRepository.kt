package com.vrbox.player.media

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import java.io.File

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val fileName: String,
    val path: String,
    val folder: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModified: Long,
    val width: Int,
    val height: Int
)

data class FolderSummary(val folder: String, val count: Int, val totalDurationMs: Long)

enum class VideoSort { NAME, DATE, DURATION, SIZE }

/**
 * Reads all videos known to MediaStore (which includes Download/, Movies/, DCIM/ and every
 * other folder on shared storage) and handles thumbnails and deletion.
 */
class VideoRepository(private val context: Context) {

    fun hasVideoAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ==
                PackageManager.PERMISSION_GRANTED
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun loadVideos(): List<VideoItem> {
        val out = ArrayList<VideoItem>()
        val cr = context.contentResolver
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection: Array<String> = if (Build.VERSION.SDK_INT >= 29) {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.RELATIVE_PATH,
                MediaStore.Video.Media.DATA
            )
        } else {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DATA
            )
        }
        try {
            cr.query(
                collection, projection, null, null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val iSize = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val iDate = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val iW = c.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val iH = c.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val iData = c.getColumnIndex(MediaStore.Video.Media.DATA)
                val iRel = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH) else -1

                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val data = if (iData >= 0) (c.getString(iData) ?: "") else ""
                    val rel = if (iRel >= 0) (c.getString(iRel) ?: "") else ""
                    val folder = deriveFolder(rel, data)
                    val name = c.getString(iName) ?: File(data).name.ifEmpty { "Video $id" }
                    val title = name.substringBeforeLast('.', name)
                    out.add(
                        VideoItem(
                            id = id,
                            uri = ContentUris.withAppendedId(collection, id),
                            title = title,
                            fileName = name,
                            path = data,
                            folder = folder,
                            durationMs = c.getLong(iDur),
                            sizeBytes = c.getLong(iSize),
                            dateModified = c.getLong(iDate) * 1000L,
                            width = c.getInt(iW),
                            height = c.getInt(iH)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun deriveFolder(relativePath: String, dataPath: String): String {
        var p = relativePath.replace('\\', '/').trim('/')
        if (p.isEmpty() && dataPath.isNotEmpty()) {
            val idx = dataPath.indexOf("/storage/emulated/0/")
            p = if (idx >= 0) dataPath.substring(idx + "/storage/emulated/0/".length).substringBeforeLast('/', "")
            else dataPath.substringBeforeLast('/', "")
        }
        return p.ifEmpty { "Internal storage" }
    }

    fun summarize(videos: List<VideoItem>): List<FolderSummary> {
        return videos.groupBy { it.folder }
            .map { (folder, list) -> FolderSummary(folder, list.size, list.sumOf { it.durationMs }) }
            .sortedBy { it.folder.lowercase() }
    }

    fun loadThumbnail(item: VideoItem): android.graphics.Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                context.contentResolver.loadThumbnail(item.uri, Size(320, 180), null)
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Deletes a video file and removes it from MediaStore.
     * Returns null on success, or a human-readable error.
     */
    fun delete(item: VideoItem): String? {
        // 1) With "all files access" (or WRITE_EXTERNAL_STORAGE on Android 8-10) a direct file
        //    delete needs no system dialog, which matters because VR users cannot touch the screen.
        if (hasAllFilesAccess() && item.path.isNotEmpty()) {
            val f = File(item.path)
            if (f.exists() && f.delete()) {
                MediaScannerConnection.scanFile(context, arrayOf(item.path), null, null)
                try {
                    context.contentResolver.delete(item.uri, null, null)
                } catch (_: Exception) {
                }
                return null
            }
        }
        // 2) Fall back to MediaStore delete (works for files the app owns or with legacy access).
        return try {
            val rows = context.contentResolver.delete(item.uri, null, null)
            if (rows > 0) null else "Could not delete the file. Allow all-files access in Setup."
        } catch (e: SecurityException) {
            "Delete needs all-files access. Open Setup and allow all files access."
        } catch (e: Exception) {
            e.message ?: "Delete failed"
        }
    }
}
