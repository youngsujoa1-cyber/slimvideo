package com.youngsu.slimvideo.compress

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/**
 * 결과 저장.
 *
 * - 영상 압축: Movies/SlimVideo
 * - GIF 움짤: Pictures/SlimVideo
 * - 오디오(.m4a): Music/SlimVideo
 *
 * Android 10 이상은 MediaStore(권한 필요 없음), Android 8~9 는 외부 저장소에 직접 쓴다.
 * 인코더는 임시 파일에 쓰고, 완성된 뒤에 갤러리로 복사한다.
 */
object OutputStore {

    private const val TAG = "OutputStore"
    private const val VIDEO_FOLDER = "SlimVideo"
    private const val IMAGE_FOLDER = "SlimVideo"
    private const val AUDIO_FOLDER = "SlimVideo"

    fun tempFile(context: Context, extension: String = "mp4"): File {
        // 큰 영상도 담을 수 있도록 외부 앱 전용 폴더를 먼저 쓰고, 없으면 캐시에 쓴다
        val base = context.getExternalFilesDir(null) ?: context.cacheDir
        val dir = File(base, "compress")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "slim_${System.currentTimeMillis()}_${(0..999).random()}.$extension")
    }

    /** 결과를 담을 만한 여유 공간이 있는지 (원본의 40% 정도면 충분) */
    fun hasSpaceFor(context: Context, sourceBytes: Long): Boolean {
        val base = context.getExternalFilesDir(null) ?: context.cacheDir
        val free = runCatching { base.usableSpace }.getOrDefault(Long.MAX_VALUE)
        val needed = (sourceBytes * 0.4).toLong().coerceAtLeast(8L * 1024 * 1024)
        return free > needed
    }

    /** 결과 파일 이름 — 원본 이름을 알아볼 수 있게 남긴다 */
    fun targetName(sourceName: String, mode: Int): String {
        val base = baseName(sourceName)
        val suffix = when (mode) {
            CompressMath.MODE_KEEP_QUALITY -> "slim"
            CompressMath.MODE_BALANCE -> "share"
            CompressMath.MODE_LIGHT -> "light"
            else -> "fit"
        }
        return "${base}_${suffix}_${System.currentTimeMillis() % 100000}.mp4"
    }

    fun targetGifName(sourceName: String): String =
        "${baseName(sourceName)}_${System.currentTimeMillis() % 100000}.gif"

    fun targetAudioName(sourceName: String): String =
        "${baseName(sourceName)}_${System.currentTimeMillis() % 100000}.m4a"

    private fun baseName(sourceName: String): String =
        sourceName.substringBeforeLast('.').ifBlank { "video" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .take(60)

    fun save(context: Context, tempFile: File, displayName: String): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveWithMediaStore(
                context, tempFile, displayName, "video/mp4",
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                Environment.DIRECTORY_MOVIES + File.separator + VIDEO_FOLDER
            )
        } else {
            saveLegacy(
                context, tempFile, displayName, "video/mp4",
                Environment.DIRECTORY_MOVIES, "video/mp4"
            )
        }

    fun saveGif(context: Context, tempFile: File, displayName: String): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveWithMediaStore(
                context, tempFile, displayName, "image/gif",
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                Environment.DIRECTORY_PICTURES + File.separator + IMAGE_FOLDER
            )
        } else {
            saveLegacy(
                context, tempFile, displayName, "image/gif",
                Environment.DIRECTORY_PICTURES, "image/gif"
            )
        }

    fun saveAudio(context: Context, tempFile: File, displayName: String): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveWithMediaStore(
                context, tempFile, displayName, "audio/mp4",
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                Environment.DIRECTORY_MUSIC + File.separator + AUDIO_FOLDER
            )
        } else {
            saveLegacy(
                context, tempFile, displayName, "audio/mp4",
                Environment.DIRECTORY_MUSIC, "audio/mp4"
            )
        }

    private fun saveWithMediaStore(
        context: Context,
        tempFile: File,
        displayName: String,
        mime: String,
        collection: Uri,
        relativePath: String
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw CompressException(CompressError.STORAGE)
        try {
            resolver.openOutputStream(uri)?.use { output ->
                tempFile.inputStream().use { input -> input.copyTo(output, 256 * 1024) }
            } ?: throw CompressException(CompressError.STORAGE)
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            Log.w(TAG, "MediaStore 저장 실패", t)
            throw if (t is CompressException) t else CompressException(CompressError.STORAGE, t)
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context,
        tempFile: File,
        displayName: String,
        mime: String,
        publicDirectory: String,
        scanMime: String
    ): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(publicDirectory), VIDEO_FOLDER)
        if (!dir.exists() && !dir.mkdirs()) throw CompressException(CompressError.STORAGE)
        val target = File(dir, displayName)
        try {
            tempFile.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
            }
        } catch (t: Throwable) {
            runCatching { target.delete() }
            throw CompressException(CompressError.STORAGE, t)
        }
        MediaScannerConnection.scanFile(
            context, arrayOf(target.absolutePath), arrayOf(scanMime), null
        )
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            target
        )
    }
}
