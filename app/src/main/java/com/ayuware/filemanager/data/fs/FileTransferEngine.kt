package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.ClipboardItem
import com.ayuware.filemanager.model.ClipboardOperation
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.TransferProgress
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

class FileTransferEngine(private val registry: FileSystemRegistry) {

    suspend fun transfer(
        items: List<ClipboardItem>,
        operation: ClipboardOperation,
        targetLocation: FileLocation,
        onProgress: (TransferProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (items.isEmpty()) return@runCatching
            val targetBackend = registry.getBackend(targetLocation)
            val targetDir = FormatUtils.normalizeUnixPath(targetLocation.path)

            // Guard against copying/moving a folder into itself
            for (clip in items) {
                if (isSameBackendType(clip.sourceLocation, targetLocation) && clip.item.isDirectory) {
                    val srcNorm = FormatUtils.normalizeUnixPath(clip.item.path)
                    if (targetDir == srcNorm || targetDir.startsWith("$srcNorm/")) {
                        throw IOException("Нельзя поместить папку '${clip.item.name}' внутрь самой себя")
                    }
                }
            }

            // Fast native path when Root is involved on the same device
            val allLocalOrRoot = items.all {
                it.sourceLocation is FileLocation.Local || it.sourceLocation is FileLocation.Root
            }
            if (targetLocation is FileLocation.Root && allLocalOrRoot) {
                onProgress(
                    TransferProgress(
                        title = if (operation == ClipboardOperation.COPY) "Копирование (Root)" else "Перемещение (Root)",
                        currentFile = items.first().item.name,
                        itemsTotal = items.size,
                        isIndeterminate = true
                    )
                )
                val destNames = resolveTargetPaths(items, targetDir, targetBackend)
                if (destNames.all { FormatUtils.fileNameFromPath(it.second) == it.first.item.name }) {
                    val paths = items.map { it.item.path }
                    if (operation == ClipboardOperation.COPY) {
                        registry.root.copyNative(paths, targetDir).getOrThrow()
                    } else {
                        registry.root.moveNative(paths, targetDir).getOrThrow()
                    }
                    return@runCatching
                }
            }

            // Compute total items & bytes for streaming progress
            val plan = mutableListOf<CopyNode>()
            var totalBytes = 0L
            var totalFiles = 0

            for (clip in items) {
                coroutineContext.ensureActive()
                val srcBackend = registry.getBackend(clip.sourceLocation)
                val targetName = resolveUniqueName(
                    clip.item.name,
                    FormatUtils.parentUnixPath(clip.item.path) == targetDir &&
                        isSameBackendType(clip.sourceLocation, targetLocation),
                    targetDir,
                    targetBackend
                )
                val dstPath = FormatUtils.joinUnixPath(targetDir, targetName)
                val node = buildCopyTree(srcBackend, clip.item, dstPath)
                plan.add(node)
                totalBytes += node.totalBytes
                totalFiles += node.fileCount
            }

            val title = if (operation == ClipboardOperation.COPY) "Копирование" else "Перемещение"
            var bytesDone = 0L
            var itemsDone = 0

            for (node in plan) {
                executeCopyTree(
                    node = node,
                    targetBackend = targetBackend,
                    onFileStart = { fileName ->
                        onProgress(
                            TransferProgress(
                                title = title,
                                currentFile = fileName,
                                bytesDone = bytesDone,
                                bytesTotal = totalBytes,
                                itemsDone = itemsDone,
                                itemsTotal = totalFiles
                            )
                        )
                    },
                    onBytes = { delta ->
                        bytesDone += delta
                        onProgress(
                            TransferProgress(
                                title = title,
                                currentFile = node.sourceItem.name,
                                bytesDone = bytesDone,
                                bytesTotal = totalBytes,
                                itemsDone = itemsDone,
                                itemsTotal = totalFiles
                            )
                        )
                    },
                    onFileDone = {
                        itemsDone++
                    }
                )
            }

            if (operation == ClipboardOperation.MOVE) {
                for (clip in items) {
                    coroutineContext.ensureActive()
                    val srcBackend = registry.getBackend(clip.sourceLocation)
                    srcBackend.delete(listOf(clip.item)) { name ->
                        onProgress(
                            TransferProgress(
                                title = "Удаление исходных файлов",
                                currentFile = name,
                                bytesDone = totalBytes,
                                bytesTotal = totalBytes,
                                itemsDone = itemsDone,
                                itemsTotal = totalFiles
                            )
                        )
                    }.getOrThrow()
                }
            }
        }
    }

