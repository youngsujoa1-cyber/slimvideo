package com.youngsu.slimvideo.compress

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log

/**
 * 압축이 끝난 뒤 **사용자가 원할 때만** 원본 영상을 지우는 도우미.
 *
 * Android 11 이상에서는 [MediaStore.createDeleteRequest] 로 시스템 확인 창을 띄운다
 * (사용자가 직접 확인해야만 지워진다 — 앱이 몰래 지울 수 없다).
 * 파일 앱(SAF)에서 고른 문서는 [DocumentsContract.deleteDocument] 로 지운다.
 */
object SourceCleanup {

    private const val TAG = "SourceCleanup"

    /** 시스템 삭제 확인 창을 쓸 수 있는지 */
    fun supportsSystemRequest(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** 모두 MediaStore 항목일 때만 시스템 확인 창을 만들 수 있다 */
    fun canUseSystemRequest(uris: List<Uri>): Boolean =
        supportsSystemRequest() && uris.isNotEmpty() && uris.all { isMediaStoreUri(it) }

    private fun isMediaStoreUri(uri: Uri): Boolean =
        uri.authority == MediaStore.AUTHORITY || uri.authority?.startsWith("media") == true

    /**
     * 파일 앱이 준 문서 URI(`content://…documents/document/video%3A1234`)를
     * MediaStore URI 로 바꾼다. 모두 바꿀 수 있을 때만 목록을 돌려준다 (아니면 null).
     */
    fun toMediaStoreUris(context: Context, uris: List<Uri>): List<Uri>? {
        val mapped = ArrayList<Uri>(uris.size)
        for (uri in uris) {
            val one = toMediaStoreUri(context, uri) ?: return null
            mapped.add(one)
        }
        return if (mapped.isEmpty()) null else mapped
    }

    private fun toMediaStoreUri(context: Context, uri: Uri): Uri? {
        if (isMediaStoreUri(uri)) return uri
        val documentId = runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri) else null
        }.getOrNull() ?: return null
        val parts = documentId.split(":")
        if (parts.size != 2) return null
        val id = parts[1].toLongOrNull() ?: return null
        val collection = when (parts[0]) {
            "video" -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            "image" -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            "audio" -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else -> return null
        }
        return ContentUris.withAppendedId(collection, id)
    }

    /** 시스템 삭제 확인 창 (실패하면 null → 직접 삭제로 넘어간다) */
    fun createDeleteRequest(context: Context, uris: List<Uri>): IntentSender? {
        if (!canUseSystemRequest(uris)) return null
        return runCatching {
            val pending: PendingIntent = MediaStore.createDeleteRequest(
                context.contentResolver, uris
            )
            pending.intentSender
        }.onFailure { Log.w(TAG, "삭제 확인 창을 만들지 못했습니다", it) }.getOrNull()
    }

    /**
     * 확인 창을 쓸 수 없을 때(Android 10 이하·파일 앱 문서) 직접 지운다.
     * @return 지운 개수
     */
    fun deleteDirect(context: Context, uris: List<Uri>): Int {
        val resolver: ContentResolver = context.contentResolver
        var deleted = 0
        for (uri in uris) {
            val ok = runCatching {
                if (DocumentsContract.isDocumentUri(context, uri)) {
                    DocumentsContract.deleteDocument(resolver, uri)
                } else {
                    resolver.delete(uri, null, null) > 0
                }
            }.onFailure { Log.w(TAG, "원본을 지우지 못했습니다: $uri", it) }.getOrDefault(false)
            if (ok) deleted++
        }
        return deleted
    }
}
