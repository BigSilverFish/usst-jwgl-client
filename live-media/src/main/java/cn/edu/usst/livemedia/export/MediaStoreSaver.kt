package cn.edu.usst.livemedia.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

enum class MediaBucket { VIDEO, AUDIO, DOCUMENT }

data class SavedFileResult(
    val uri: Uri,
    val displayName: String,
    val displayPath: String,
    val localFile: File? = null
)

interface PendingMediaTarget : AutoCloseable {
    val outputStream: OutputStream
    val displayName: String
    val displayPath: String
    fun commit(): SavedFileResult
    fun abort()
}

object MediaStoreSaver {
    private const val SUBDIR = "USST_Live"

    fun openTarget(
        context: Context,
        bucket: MediaBucket,
        fileName: String,
        mimeType: String
    ): PendingMediaTarget {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            openMediaStoreQTarget(context.applicationContext, bucket, fileName, mimeType)
        } else {
            openLegacyFileTarget(context.applicationContext, bucket, fileName, mimeType)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun openMediaStoreQTarget(
        context: Context,
        bucket: MediaBucket,
        fileName: String,
        mimeType: String
    ): PendingMediaTarget {
        val resolver = context.contentResolver
        val (collection, relativeDir) = when (bucket) {
            MediaBucket.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/$SUBDIR"
            MediaBucket.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MUSIC}/$SUBDIR"
            MediaBucket.DOCUMENT -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection, values)
            ?: return openLegacyFileTarget(context, bucket, fileName, mimeType)

        val stream = try {
            resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法打开 MediaStore 输出流: $uri")
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }

        return object : PendingMediaTarget {
            override val outputStream: OutputStream = stream
            override val displayName: String = fileName
            override val displayPath: String = "$relativeDir/$fileName"
            private var closed = false

            override fun commit(): SavedFileResult {
                close()
                val doneValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                return SavedFileResult(uri = uri, displayName = fileName, displayPath = displayPath)
            }

            override fun abort() {
                close()
                runCatching { resolver.delete(uri, null, null) }
            }

            override fun close() {
                if (!closed) {
                    closed = true
                    runCatching { stream.flush() }
                    runCatching { stream.close() }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openLegacyFileTarget(
        context: Context,
        bucket: MediaBucket,
        fileName: String,
        mimeType: String
    ): PendingMediaTarget {
        val envType = when (bucket) {
            MediaBucket.VIDEO -> Environment.DIRECTORY_MOVIES
            MediaBucket.AUDIO -> Environment.DIRECTORY_MUSIC
            MediaBucket.DOCUMENT -> Environment.DIRECTORY_DOWNLOADS
        }
        val publicDir = File(Environment.getExternalStoragePublicDirectory(envType), SUBDIR)
        val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
            publicDir
        } else {
            File(context.getExternalFilesDir(envType) ?: context.filesDir, SUBDIR).apply { mkdirs() }
        }
        val targetFile = uniqueFile(targetDir, fileName)
        val stream = FileOutputStream(targetFile)

        return object : PendingMediaTarget {
            override val outputStream: OutputStream = stream
            override val displayName: String = targetFile.name
            override val displayPath: String = targetFile.absolutePath
            private var closed = false

            override fun commit(): SavedFileResult {
                close()
                runCatching {
                    MediaScannerConnection.scanFile(context, arrayOf(targetFile.absolutePath), arrayOf(mimeType), null)
                }
                return SavedFileResult(
                    uri = Uri.fromFile(targetFile),
                    displayName = targetFile.name,
                    displayPath = targetFile.absolutePath,
                    localFile = targetFile
                )
            }

            override fun abort() {
                close()
                runCatching { targetFile.delete() }
            }

            override fun close() {
                if (!closed) {
                    closed = true
                    runCatching { stream.flush() }
                    runCatching { stream.close() }
                }
            }
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var idx = 1
        while (candidate.exists() && idx < 999) {
            candidate = File(dir, "$base($idx)$ext")
            idx++
        }
        return candidate
    }
}
