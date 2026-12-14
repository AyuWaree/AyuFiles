package com.ayuware.filemanager.data.fs

import android.os.StatFs
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

class LocalFileSystem : FileSystemBackend {
    override val sourceType: SourceType = SourceType.LOCAL

    override suspend fun list(path: String): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(FormatUtils.normalizeUnixPath(path))
            if (!dir.exists()) {
                throw IOException("Путь не существует: ${dir.absolutePath}")
            }
            if (!dir.isDirectory) {
                throw IOException("Не является папкой: ${dir.absolutePath}")
            }
            val files = dir.listFiles()
                ?: throw IOException(
                    "Нет доступа к папке ${dir.absolutePath}. Проверьте разрешение на доступ ко всем файлам или используйте Root."
                )

            files.map { file -> toFileItem(file) }
        }
    }

    private fun toFileItem(file: File): FileItem {
        val nioPath = file.toPath()
        val isSymlink = runCatching { Files.isSymbolicLink(nioPath) }.getOrDefault(false)
        val target = if (isSymlink) {
            runCatching { Files.readSymbolicLink(nioPath).toString() }.getOrNull()
        } else null
        val isDir = if (isSymlink) {
            runCatching { Files.isDirectory(nioPath) }.getOrDefault(file.isDirectory)
        } else {
            file.isDirectory
        }
        return FileItem(
            name = file.name.ifEmpty { "/" },
            path = file.absolutePath,
            isDirectory = isDir,
            isSymlink = isSymlink,
            symlinkTarget = target,
            size = if (isDir) 0L else file.length(),
            lastModified = file.lastModified(),
            permissions = buildBasicPermissions(file),
            sourceType = SourceType.LOCAL
        )
    }

    private fun buildBasicPermissions(file: File): String {
        val r = if (file.canRead()) 'r' else '-'
        val w = if (file.canWrite()) 'w' else '-'
        val x = if (file.canExecute() || file.isDirectory) 'x' else '-'
        return "$r$w$x------"
    }

    override suspend fun stat(path: String): FileItem? = withContext(Dispatchers.IO) {
        val file = File(FormatUtils.normalizeUnixPath(path))
        val exists = file.exists() || runCatching {
            Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        }.getOrDefault(false)
        if (!exists) null else toFileItem(file)
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(FormatUtils.normalizeUnixPath(path))
        file.exists() || runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
    }

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = File(parentPath, name)
                if (target.exists()) throw IOException("Объект '$name' уже существует")
                if (!target.mkdirs()) throw IOException("Не удалось создать папку '$name'")
                Unit
            }
        }

    override suspend fun createFile(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = File(parentPath, name)
                if (target.exists()) throw IOException("Файл '$name' уже существует")
                target.parentFile?.mkdirs()
                if (!target.createNewFile()) throw IOException("Не удалось создать файл '$name'")
                Unit
            }
        }

    override suspend fun createSymlink(linkPath: String, targetPath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val link = Paths.get(FormatUtils.normalizeUnixPath(linkPath))
                val target = Paths.get(targetPath)
                Files.createSymbolicLink(link, target)
                Unit
            }
        }

    override suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            for (item in items) {
                val target = File(item.path)
                deleteRecursive(target, onProgress)
            }
        }
    }

    private fun deleteRecursive(file: File, onProgress: (String) -> Unit) {
        onProgress(file.name)
        val isSymlink = runCatching {
            Files.isSymbolicLink(file.toPath())
        }.getOrDefault(false)

        if (!isSymlink && file.isDirectory) {
            file.listFiles()?.forEach { child ->
                deleteRecursive(child, onProgress)
            }
        }
        if (runCatching { Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(file.exists())) {
            if (!file.delete()) {
                throw IOException("Не удалось удалить: ${file.absolutePath}")
            }
        }
    }

    override suspend fun rename(item: FileItem, newName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(item.path)
                val parent = src.parentFile ?: throw IOException("Некорректный путь")
                val dst = File(parent, newName)
                if (dst.exists()) throw IOException("'$newName' уже существует")
                if (!src.renameTo(dst)) throw IOException("Не удалось переименовать '${item.name}'")
                Unit
            }
        }

    override suspend fun move(srcPath: String, dstPath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(FormatUtils.normalizeUnixPath(srcPath))
                val dst = File(FormatUtils.normalizeUnixPath(dstPath))
                dst.parentFile?.mkdirs()
                runCatching {
                    Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }.onFailure {
                    if (dst.exists() && !dst.delete()) {
                        throw IOException("Не удалось заменить существующий файл ${dst.name}")
                    }
                    if (!src.renameTo(dst)) {
                        throw IOException("Не удалось переместить ${src.name}")
                    }
                }
                Unit
            }
        }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(path)
                if (!file.exists()) throw IOException("Файл не найден: $path")
                if (file.length() > maxBytes) {
                    throw IOException(
                        "Файл слишком большой (${FormatUtils.formatSize(file.length())}, лимит ${FormatUtils.formatSize(maxBytes)})"
                    )
                }
                file.readBytes()
            }
        }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val f = File(path)
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
            }
        }

    override suspend fun openInputStream(path: String): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching { FileInputStream(File(path)) }
        }

    override suspend fun openInputStreamAt(path: String, offset: Long): Result<InputStream> =
        withContext(Dispatchers.IO) {
            if (offset <= 0L) return@withContext runCatching { FileInputStream(File(path)) }
            runCatching {
                val raf = RandomAccessFile(File(path), "r")
                raf.seek(offset)
                object : InputStream() {
                    override fun read(): Int = raf.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)
                    override fun close() {
                        raf.close()
                    }
                }
            }
        }

    override suspend fun openOutputStream(
        path: String,
        sizeHint: Long,
        append: Boolean
    ): Result<OutputStream> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            file.parentFile?.mkdirs()
            FileOutputStream(file, append)
        }
    }

    override suspend fun getStorageStats(path: String): StorageStats? = withContext(Dispatchers.IO) {
        runCatching {
            val stat = StatFs(path)
            StorageStats(
                totalBytes = stat.totalBytes,
                freeBytes = stat.availableBytes
            )
        }.getOrNull()
    }
}
