package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.SourceType
import java.io.InputStream
import java.io.OutputStream

data class StorageStats(
    val totalBytes: Long,
    val freeBytes: Long
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
}

interface FileSystemBackend {
    val sourceType: SourceType

    suspend fun list(path: String): Result<List<FileItem>>

    suspend fun exists(path: String): Boolean

    suspend fun createDirectory(parentPath: String, name: String): Result<Unit>

    suspend fun createFile(parentPath: String, name: String): Result<Unit>

    suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit = {}
    ): Result<Unit>

    suspend fun rename(item: FileItem, newName: String): Result<Unit>

    suspend fun readBytes(path: String, maxBytes: Long = 4L * 1024L * 1024L): Result<ByteArray>

    suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit>

    suspend fun openInputStream(path: String): Result<InputStream>

    suspend fun openOutputStream(path: String, sizeHint: Long = -1L): Result<OutputStream>

    suspend fun setPermissions(
        path: String,
        octalMode: String,
        owner: String? = null,
        group: String? = null,
        recursive: Boolean = false
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Изменение прав не поддерживается для $sourceType"))

    suspend fun getStorageStats(path: String): StorageStats? = null
}