    suspend fun compressToZip(
        items: List<FileItem>,
        sourceLocation: FileLocation,
        archivePath: String,
        onProgress: (TransferProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val backend = registry.getBackend(sourceLocation)
            val entries = mutableListOf<Pair<FileItem, String>>()
            for (item in items) {
                collectForZip(backend, item, item.name, entries)
            }
            val totalBytes = entries.sumOf { if (it.first.isDirectory) 0L else it.first.size }
            var doneBytes = 0L
            var doneCount = 0

            val outStream = backend.openOutputStream(archivePath).getOrThrow()
            ZipOutputStream(outStream.buffered()).use { zos ->
                val buffer = ByteArray(65536)
                for ((entryItem, relPath) in entries) {
                    coroutineContext.ensureActive()
                    onProgress(
                        TransferProgress(
                            title = "Создание ZIP-архива",
                            currentFile = relPath,
                            bytesDone = doneBytes,
                            bytesTotal = totalBytes,
                            itemsDone = doneCount,
                            itemsTotal = entries.size
                        )
                    )
                    if (entryItem.isDirectory) {
                        zos.putNextEntry(ZipEntry("$relPath/"))
                        zos.closeEntry()
                    } else {
                        zos.putNextEntry(ZipEntry(relPath))
                        backend.openInputStream(entryItem.path).getOrThrow().use { input ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                zos.write(buffer, 0, read)
                                doneBytes += read
                                onProgress(
                                    TransferProgress(
                                        title = "Создание ZIP-архива",
                                        currentFile = entryItem.name,
                                        bytesDone = doneBytes,
                                        bytesTotal = totalBytes,
                                        itemsDone = doneCount,
                                        itemsTotal = entries.size
                                    )
                                )
                            }
                        }
                        zos.closeEntry()
                    }
                    doneCount++
                }
            }
        }
    }

    suspend fun extractZip(
        zipItem: FileItem,
        location: FileLocation,
        targetDir: String,
        onProgress: (TransferProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val backend = registry.getBackend(location)
            val normalizedTarget = FormatUtils.normalizeUnixPath(targetDir)
            val inStream = backend.openInputStream(zipItem.path).getOrThrow()
            var count = 0
            ZipInputStream(inStream.buffered()).use { zis ->
                val buffer = ByteArray(65536)
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zis.nextEntry ?: break
                    val cleanEntry = entry.name.replace('\\', '/').trimStart('/')
                    if (cleanEntry.contains("..") || cleanEntry.isEmpty()) {
                        zis.closeEntry()
                        continue
                    }
                    val destPath = FormatUtils.joinUnixPath(normalizedTarget, cleanEntry.trimEnd('/'))
                    if (!destPath.startsWith(normalizedTarget)) {
                        throw IOException("Небезопасный путь в архиве: ${entry.name}")
                    }
                    onProgress(
                        TransferProgress(
                            title = "Распаковка архива",
                            currentFile = cleanEntry,
                            itemsDone = count,
                            isIndeterminate = true
                        )
                    )
                    if (entry.isDirectory) {
                        backend.createDirectory(
                            FormatUtils.parentUnixPath(destPath),
                            FormatUtils.fileNameFromPath(destPath)
                        )
                    } else {
                        backend.openOutputStream(destPath, entry.size).getOrThrow().use { out ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    count++
                    zis.closeEntry()
                }
            }
        }
    }

    private suspend fun collectForZip(
        backend: FileSystemBackend,
        item: FileItem,
        relPath: String,
        out: MutableList<Pair<FileItem, String>>
    ) {
        coroutineContext.ensureActive()
        out.add(item to relPath)
        if (item.isDirectory && !item.isSymlink) {
            val children = backend.list(item.path).getOrElse { emptyList() }
            for (child in children) {
                collectForZip(backend, child, "$relPath/${child.name}", out)
            }
        }
    }

    private data class CopyNode(
        val sourceBackend: FileSystemBackend,
        val sourceItem: FileItem,
        val destPath: String,
        val children: List<CopyNode> = emptyList()
    ) {
        val fileCount: Int
            get() = if (sourceItem.isDirectory) children.sumOf { it.fileCount }.coerceAtLeast(1) else 1

        val totalBytes: Long
            get() = if (sourceItem.isDirectory) children.sumOf { it.totalBytes } else sourceItem.size.coerceAtLeast(0L)
    }

    private suspend fun buildCopyTree(
        sourceBackend: FileSystemBackend,
        item: FileItem,
        destPath: String
    ): CopyNode {
        coroutineContext.ensureActive()
        return if (item.isDirectory && !item.isSymlink) {
            val children = sourceBackend.list(item.path).getOrThrow()
            val childNodes = children.map { child ->
                buildCopyTree(sourceBackend, child, FormatUtils.joinUnixPath(destPath, child.name))
            }
            CopyNode(sourceBackend, item, destPath, childNodes)
        } else {
            CopyNode(sourceBackend, item, destPath)
        }
    }

    private suspend fun executeCopyTree(
        node: CopyNode,
        targetBackend: FileSystemBackend,
        onFileStart: (String) -> Unit,
        onBytes: (Long) -> Unit,
        onFileDone: () -> Unit
    ) {
        coroutineContext.ensureActive()
        if (node.sourceItem.isDirectory && !node.sourceItem.isSymlink) {
            val parent = FormatUtils.parentUnixPath(node.destPath)
            val name = FormatUtils.fileNameFromPath(node.destPath)
            if (!targetBackend.exists(node.destPath)) {
                targetBackend.createDirectory(parent, name).getOrThrow()
            }
            if (node.children.isEmpty()) {
                onFileDone()
                return
            }
            for (child in node.children) {
                executeCopyTree(child, targetBackend, onFileStart, onBytes, onFileDone)
            }
        } else {
            onFileStart(node.sourceItem.name)
            val buffer = ByteArray(65536)
            node.sourceBackend.openInputStream(node.sourceItem.path).getOrThrow().use { input ->
                targetBackend.openOutputStream(node.destPath, node.sourceItem.size).getOrThrow().use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        onBytes(read.toLong())
                    }
                    output.flush()
                }
            }
            onFileDone()
        }
    }

    private suspend fun resolveTargetPaths(
        items: List<ClipboardItem>,
        targetDir: String,
        targetBackend: FileSystemBackend
    ): List<Pair<ClipboardItem, String>> {
        return items.map { clip ->
            val sameDir = FormatUtils.parentUnixPath(clip.item.path) == targetDir
            val name = resolveUniqueName(clip.item.name, sameDir, targetDir, targetBackend)
            clip to FormatUtils.joinUnixPath(targetDir, name)
        }
    }

    private suspend fun resolveUniqueName(
        originalName: String,
        forceUnique: Boolean,
        targetDir: String,
        targetBackend: FileSystemBackend
    ): String {
        if (!forceUnique) return originalName
        val candidate0 = FormatUtils.joinUnixPath(targetDir, originalName)
        if (!targetBackend.exists(candidate0)) return originalName

        val dot = originalName.lastIndexOf('.')
        val (base, ext) = if (dot > 0) {
            originalName.substring(0, dot) to originalName.substring(dot)
        } else {
            originalName to ""
        }
        for (i in 1..999) {
            val suffix = if (i == 1) " (копия)" else " (копия $i)"
            val candidateName = "$base$suffix$ext"
            if (!targetBackend.exists(FormatUtils.joinUnixPath(targetDir, candidateName))) {
                return candidateName
            }
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private fun isSameBackendType(a: FileLocation, b: FileLocation): Boolean {
        return when {
            a is FileLocation.Local && b is FileLocation.Local -> true
            a is FileLocation.Root && b is FileLocation.Root -> true
            a is FileLocation.Local && b is FileLocation.Root -> true
            a is FileLocation.Root && b is FileLocation.Local -> true
            a is FileLocation.Remote && b is FileLocation.Remote -> a.profileId == b.profileId
            else -> false
        }
    }
}
