package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.io.SuFile
import com.topjohnwu.superuser.io.SuFileInputStream
import com.topjohnwu.superuser.io.SuFileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class RootFileSystem : FileSystemBackend {
    override val sourceType: SourceType = SourceType.ROOT

    fun isRootGranted(): Boolean {
        val cached = Shell.getCachedShell()
        if (cached != null && cached.isAlive) {
            return cached.isRoot
        }
        return Shell.getShell().isRoot
    }

    suspend fun ensureRoot(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cached = Shell.getCachedShell()
            if (cached != null && (!cached.isAlive || !cached.isRoot)) {
                runCatching { cached.close() }
            }
            val shell = Shell.getShell()
            if (!shell.isRoot) {
                throw IOException(
                    "Root-доступ не предоставлен. Разрешите доступ для AyuFiles в KernelSU Next / Magisk и повторите."
                )
            }
        }
    }

    private fun execRoot(command: String): Shell.Result {
        val cached = Shell.getCachedShell()
        if (cached != null && (!cached.isAlive || !cached.isRoot)) {
            runCatching { cached.close() }
        }
        val shell = Shell.getShell()
        if (!shell.isRoot) {
            throw IOException("Нет root-доступа (su не разрешён)")
        }
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        return shell.newJob().add(command).to(out, err).exec()
    }

    override suspend fun list(path: String): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        runCatching {
            ensureRoot().getOrThrow()
            val normalized = FormatUtils.normalizeUnixPath(path)
            val qPath = FormatUtils.shellQuote(normalized)

            val checkResult = execRoot("[ -d $qPath ] && echo OK || echo NOT_DIR")
            if (checkResult.out.firstOrNull() != "OK") {
                throw IOException("Папка недоступна или не существует: $normalized")
            }

            // Use find -print0 | xargs -0 -r stat for speed and safety with spaces/special chars
            val cmd = "find $qPath -mindepth 1 -maxdepth 1 -print0 2>/dev/null | xargs -0 -r stat -c '%F|%s|%Y|%A|%a|%U|%G|%n' 2>/dev/null"
            val result = execRoot(cmd)

            val rawItems = mutableListOf<FileItem>()
            val symlinkPaths = mutableListOf<String>()

            for (line in result.out) {
                if (line.isBlank()) continue
                val parts = line.split("|", limit = 8)
                if (parts.size < 8) continue

                val fileType = parts[0]
                val size = parts[1].toLongOrNull() ?: 0L
                val mtimeSec = parts[2].toLongOrNull() ?: 0L
                val perms = parts[3]
                val octal = parts[4]
                val owner = parts[5]
                val group = parts[6]
                val fullPath = parts[7]
                val name = FormatUtils.fileNameFromPath(fullPath)
                if (name.isEmpty() || name == "." || name == "..") continue

                val isSymlink = fileType == "symbolic link"
                val isDir = fileType == "directory"
                if (isSymlink) symlinkPaths.add(fullPath)

                rawItems.add(
                    FileItem(
                        name = name,
                        path = fullPath,
                        isDirectory = isDir,
                        isSymlink = isSymlink,
                        symlinkTarget = null,
                        size = if (isDir) 0L else size,
                        lastModified = mtimeSec * 1000L,
                        permissions = perms,
                        octalPermissions = octal,
                        owner = owner,
                        group = group,
                        sourceType = SourceType.ROOT
                    )
                )
            }

            if (symlinkPaths.isEmpty()) {
                return@runCatching rawItems
            }

            // Resolve symlink targets and whether they point to directories in one shell batch
            val symlinkInfo = mutableMapOf<String, Pair<Boolean, String?>>()
            symlinkPaths.chunked(120).forEach { chunk ->
                val quoted = chunk.joinToString(" ") { FormatUtils.shellQuote(it) }
                val symCmd = """
                    for p in $quoted; do
                      t=${'$'}(readlink "${'$'}p" 2>/dev/null)
                      d=0
                      [ -d "${'$'}p" ] && d=1
                      printf "%s|%s|%s\n" "${'$'}d" "${'$'}t" "${'$'}p"
                    done
                """.trimIndent()
                val symOut = execRoot(symCmd).out
                for (line in symOut) {
                    val p = line.split("|", limit = 3)
                    if (p.size == 3) {
                        symlinkInfo[p[2]] = (p[0] == "1") to p[1].ifEmpty { null }
                    }
                }
            }

            rawItems.map { item ->
                if (!item.isSymlink) item
                else {
                    val info = symlinkInfo[item.path]
                    val targetIsDir = info?.first ?: false
                    item.copy(
                        isDirectory = targetIsDir,
                        symlinkTarget = info?.second,
                        size = if (targetIsDir) 0L else item.size
                    )
                }
            }
        }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val q = FormatUtils.shellQuote(path)
            execRoot("([ -e $q ] || [ -L $q ]) && echo YES").out.firstOrNull() == "YES"
        }.getOrDefault(false)
    }

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = FormatUtils.joinUnixPath(parentPath, name)
                val q = FormatUtils.shellQuote(target)
                val res = execRoot("mkdir -p $q")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось создать папку $target" })
                }
            }
        }

    override suspend fun createFile(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = FormatUtils.joinUnixPath(parentPath, name)
                val q = FormatUtils.shellQuote(target)
                val res = execRoot("touch $q")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось создать файл $target" })
                }
            }
        }

    override suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ensureRoot().getOrThrow()
            for (item in items) {
                onProgress(item.name)
                val q = FormatUtils.shellQuote(item.path)
                val res = execRoot("rm -rf $q")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Ошибка удаления ${item.path}" })
                }
            }
        }
    }

    override suspend fun rename(item: FileItem, newName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val parent = FormatUtils.parentUnixPath(item.path)
                val dst = FormatUtils.joinUnixPath(parent, newName)
                val qSrc = FormatUtils.shellQuote(item.path)
                val qDst = FormatUtils.shellQuote(dst)
                val res = execRoot("mv -f $qSrc $qDst")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Ошибка переименования ${item.name}" })
                }
            }
        }

    suspend fun copyNative(sourcePaths: List<String>, targetDir: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val qDst = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(targetDir))
                sourcePaths.chunked(30).forEach { chunk ->
                    val qSrc = chunk.joinToString(" ") { FormatUtils.shellQuote(it) }
                    val res = execRoot("cp -af $qSrc $qDst/")
                    if (!res.isSuccess) {
                        throw IOException(res.err.joinToString("\n").ifBlank { "Ошибка копирования (cp)" })
                    }
                }
            }
        }

    suspend fun moveNative(sourcePaths: List<String>, targetDir: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val qDst = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(targetDir))
                sourcePaths.chunked(30).forEach { chunk ->
                    val qSrc = chunk.joinToString(" ") { FormatUtils.shellQuote(it) }
                    val res = execRoot("mv -f $qSrc $qDst/")
                    if (!res.isSuccess) {
                        throw IOException(res.err.joinToString("\n").ifBlank { "Ошибка перемещения (mv)" })
                    }
                }
            }
        }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val suFile = SuFile.open(path)
                if (!suFile.exists()) throw IOException("Файл не найден: $path")
                val len = suFile.length()
                if (len > maxBytes) {
                    throw IOException("Файл слишком большой (${FormatUtils.formatSize(len)}, лимит ${FormatUtils.formatSize(maxBytes)})")
                }
                SuFileInputStream.open(suFile).use { it.readBytes() }
            }
        }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val suFile = SuFile.open(path)
                SuFileOutputStream.open(suFile).use { it.write(bytes) }
            }
        }

    override suspend fun openInputStream(path: String): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                SuFileInputStream.open(SuFile.open(path))
            }
        }

    override suspend fun openOutputStream(path: String, sizeHint: Long): Result<OutputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val parent = FormatUtils.parentUnixPath(path)
                execRoot("mkdir -p ${FormatUtils.shellQuote(parent)}")
                SuFileOutputStream.open(SuFile.open(path))
            }
        }

    override suspend fun setPermissions(
        path: String,
        octalMode: String,
        owner: String?,
        group: String?,
        recursive: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ensureRoot().getOrThrow()
            val qPath = FormatUtils.shellQuote(path)
            val recFlag = if (recursive) "-R " else ""
            if (octalMode.isNotBlank()) {
                val res = execRoot("chmod $recFlag${FormatUtils.shellQuote(octalMode)} $qPath")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось изменить права (chmod)" })
                }
            }
            if (!owner.isNullOrBlank()) {
                val ownerArg = if (!group.isNullOrBlank()) "$owner:$group" else owner
                val res = execRoot("chown $recFlag${FormatUtils.shellQuote(ownerArg)} $qPath")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось изменить владельца (chown)" })
                }
            }
        }
    }

    override suspend fun getStorageStats(path: String): StorageStats? = withContext(Dispatchers.IO) {
        runCatching {
            if (!isRootGranted()) return@runCatching null
            val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
            val out = execRoot("df -k $q 2>/dev/null | tail -n 1").out.firstOrNull() ?: return@runCatching null
            val cols = out.trim().split(Regex("\\s+"))
            // Filesystem 1K-blocks Used Available Use% Mounted on
            if (cols.size >= 4) {
                val totalKb = cols[1].toLongOrNull() ?: return@runCatching null
                val availKb = cols[3].toLongOrNull() ?: return@runCatching null
                if (totalKb <= 0L) return@runCatching null
                StorageStats(totalKb * 1024L, availKb * 1024L)
            } else null
        }.getOrNull()
    }
}
