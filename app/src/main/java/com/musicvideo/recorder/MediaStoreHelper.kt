package com.musicvideo.recorder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream

/**
 * Copies the finished, app-private MP4 into the public Movies collection so
 * it shows up in the user's gallery / video apps.
 */
object MediaStoreHelper {

    fun publishToMovies(context: Context, file: File): Uri? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MusicVideoRecorder")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val itemUri = resolver.insert(collection, values) ?: return null

                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(file).use { input -> input.copyTo(out) }
                }

                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                itemUri
            } else {
                @Suppress("DEPRECATION")
                val publicDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "MusicVideoRecorder"
                )
                publicDir.mkdirs()
                val destFile = File(publicDir, file.name)
                file.copyTo(destFile, overwrite = true)

                // Trigger a media scan so it appears in the gallery immediately.
                android.media.MediaScannerConnection.scanFile(
                    context, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null
                )
                Uri.fromFile(destFile)
            }
        } catch (e: Exception) {
            null
        }
    }
}
