package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.ClipboardItem
import com.ayuware.filemanager.model.ClipboardOperation
import com.ayuware.filemanager.model.ConflictAction
import com.ayuware.filemanager.model.ConflictDecision
import com.ayuware.filemanager.model.DefaultConflictPolicy
import com.ayuware.filemanager.model.FileConflict
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.FolderUsageEntry
import com.ayuware.filemanager.model.SyncCandidate
import com.ayuware.filemanager.model.SyncReason
import com.ayuware.filemanager.model.TransferProgress
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

class FileTransferEngine(private val registry: FileSystemRegistry) {

    private class ConflictMemory(var stickyAction: ConflictAction? = null)

    private class SpeedTracker(val totalBytes: Long) {
        private val startNs = System.nanoTime()
        private var lastEmitMs = 0L

        fun shouldEmit(force: Boolean = false): Boolean {
            val now = System.currentTimeMillis()
            if (force || now - lastEmitMs >= 100L) {
                lastEmitMs = now
                return true
            }
            return false
        }

        fun metrics(bytesDone: Long): Pair<Long, Long> {
            val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.15)
            val speed = (bytesDone / elapsedSec).toLong().coerceAtLeast(0L)
            val remaining = (totalBytes - bytesDone).coerceAtLeast(0L)
            val eta = if (speed > 0L && totalBytes > 0L && bytesDone > 0L) {
                remaining / speed
            } else -1L
            return speed to eta
        }
    }

    suspend fun transfer(
        items: List<ClipboardItem>,
        operation: ClipboardOperation,
        targetLocation: FileLocation,
        defaultPolicy: DefaultConflictPolicy = DefaultConflictPolicy.ASK,
        onConflict: suspend (FileConflict) -> ConflictDecision = {
            ConflictDecision(ConflictAction.OVERWRITE)
        },
        onProgress: (TransferProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (items.isEmpty()) return@runCatching
            val targetBackend = registry.getBackend(targetLocation)
            val targetDir = FormatUtils.normalizeUnixPath(targetLocation.path)

            val initialMemory = ConflictMemory(
                stickyAction = when (defaultPolicy) {
                    DefaultConflictPolicy.ASK -> null
                    DefaultConflictPolicy.OVERWRITE -> ConflictAction.OVERWRITE
                    DefaultConflictPolicy.SKIP -> ConflictAction.SKIP
                    DefaultConflictPolicy.KEEP_BOTH -> ConflictAction.KEEP_BOTH
                }
            )

            // Guard against copying/moving a folder into itself
            for (clip in items) {
                if (isSameStorageSpace(clip.sourceLocation, targetLocation) && clip.item.isDirectory) {
                    val srcNorm = FormatUtils.normalizeUnixPath(clip.item.path)
                    if (targetDir == srcNorm || targetDir.startsWith("$srcNorm/")) {
                        throw IOException("Нельзя поместить папку '${clip.item.name}' внутрь самой себя")
                    }
                }
            }

            // Cache target directory listings to minimize network round-trips on FTP/SFTP
            val targetDirCache = mutableMapOf<String, MutableMap<String, FileItem>>()

            suspend fun lookupTarget(path: String): FileItem? {
                val norm = FormatUtils.normalizeUnixPath(path)
                val parent = FormatUtils.parentUnixPath(norm)
                val name = FormatUtils.fileNameFromPath(norm)
                val dirMap = targetDirCache.getOrPut(parent) {
                    targetBackend.list(parent).getOrElse { emptyList() }
                        .associateBy { it.name }
                        .toMutableMap()
                }
                return dirMap[name]
            }

            fun recordCreatedTarget(path: String, isDir: Boolean, size: Long = 0L) {
                val norm = FormatUtils.normalizeUnixPath(path)
                val parent = FormatUtils.parentUnixPath(norm)
                val name = FormatUtils.fileNameFromPath(norm)
                targetDirCache[parent]?.put(
                    name,
                    FileItem(
                        name = name,
                        path = norm,
                        isDirectory = isDir,
                        size = size,
                        sourceType = targetBackend.sourceType
                    )
                )
            }

            // Build planned transfer tree while resolving conflicts cleanly
            val plan = mutableListOf<PlannedRoot>()
            var totalBytes = 0L
            var totalFiles = 0

            for (clip in items) {
                coroutineContext.ensureActive()
                val srcBackend = registry.getBackend(clip.sourceLocation)
                val sameExactParent = FormatUtils.parentUnixPath(clip.item.path) == targetDir &&
                    isSameStorageSpace(clip.sourceLocation, targetLocation)

                if (sameExactParent && operation == ClipboardOperation.MOVE) {
                    // Moving an item into its own current directory is a no-op
                    continue
                }

                // Copying into the exact same folder always creates a unique "(копия)" name
                val initialDestName = if (sameExactParent && operation == ClipboardOperation.COPY) {
                    findAvailableCopyName(clip.item.name, targetDir, ::lookupTarget)
                } else {
                    clip.item.name
                }
                val candidateDestPath = FormatUtils.joinUnixPath(targetDir, initialDestName)

                val node = buildPlannedTree(
                    sourceBackend = srcBackend,
                    sourceLocation = clip.sourceLocation,
                    targetBackend = targetBackend,
                    targetLocation = targetLocation,
                    item = clip.item,
                    destPath = candidateDestPath,
                    operation = operation,
                    memory = initialMemory,
                    lookupTarget = ::lookupTarget,
                    onConflict = onConflict
                )
                plan.add(PlannedRoot(clip, node))
                totalBytes += node.totalBytesToTransfer
                totalFiles += node.transferFileCount
            }

            if (plan.isEmpty() || totalFiles == 0 && plan.all { it.node is PlanNode.Skip }) {
                return@runCatching
            }

            // Fast native Root path ONLY when every item is local/root -> root and has no skipped/resumed conflicts
            val allLocalOrRoot = items.all {
                it.sourceLocation is FileLocation.Local || it.sourceLocation is FileLocation.Root
            }
            val canUseFastRootBatch = targetLocation is FileLocation.Root &&
                allLocalOrRoot &&
                plan.all { root ->
                    val n = root.node
                    n is PlanNode.TransferFile && n.resumeOffset == 0L &&
                        FormatUtils.fileNameFromPath(n.destPath) == root.clip.item.name
                }
            if (canUseFastRootBatch && plan.isNotEmpty()) {
                onProgress(
                    TransferProgress(
                        title = if (operation == ClipboardOperation.COPY) "Копирование (Root)" else "Перемещение (Root)",
                        currentFile = plan.first().clip.item.name,
                        itemsTotal = plan.size,
                        isIndeterminate = true
                    )
                )
                val paths = plan.map { it.clip.item.path }
                if (operation == ClipboardOperation.COPY) {
                    registry.root.copyNative(paths, targetDir).getOrThrow()
                } else {
                    registry.root.moveNative(paths, targetDir).getOrThrow()
                }
                return@runCatching
            }

            val title = if (operation == ClipboardOperation.COPY) "Копирование" else "Перемещение"
            var bytesDone = 0L
            var itemsDone = 0
            val tracker = SpeedTracker(totalBytes)

            fun emitProgress(currentName: String, force: Boolean = false) {
                if (!tracker.shouldEmit(force)) return
                val (speed, eta) = tracker.metrics(bytesDone)
                onProgress(
                    TransferProgress(
                        title = title,
                        currentFile = currentName,
                        bytesDone = bytesDone,
                        bytesTotal = totalBytes,
                        itemsDone = itemsDone,
                        itemsTotal = totalFiles,
                        isIndeterminate = totalBytes <= 0L,
                        speedBytesPerSec = speed,
                        etaSeconds = eta
                    )
                )
            }

            for (root in plan) {
                coroutineContext.ensureActive()
                val srcBackend = registry.getBackend(root.clip.sourceLocation)

                // Try instant server-side / same-filesystem atomic move when applicable
                if (operation == ClipboardOperation.MOVE &&
                    isSameBackendInstance(root.clip.sourceLocation, targetLocation) &&
                    canDirectMoveNode(root.node)
                ) {
                    val dest = root.node.destPathOrNull()
                    if (dest != null) {
                        emitProgress(root.clip.item.name, force = true)
                        val moveRes = targetBackend.move(root.clip.item.path, dest)
                        if (moveRes.isSuccess) {
                            bytesDone += root.node.totalBytesToTransfer
                            itemsDone += root.node.transferFileCount
                            recordCreatedTarget(dest, root.clip.item.isDirectory, root.clip.item.size)
                            emitProgress(root.clip.item.name, force = true)
                            continue
                        }
                    }
                }

                val allSucceededWithoutSkips = executePlanNode(
                    node = root.node,
                    sourceBackend = srcBackend,
                    targetBackend = targetBackend,
                    isMove = operation == ClipboardOperation.MOVE,
                    recordCreated = ::recordCreatedTarget,
                    onFileStart = { name -> emitProgress(name, force = true) },
                    onBytes = { name, delta ->
                        bytesDone += delta
                        emitProgress(name, force = false)
                    },
                    onFileDone = { name ->
                        itemsDone++
                        emitProgress(name, force = true)
                    }
                )

                // If MOVE and entire root item was copied with zero skipped children, remove root directory if left empty
                if (operation == ClipboardOperation.MOVE && allSucceededWithoutSkips && root.clip.item.isDirectory) {
                    srcBackend.delete(listOf(root.clip.item)) { delName ->
                        onProgress(
                            TransferProgress(
                                title = "Удаление исходной папки",
                                currentFile = delName,
                                bytesDone = totalBytes,
                                bytesTotal = totalBytes,
                                itemsDone = itemsDone,
                                itemsTotal = totalFiles,
                                isIndeterminate = true
                            )
                        )
                    }.getOrThrow()
                }
            }
        }
    }

    private data class PlannedRoot(
        val clip: ClipboardItem,
        val node: PlanNode
    )

    private sealed interface PlanNode {
        val totalBytesToTransfer: Long
        val transferFileCount: Int

        fun destPathOrNull(): String?

        data object Skip : PlanNode {
            override val totalBytesToTransfer: Long = 0L
            override val transferFileCount: Int = 0
            override fun destPathOrNull(): String? = null
        }

        data class TransferFile(
            val sourceItem: FileItem,
            val destPath: String,
            val resumeOffset: Long = 0L
        ) : PlanNode {
            override val totalBytesToTransfer: Long =
                (sourceItem.size - resumeOffset).coerceAtLeast(0L)
            override val transferFileCount: Int = 1
            override fun destPathOrNull(): String = destPath
        }

        data class TransferDir(
            val sourceItem: FileItem,
            val destPath: String,
            val targetAlreadyExists: Boolean,
            val children: List<PlanNode>
        ) : PlanNode {
            override val totalBytesToTransfer: Long =
                children.sumOf { it.totalBytesToTransfer }
            override val transferFileCount: Int =
                if (children.isEmpty()) 1 else children.sumOf { it.transferFileCount }
            override fun destPathOrNull(): String = destPath
        }
    }

    private fun canDirectMoveNode(node: PlanNode): Boolean {
        return when (node) {
            is PlanNode.Skip -> false
            is PlanNode.TransferFile -> node.resumeOffset == 0L
            is PlanNode.TransferDir -> !node.targetAlreadyExists && node.children.all { canDirectMoveNode(it) }
        }
    }

    private suspend fun buildPlannedTree(
        sourceBackend: FileSystemBackend,
        sourceLocation: FileLocation,
        targetBackend: FileSystemBackend,
        targetLocation: FileLocation,
        item: FileItem,
        destPath: String,
        operation: ClipboardOperation,
        memory: ConflictMemory,
        lookupTarget: suspend (String) -> FileItem?,
        onConflict: suspend (FileConflict) -> ConflictDecision
    ): PlanNode {
        coroutineContext.ensureActive()
        val existing = lookupTarget(destPath)

        if (item.isDirectory && !item.isSymlink) {
            var actualDestPath = destPath
            var targetExistsAsDir = false

            if (existing != null) {
                if (!existing.isDirectory) {
                    // File exists with the exact name of the folder we are pasting
                    val decision = resolveConflict(
                        sourceItem = item,
                        existingItem = existing,
                        destPath = destPath,
                        targetSourceType = targetBackend.sourceType,
                        canResume = false,
                        memory = memory,
                        onConflict = onConflict
                    )
                    when (decision) {
                        ConflictAction.SKIP -> return PlanNode.Skip
                        ConflictAction.OVERWRITE -> {
                            targetBackend.delete(listOf(existing)).getOrThrow()
                            targetExistsAsDir = false
                        }
                        ConflictAction.KEEP_BOTH -> {
                            val parent = FormatUtils.parentUnixPath(destPath)
                            val newName = findAvailableCopyName(item.name, parent, lookupTarget)
                            actualDestPath = FormatUtils.joinUnixPath(parent, newName)
                            targetExistsAsDir = false
                        }
                        ConflictAction.RESUME -> targetExistsAsDir = false
                        ConflictAction.CANCEL -> throw CancellationException("Операция отменена пользователем")
                    }
                } else {
                    targetExistsAsDir = true
                }
            }

            val children = sourceBackend.list(item.path).getOrThrow()
            val plannedChildren = children.map { child ->
                buildPlannedTree(
                    sourceBackend = sourceBackend,
                    sourceLocation = sourceLocation,
                    targetBackend = targetBackend,
                    targetLocation = targetLocation,
                    item = child,
                    destPath = FormatUtils.joinUnixPath(actualDestPath, child.name),
                    operation = operation,
                    memory = memory,
                    lookupTarget = lookupTarget,
                    onConflict = onConflict
                )
            }
            return PlanNode.TransferDir(
                sourceItem = item,
                destPath = actualDestPath,
                targetAlreadyExists = targetExistsAsDir,
                children = plannedChildren
            )
        } else {
            if (existing == null) {
                return PlanNode.TransferFile(sourceItem = item, destPath = destPath, resumeOffset = 0L)
            }
            val canResume = !existing.isDirectory && existing.size in 1 until item.size
            val action = resolveConflict(
                sourceItem = item,
                existingItem = existing,
                destPath = destPath,
                targetSourceType = targetBackend.sourceType,
                canResume = canResume,
                memory = memory,
                onConflict = onConflict
            )
            return when (action) {
                ConflictAction.SKIP -> PlanNode.Skip
                ConflictAction.OVERWRITE -> {
                    if (existing.isDirectory) {
                        targetBackend.delete(listOf(existing)).getOrThrow()
                    }
                    PlanNode.TransferFile(sourceItem = item, destPath = destPath, resumeOffset = 0L)
                }
                ConflictAction.RESUME -> {
                    if (canResume) {
                        PlanNode.TransferFile(
                            sourceItem = item,
                            destPath = destPath,
                            resumeOffset = existing.size
                        )
                    } else {
                        PlanNode.TransferFile(sourceItem = item, destPath = destPath, resumeOffset = 0L)
                    }
                }
                ConflictAction.KEEP_BOTH -> {
                    val parent = FormatUtils.parentUnixPath(destPath)
                    val newName = findAvailableCopyName(FormatUtils.fileNameFromPath(destPath), parent, lookupTarget)
                    PlanNode.TransferFile(
                        sourceItem = item,
                        destPath = FormatUtils.joinUnixPath(parent, newName),
                        resumeOffset = 0L
                    )
                }
                ConflictAction.CANCEL -> throw CancellationException("Операция отменена пользователем")
            }
        }
    }

    private suspend fun resolveConflict(
        sourceItem: FileItem,
        existingItem: FileItem,
        destPath: String,
        targetSourceType: com.ayuware.filemanager.model.SourceType,
        canResume: Boolean,
        memory: ConflictMemory,
        onConflict: suspend (FileConflict) -> ConflictDecision
    ): ConflictAction {
        val sticky = memory.stickyAction
        if (sticky != null) {
            return if (sticky == ConflictAction.RESUME && !canResume) {
                ConflictAction.OVERWRITE
            } else {
                sticky
            }
        }
        val decision = onConflict(
            FileConflict(
                sourceItem = sourceItem,
                existingItem = existingItem,
                destPath = destPath,
                targetSourceType = targetSourceType,
                canResume = canResume
            )
        )
        if (decision.action == ConflictAction.CANCEL) {
            throw CancellationException("Операция отменена пользователем")
        }
        if (decision.applyToAll) {
            memory.stickyAction = decision.action
        }
        return decision.action
    }

    /**
     * Executes a PlanNode and returns true iff NO items inside this subtree were skipped
     * (used to safely delete source folders on MOVE only when everything inside moved).
     */
    private suspend fun executePlanNode(
        node: PlanNode,
        sourceBackend: FileSystemBackend,
        targetBackend: FileSystemBackend,
        isMove: Boolean,
        recordCreated: (String, Boolean, Long) -> Unit,
        onFileStart: (String) -> Unit,
        onBytes: (String, Long) -> Unit,
        onFileDone: (String) -> Unit
    ): Boolean {
        coroutineContext.ensureActive()
        return when (node) {
            is PlanNode.Skip -> false
            is PlanNode.TransferFile -> {
                onFileStart(node.sourceItem.name)
                if (node.sourceItem.isSymlink && !node.sourceItem.symlinkTarget.isNullOrBlank()) {
                    val symRes = targetBackend.createSymlink(node.destPath, node.sourceItem.symlinkTarget)
                    if (symRes.isSuccess) {
                        recordCreated(node.destPath, node.sourceItem.isDirectory, node.sourceItem.size)
                        if (isMove) {
                            sourceBackend.delete(listOf(node.sourceItem)).getOrThrow()
                        }
                        onFileDone(node.sourceItem.name)
                        return true
                    }
                    if (node.sourceItem.isDirectory) {
                        // Target backend does not support symlinks and source symlink points to a directory
                        val parent = FormatUtils.parentUnixPath(node.destPath)
                        val name = FormatUtils.fileNameFromPath(node.destPath)
                        if (!targetBackend.exists(node.destPath)) {
                            targetBackend.createDirectory(parent, name)
                        }
                        recordCreated(node.destPath, true, 0L)
                        onFileDone(node.sourceItem.name)
                        return false
                    }
                }
                val buffer = ByteArray(65536)
                val append = node.resumeOffset > 0L
                sourceBackend.openInputStreamAt(node.sourceItem.path, node.resumeOffset).getOrThrow().use { input ->
                    targetBackend.openOutputStream(
                        path = node.destPath,
                        sizeHint = (node.sourceItem.size - node.resumeOffset).coerceAtLeast(-1L),
                        append = append
                    ).getOrThrow().use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            onBytes(node.sourceItem.name, read.toLong())
                        }
                        output.flush()
                    }
                }
                recordCreated(node.destPath, false, node.sourceItem.size)
                if (isMove) {
                    sourceBackend.delete(listOf(node.sourceItem)).getOrThrow()
                }
                onFileDone(node.sourceItem.name)
                true
            }
            is PlanNode.TransferDir -> {
                if (!node.targetAlreadyExists && !targetBackend.exists(node.destPath)) {
                    val parent = FormatUtils.parentUnixPath(node.destPath)
                    val name = FormatUtils.fileNameFromPath(node.destPath)
                    targetBackend.createDirectory(parent, name).getOrThrow()
                }
                recordCreated(node.destPath, true, 0L)
                if (node.children.isEmpty()) {
                    onFileDone(node.sourceItem.name)
                    return true
                }
                var allMoved = true
                for (child in node.children) {
                    val ok = executePlanNode(
                        node = child,
                        sourceBackend = sourceBackend,
                        targetBackend = targetBackend,
                        isMove = isMove,
                        recordCreated = recordCreated,
                        onFileStart = onFileStart,
                        onBytes = onBytes,
                        onFileDone = onFileDone
                    )
                    if (!ok) allMoved = false
                }
                allMoved
            }
        }
    }

    private suspend fun findAvailableCopyName(
        originalName: String,
        targetDir: String,
        lookupTarget: suspend (String) -> FileItem?
    ): String {
        if (lookupTarget(FormatUtils.joinUnixPath(targetDir, originalName)) == null) {
            return originalName
        }
        val dot = originalName.lastIndexOf('.')
        val (base, ext) = if (dot > 0) {
            originalName.substring(0, dot) to originalName.substring(dot)
        } else {
            originalName to ""
        }
        for (i in 1..999) {
            val suffix = if (i == 1) " (копия)" else " (копия $i)"
            val candidate = "$base$suffix$ext"
            if (lookupTarget(FormatUtils.joinUnixPath(targetDir, candidate)) == null) {
                return candidate
            }
        }
        return "${base}_${System.currentTimeMillis()}$ext"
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
            val tracker = SpeedTracker(totalBytes)

            val outStream = backend.openOutputStream(archivePath).getOrThrow()
            ZipOutputStream(outStream.buffered()).use { zos ->
                val buffer = ByteArray(65536)
                for ((entryItem, relPath) in entries) {
                    coroutineContext.ensureActive()
                    val (sp0, eta0) = tracker.metrics(doneBytes)
                    onProgress(
                        TransferProgress(
                            title = "Создание ZIP-архива",
                            currentFile = relPath,
                            bytesDone = doneBytes,
                            bytesTotal = totalBytes,
                            itemsDone = doneCount,
                            itemsTotal = entries.size,
                            speedBytesPerSec = sp0,
                            etaSeconds = eta0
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
                                if (tracker.shouldEmit()) {
                                    val (sp, eta) = tracker.metrics(doneBytes)
                                    onProgress(
                                        TransferProgress(
                                            title = "Создание ZIP-архива",
                                            currentFile = entryItem.name,
                                            bytesDone = doneBytes,
                                            bytesTotal = totalBytes,
                                            itemsDone = doneCount,
                                            itemsTotal = entries.size,
                                            speedBytesPerSec = sp,
                                            etaSeconds = eta
                                        )
                                    )
                                }
                            }
                        }
                        zos.closeEntry()
                    }
                    doneCount++
                }
            }
        }
    }

    suspend fun extractArchive(
        archiveItem: FileItem,
        location: FileLocation,
        targetDir: String,
        onProgress: (TransferProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val lower = archiveItem.name.lowercase(Locale.ROOT)
        return@withContext when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ->
                extractTar(archiveItem, location, targetDir, gzip = true, onProgress = onProgress)
            lower.endsWith(".tar") ->
                extractTar(archiveItem, location, targetDir, gzip = false, onProgress = onProgress)
            else ->
                extractZip(archiveItem, location, targetDir, onProgress)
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
            if (!backend.exists(normalizedTarget)) {
                backend.createDirectory(
                    FormatUtils.parentUnixPath(normalizedTarget),
                    FormatUtils.fileNameFromPath(normalizedTarget)
                )
            }
            val inStream = backend.openInputStream(zipItem.path).getOrThrow()
            var count = 0
            ZipInputStream(inStream.buffered()).use { zis ->
                val buffer = ByteArray(65536)
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zis.nextEntry ?: break
                    val cleanEntry = entry.name.replace('\\', '/').trimStart('/')
                    if (cleanEntry.isEmpty() || cleanEntry.split('/').any { it == ".." }) {
                        zis.closeEntry()
                        continue
                    }
                    val destPath = FormatUtils.joinUnixPath(normalizedTarget, cleanEntry.trimEnd('/'))
                    if (!FormatUtils.isPathInsideRoot(normalizedTarget, destPath)) {
                        throw IOException("Небезопасный путь в архиве (Zip-Slip): ${entry.name}")
                    }
                    onProgress(
                        TransferProgress(
                            title = "Распаковка ZIP",
                            currentFile = cleanEntry,
                            itemsDone = count,
                            isIndeterminate = true
                        )
                    )
                    if (entry.isDirectory) {
                        if (!backend.exists(destPath)) {
                            backend.createDirectory(
                                FormatUtils.parentUnixPath(destPath),
                                FormatUtils.fileNameFromPath(destPath)
                            )
                        }
                    } else {
                        val parentDir = FormatUtils.parentUnixPath(destPath)
                        if (!backend.exists(parentDir)) {
                            backend.createDirectory(
                                FormatUtils.parentUnixPath(parentDir),
                                FormatUtils.fileNameFromPath(parentDir)
                            )
                        }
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

    private suspend fun extractTar(
        tarItem: FileItem,
        location: FileLocation,
        targetDir: String,
        gzip: Boolean,
        onProgress: (TransferProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val backend = registry.getBackend(location)
            val normalizedTarget = FormatUtils.normalizeUnixPath(targetDir)
            if (!backend.exists(normalizedTarget)) {
                backend.createDirectory(
                    FormatUtils.parentUnixPath(normalizedTarget),
                    FormatUtils.fileNameFromPath(normalizedTarget)
                )
            }
            val rawIn = backend.openInputStream(tarItem.path).getOrThrow()
            val tarIn: InputStream = if (gzip) {
                GZIPInputStream(BufferedInputStream(rawIn, 65536))
            } else {
                BufferedInputStream(rawIn, 65536)
            }

            tarIn.use { stream ->
                val header = ByteArray(512)
                val buf = ByteArray(65536)
                var count = 0
                var pendingLongName: String? = null

                while (true) {
                    coroutineContext.ensureActive()
                    val headerRead = readFullyOrEof(stream, header, 512)
                    if (headerRead < 512 || header.all { it == 0.toByte() }) break

                    val rawName = parseTarString(header, 0, 100)
                    val prefix = parseTarString(header, 345, 155)
                    val sizeOctal = parseTarString(header, 124, 12).trim()
                    val entrySize = sizeOctal.toLongOrNull(8) ?: 0L
                    val typeFlag = header[156].toInt().toChar()

                    // GNU LongLink ('L') stores long filename in payload of current block
                    if (typeFlag == 'L') {
                        val nameBytes = ByteArray(entrySize.toInt().coerceAtMost(8192))
                        readFullyOrEof(stream, nameBytes, nameBytes.size)
                        skipTarPadding(stream, entrySize)
                        pendingLongName = String(nameBytes, Charsets.UTF_8).trimEnd('\u0000', ' ')
                        continue
                    }

                    val fullEntryName = pendingLongName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                    pendingLongName = null

                    val cleanEntry = fullEntryName.replace('\\', '/').trimStart('/')
                    if (cleanEntry.isEmpty() || cleanEntry.split('/').any { it == ".." }) {
                        skipBytesExact(stream, entrySize)
                        skipTarPadding(stream, entrySize)
                        continue
                    }

                    val destPath = FormatUtils.joinUnixPath(normalizedTarget, cleanEntry.trimEnd('/'))
                    if (!FormatUtils.isPathInsideRoot(normalizedTarget, destPath)) {
                        throw IOException("Небезопасный путь в TAR-архиве: $fullEntryName")
                    }

                    onProgress(
                        TransferProgress(
                            title = if (gzip) "Распаковка TAR.GZ" else "Распаковка TAR",
                            currentFile = cleanEntry,
                            itemsDone = count,
                            isIndeterminate = true
                        )
                    )

                    val isDir = typeFlag == '5' || fullEntryName.endsWith("/")
                    if (isDir) {
                        if (!backend.exists(destPath)) {
                            backend.createDirectory(
                                FormatUtils.parentUnixPath(destPath),
                                FormatUtils.fileNameFromPath(destPath)
                            )
                        }
                        skipBytesExact(stream, entrySize)
                    } else if (typeFlag == '0' || typeFlag == '\u0000') {
                        backend.openOutputStream(destPath, entrySize).getOrThrow().use { out ->
                            var remaining = entrySize
                            while (remaining > 0L) {
                                coroutineContext.ensureActive()
                                val step = minOf(remaining, buf.size.toLong()).toInt()
                                val n = stream.read(buf, 0, step)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                remaining -= n
                            }
                        }
                    } else {
                        // Skip special entries (pax headers 'x'/'g', fifos, etc.)
                        skipBytesExact(stream, entrySize)
                    }
                    skipTarPadding(stream, entrySize)
                    count++
                }
            }
        }
    }

    private fun parseTarString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = offset + length
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun readFullyOrEof(stream: InputStream, buf: ByteArray, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = stream.read(buf, total, len - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipBytesExact(stream: InputStream, count: Long) {
        var rem = count
        val scratch = ByteArray(8192)
        while (rem > 0L) {
            val s = stream.skip(rem)
            if (s > 0L) {
                rem -= s
            } else {
                val n = stream.read(scratch, 0, minOf(rem, scratch.size.toLong()).toInt())
                if (n <= 0) break
                rem -= n
            }
        }
    }

    private fun skipTarPadding(stream: InputStream, entrySize: Long) {
        val mod = (entrySize % 512L).toInt()
        if (mod > 0) {
            skipBytesExact(stream, (512 - mod).toLong())
        }
    }

    suspend fun analyzeDirectoryUsage(
        location: FileLocation,
        onProgress: (String) -> Unit
    ): Result<List<FolderUsageEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val backend = registry.getBackend(location)
            val topItems = backend.list(location.path).getOrThrow()
            val computed = mutableListOf<Triple<FileItem, Long, Int>>()

            for (item in topItems) {
                coroutineContext.ensureActive()
                onProgress(item.name)
                if (item.isDirectory && !item.isSymlink) {
                    val (bytes, count) = sumSubtree(backend, item.path, depth = 0, onProgress = onProgress)
                    computed.add(Triple(item, bytes, count))
                } else {
                    computed.add(Triple(item, item.size.coerceAtLeast(0L), 1))
                }
            }

            val grandTotal = computed.sumOf { it.second }.coerceAtLeast(1L)
            computed
                .sortedByDescending { it.second }
                .map { (item, bytes, count) ->
                    FolderUsageEntry(
                        item = item,
                        totalBytes = bytes,
                        fileCount = count,
                        fraction = (bytes.toFloat() / grandTotal.toFloat()).coerceIn(0f, 1f)
                    )
                }
        }
    }

    private suspend fun sumSubtree(
        backend: FileSystemBackend,
        path: String,
        depth: Int,
        onProgress: (String) -> Unit
    ): Pair<Long, Int> {
        coroutineContext.ensureActive()
        if (depth > 16) return 0L to 0
        val children = backend.list(path).getOrElse { emptyList() }
        var totalBytes = 0L
        var totalFiles = 0
        for (c in children) {
            coroutineContext.ensureActive()
            if (c.isDirectory && !c.isSymlink) {
                onProgress(c.name)
                val (b, f) = sumSubtree(backend, c.path, depth + 1, onProgress)
                totalBytes += b
                totalFiles += f
            } else {
                totalBytes += c.size.coerceAtLeast(0L)
                totalFiles += 1
            }
        }
        return totalBytes to totalFiles
    }

    suspend fun scanFolderSync(
        sourceLocation: FileLocation,
        targetLocation: FileLocation,
        onProgress: (String) -> Unit
    ): Result<List<SyncCandidate>> = withContext(Dispatchers.IO) {
        runCatching {
            val srcBackend = registry.getBackend(sourceLocation)
            val dstBackend = registry.getBackend(targetLocation)
            val out = mutableListOf<SyncCandidate>()
            compareDirectoriesRecursive(
                srcBackend = srcBackend,
                dstBackend = dstBackend,
                srcDir = FormatUtils.normalizeUnixPath(sourceLocation.path),
                dstDir = FormatUtils.normalizeUnixPath(targetLocation.path),
                relPrefix = "",
                depth = 0,
                out = out,
                onProgress = onProgress
            )
            out
        }
    }

    private suspend fun compareDirectoriesRecursive(
        srcBackend: FileSystemBackend,
        dstBackend: FileSystemBackend,
        srcDir: String,
        dstDir: String,
        relPrefix: String,
        depth: Int,
        out: MutableList<SyncCandidate>,
        onProgress: (String) -> Unit
    ) {
        coroutineContext.ensureActive()
        if (depth > 12) return
        onProgress(relPrefix.ifEmpty { FormatUtils.fileNameFromPath(srcDir) })

        val srcList = srcBackend.list(srcDir).getOrThrow()
        val dstMap = dstBackend.list(dstDir).getOrElse { emptyList() }.associateBy { it.name }

        for (srcItem in srcList) {
            coroutineContext.ensureActive()
            val rel = if (relPrefix.isEmpty()) srcItem.name else "$relPrefix/${srcItem.name}"
            val targetPath = FormatUtils.joinUnixPath(dstDir, srcItem.name)
            val dstItem = dstMap[srcItem.name]

            if (srcItem.isDirectory && !srcItem.isSymlink) {
                compareDirectoriesRecursive(
                    srcBackend = srcBackend,
                    dstBackend = dstBackend,
                    srcDir = srcItem.path,
                    dstDir = targetPath,
                    relPrefix = rel,
                    depth = depth + 1,
                    out = out,
                    onProgress = onProgress
                )
            } else {
                val reason = when {
                    dstItem == null || dstItem.isDirectory -> SyncReason.NEW_FILE
                    srcItem.size != dstItem.size -> SyncReason.SIZE_DIFF
                    // Allow 2-second filesystem/FTP timestamp tolerance
                    srcItem.lastModified > 0L && dstItem.lastModified > 0L &&
                        srcItem.lastModified - dstItem.lastModified > 2_000L -> SyncReason.NEWER
                    else -> null
                }
                if (reason != null) {
                    out.add(
                        SyncCandidate(
                            sourceItem = srcItem,
                            relativePath = rel,
                            destPath = targetPath,
                            existingItem = dstItem,
                            reason = reason,
                            selected = true
                        )
                    )
                }
            }
        }
    }

    suspend fun executeFolderSync(
        candidates: List<SyncCandidate>,
        sourceLocation: FileLocation,
        targetLocation: FileLocation,
        onProgress: (TransferProgress) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val active = candidates.filter { it.selected }
            if (active.isEmpty()) return@runCatching 0
            val srcBackend = registry.getBackend(sourceLocation)
            val dstBackend = registry.getBackend(targetLocation)

            val totalBytes = active.sumOf { it.sourceItem.size.coerceAtLeast(0L) }
            var doneBytes = 0L
            var doneItems = 0
            val tracker = SpeedTracker(totalBytes)
            val buffer = ByteArray(65536)
            val createdDirs = mutableSetOf<String>()

            for (cand in active) {
                coroutineContext.ensureActive()
                val parentDir = FormatUtils.parentUnixPath(cand.destPath)
                if (parentDir !in createdDirs) {
                    ensureTargetDirs(dstBackend, parentDir)
                    createdDirs.add(parentDir)
                }
                val (sp0, eta0) = tracker.metrics(doneBytes)
                onProgress(
                    TransferProgress(
                        title = "Синхронизация папок",
                        currentFile = cand.relativePath,
                        bytesDone = doneBytes,
                        bytesTotal = totalBytes,
                        itemsDone = doneItems,
                        itemsTotal = active.size,
                        speedBytesPerSec = sp0,
                        etaSeconds = eta0
                    )
                )
                srcBackend.openInputStream(cand.sourceItem.path).getOrThrow().use { input ->
                    dstBackend.openOutputStream(cand.destPath, cand.sourceItem.size).getOrThrow().use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n <= 0) break
                            output.write(buffer, 0, n)
                            doneBytes += n
                            if (tracker.shouldEmit()) {
                                val (sp, eta) = tracker.metrics(doneBytes)
                                onProgress(
                                    TransferProgress(
                                        title = "Синхронизация папок",
                                        currentFile = cand.relativePath,
                                        bytesDone = doneBytes,
                                        bytesTotal = totalBytes,
                                        itemsDone = doneItems,
                                        itemsTotal = active.size,
                                        speedBytesPerSec = sp,
                                        etaSeconds = eta
                                    )
                                )
                            }
                        }
                        output.flush()
                    }
                }
                doneItems++
            }
            doneItems
        }
    }

    private suspend fun ensureTargetDirs(backend: FileSystemBackend, dirPath: String) {
        val norm = FormatUtils.normalizeUnixPath(dirPath)
        if (norm == "/" || backend.exists(norm)) return
        val parts = norm.split('/').filter { it.isNotEmpty() }
        var cur = ""
        for (part in parts) {
            val parent = cur.ifEmpty { "/" }
            cur = "$cur/$part"
            if (!backend.exists(cur)) {
                backend.createDirectory(parent, part)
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

    private fun isSameStorageSpace(a: FileLocation, b: FileLocation): Boolean {
        return when {
            a is FileLocation.Local && b is FileLocation.Local -> true
            a is FileLocation.Root && b is FileLocation.Root -> true
            a is FileLocation.Local && b is FileLocation.Root -> true
            a is FileLocation.Root && b is FileLocation.Local -> true
            a is FileLocation.Remote && b is FileLocation.Remote -> a.profileId == b.profileId
            else -> false
        }
    }

    private fun isSameBackendInstance(a: FileLocation, b: FileLocation): Boolean {
        return when {
            a is FileLocation.Local && b is FileLocation.Local -> true
            a is FileLocation.Root && b is FileLocation.Root -> true
            a is FileLocation.Remote && b is FileLocation.Remote -> a.profileId == b.profileId
            else -> false
        }
    }
}
