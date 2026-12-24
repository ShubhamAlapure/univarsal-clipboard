package com.universalsync.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

class LocalSyncDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    "universalsync_local.db",
    null,
    1,
) {
    private val imagesDir = File(context.applicationContext.filesDir, "cached_images").apply { mkdirs() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE clipboard_history (
                id TEXT PRIMARY KEY,
                source_device_id TEXT,
                source_device_name TEXT NOT NULL,
                content_type TEXT NOT NULL,
                text_preview TEXT,
                full_text TEXT,
                mime_type TEXT,
                file_size INTEGER,
                image_width INTEGER,
                image_height INTEGER,
                local_image_path TEXT,
                local_thumbnail_path TEXT,
                content_hash TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                is_favorite INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                sync_state TEXT NOT NULL DEFAULT 'synced'
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_history_pinned_created ON clipboard_history(is_pinned DESC, created_at_ms DESC)")
        db.execSQL("CREATE INDEX idx_history_hash ON clipboard_history(content_hash)")

        db.execSQL(
            """
            CREATE TABLE pending_uploads (
                id TEXT PRIMARY KEY,
                content_type TEXT NOT NULL,
                text_body TEXT,
                image_path TEXT,
                thumbnail_path TEXT,
                mime_type TEXT,
                image_width INTEGER,
                image_height INTEGER,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                attempt_count INTEGER NOT NULL DEFAULT 0,
                next_retry_at_ms INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun upsertHistoryItem(item: LocalClipboardItem) {
        val cv = ContentValues().apply {
            put("id", item.id)
            put("source_device_id", item.sourceDeviceId)
            put("source_device_name", item.sourceDeviceName)
            put("content_type", item.contentType.wireValue)
            put("text_preview", item.textPreview)
            put("full_text", item.fullText)
            put("mime_type", item.mimeType)
            if (item.fileSize != null) put("file_size", item.fileSize) else putNull("file_size")
            if (item.imageWidth != null) put("image_width", item.imageWidth) else putNull("image_width")
            if (item.imageHeight != null) put("image_height", item.imageHeight) else putNull("image_height")
            put("local_image_path", item.localImagePath)
            put("local_thumbnail_path", item.localThumbnailPath)
            put("content_hash", item.contentHash)
            put("is_pinned", if (item.isPinned) 1 else 0)
            put("is_favorite", if (item.isFavorite) 1 else 0)
            put("created_at_ms", item.createdAtEpochMs)
            put("sync_state", item.syncState)
        }
        writableDatabase.insertWithOnConflict("clipboard_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun replaceSyncedItems(items: List<LocalClipboardItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("clipboard_history", "sync_state = ?", arrayOf("synced"))
            for (item in items) {
                upsertHistoryItem(item)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun loadHistory(limit: Int = 200): List<LocalClipboardItem> {
        val out = mutableListOf<LocalClipboardItem>()
        readableDatabase.rawQuery(
            "SELECT * FROM clipboard_history ORDER BY is_pinned DESC, created_at_ms DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    LocalClipboardItem(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        sourceDeviceId = c.getString(c.getColumnIndexOrThrow("source_device_id")),
                        sourceDeviceName = c.getString(c.getColumnIndexOrThrow("source_device_name")),
                        contentType = ClipboardContentType.fromWire(c.getString(c.getColumnIndexOrThrow("content_type"))),
                        textPreview = c.getString(c.getColumnIndexOrThrow("text_preview")),
                        fullText = c.getString(c.getColumnIndexOrThrow("full_text")),
                        mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
                        fileSize = c.getIndexOrNull("file_size")?.let { if (c.isNull(it)) null else c.getLong(it) },
                        imageWidth = c.getIndexOrNull("image_width")?.let { if (c.isNull(it)) null else c.getInt(it) },
                        imageHeight = c.getIndexOrNull("image_height")?.let { if (c.isNull(it)) null else c.getInt(it) },
                        localImagePath = c.getString(c.getColumnIndexOrThrow("local_image_path")),
                        localThumbnailPath = c.getString(c.getColumnIndexOrThrow("local_thumbnail_path")),
                        contentHash = c.getString(c.getColumnIndexOrThrow("content_hash")),
                        isPinned = c.getInt(c.getColumnIndexOrThrow("is_pinned")) == 1,
                        isFavorite = c.getInt(c.getColumnIndexOrThrow("is_favorite")) == 1,
                        createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                        syncState = c.getString(c.getColumnIndexOrThrow("sync_state")),
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun deleteHistoryItem(itemId: String) {
        writableDatabase.delete("clipboard_history", "id = ?", arrayOf(itemId))
        removeCachedImages(itemId)
    }

    @Synchronized
    fun clearHistory(includePinned: Boolean) {
        if (includePinned) {
            writableDatabase.delete("clipboard_history", null, null)
            imagesDir.listFiles()?.forEach { it.delete() }
        } else {
            writableDatabase.delete("clipboard_history", "is_pinned = 0", null)
        }
    }

    @Synchronized
    fun clearImages(includePinned: Boolean) {
        val db = writableDatabase
        val query = if (includePinned) {
            "SELECT id FROM clipboard_history WHERE content_type = 'image'"
        } else {
            "SELECT id FROM clipboard_history WHERE content_type = 'image' AND is_pinned = 0"
        }
        val ids = mutableListOf<String>()
        db.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                ids.add(c.getString(0))
            }
        }

        if (includePinned) {
            db.delete("clipboard_history", "content_type = ?", arrayOf("image"))
            imagesDir.listFiles()?.forEach { it.delete() }
            db.delete("pending_uploads", "content_type = ?", arrayOf("image"))
        } else {
            db.delete("clipboard_history", "content_type = ? AND is_pinned = 0", arrayOf("image"))
            for (id in ids) {
                removeCachedImages(id)
            }
            db.delete("pending_uploads", "content_type = ? AND is_pinned = 0", arrayOf("image"))
        }
    }

    @Synchronized
    fun updateSyncState(itemId: String, state: String) {
        val cv = ContentValues().put("sync_state", state).let {
            ContentValues().apply { put("sync_state", state) }
        }
        writableDatabase.update("clipboard_history", cv, "id = ?", arrayOf(itemId))
    }

    @Synchronized
    fun enqueuePending(upload: PendingUpload) {
        val cv = ContentValues().apply {
            put("id", upload.id)
            put("content_type", upload.contentType.wireValue)
            put("text_body", upload.text)
            put("image_path", upload.imagePath)
            put("thumbnail_path", upload.thumbnailPath)
            put("mime_type", upload.mimeType)
            if (upload.imageWidth != null) put("image_width", upload.imageWidth) else putNull("image_width")
            if (upload.imageHeight != null) put("image_height", upload.imageHeight) else putNull("image_height")
            put("is_pinned", if (upload.isPinned) 1 else 0)
            put("attempt_count", upload.attemptCount)
            put("next_retry_at_ms", upload.nextRetryAtEpochMs)
            put("created_at_ms", upload.createdAtEpochMs)
        }
        writableDatabase.insertWithOnConflict("pending_uploads", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun loadPendingUploads(): List<PendingUpload> {
        val list = mutableListOf<PendingUpload>()
        readableDatabase.rawQuery("SELECT * FROM pending_uploads ORDER BY created_at_ms ASC", null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    PendingUpload(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        contentType = ClipboardContentType.fromWire(c.getString(c.getColumnIndexOrThrow("content_type"))),
                        text = c.getString(c.getColumnIndexOrThrow("text_body")),
                        imagePath = c.getString(c.getColumnIndexOrThrow("image_path")),
                        thumbnailPath = c.getString(c.getColumnIndexOrThrow("thumbnail_path")),
                        mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
                        imageWidth = c.getIndexOrNull("image_width")?.let { if (c.isNull(it)) null else c.getInt(it) },
                        imageHeight = c.getIndexOrNull("image_height")?.let { if (c.isNull(it)) null else c.getInt(it) },
                        isPinned = c.getInt(c.getColumnIndexOrThrow("is_pinned")) == 1,
                        attemptCount = c.getInt(c.getColumnIndexOrThrow("attempt_count")),
                        nextRetryAtEpochMs = c.getLong(c.getColumnIndexOrThrow("next_retry_at_ms")),
                        createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                    ),
                )
            }
        }
        return list
    }

    @Synchronized
    fun markPendingRetry(id: String, nextAttempt: Int, nextRetryAtMs: Long) {
        val cv = ContentValues().apply {
            put("attempt_count", nextAttempt)
            put("next_retry_at_ms", nextRetryAtMs)
        }
        writableDatabase.update("pending_uploads", cv, "id = ?", arrayOf(id))
    }

    @Synchronized
    fun removePendingUpload(id: String) {
        writableDatabase.delete("pending_uploads", "id = ?", arrayOf(id))
    }

    fun existingCachedImagePath(itemId: String, suffix: String): String? {
        val target = File(imagesDir, "$itemId.$suffix")
        return target.takeIf { it.exists() && it.length() > 0L }?.absolutePath
    }

    fun saveCachedImage(itemId: String, suffix: String, data: ByteArray): String {
        val target = File(imagesDir, "$itemId.$suffix")
        target.writeBytes(data)
        return target.absolutePath
    }

    fun removeCachedImages(itemId: String) {
        imagesDir.listFiles { file -> file.name.startsWith("$itemId.") }?.forEach { it.delete() }
    }

    private fun android.database.Cursor.getIndexOrNull(col: String): Int? {
        val idx = getColumnIndex(col)
        return if (idx >= 0) idx else null
    }
}
