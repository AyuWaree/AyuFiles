package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.model.WirelessAdbStatus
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
        return runCatching { Shell.getShell().isRoot }.getOrDefault(false)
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

            // -H follows command-line symlinks such as /sdcard, /etc, /product on Android
            val cmd = "find -H $qPath -mindepth 1 -maxdepth 1 -print0 2>/dev/null | xargs -0 -r stat -c '%F\t%s\t%Y\t%A\t%a\t%U\t%G\t%n' 2>/dev/null"
            val result = execRoot(cmd)

            val rawItems = mutableListOf<FileItem>()
            val symlinkPaths = mutableListOf<String>()

            for (line in result.out) {
                if (line.isBlank()) continue
                val item = parseStatLine(line) ?: continue
                if (item.isSymlink) symlinkPaths.add(item.path)
                rawItems.add(item)
            }

            if (symlinkPaths.isEmpty()) {
                return@runCatching rawItems
            }

            // Resolve symlink targets and whether they point to directories in one shell batch
            val symlinkInfo = mutableMapOf<String, Pair<Boolean, String?>>()
            symlinkPaths.chunked(100).forEach { chunk ->
                val quoted = chunk.joinToString(" ") { FormatUtils.shellQuote(it) }
                val symCmd = """
                    for p in $quoted; do
                      t=${'$'}(readlink "${'$'}p" 2>/dev/null)
                      d=0
                      [ -d "${'$'}p" ] && d=1
                      printf "%s\t%s\t%s\n" "${'$'}d" "${'$'}t" "${'$'}p"
                    done
                """.trimIndent()
                val symOut = execRoot(symCmd).out
                for (line in symOut) {
                    val p = line.split("\t", limit = 3)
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

    private fun parseStatLine(line: String): FileItem? {
        val parts = line.split("\t", limit = 8)
        if (parts.size < 8) return null

        val fileType = parts[0]
        val size = parts[1].toLongOrNull() ?: 0L
        val mtimeSec = parts[2].toLongOrNull() ?: 0L
        val perms = parts[3]
        val octal = parts[4]
        val owner = parts[5]
        val group = parts[6]
        val fullPath = parts[7]
        val name = FormatUtils.fileNameFromPath(fullPath)
        if (name.isEmpty() || name == "." || name == "..") return null

        val isSymlink = fileType.contains("symbolic link", ignoreCase = true)
        val isDir = fileType.contains("directory", ignoreCase = true)

        return FileItem(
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
    }

    override suspend fun stat(path: String): FileItem? = withContext(Dispatchers.IO) {
        runCatching {
            ensureRoot().getOrThrow()
            val normalized = FormatUtils.normalizeUnixPath(path)
            val q = FormatUtils.shellQuote(normalized)
            val res = execRoot("stat -c '%F\t%s\t%Y\t%A\t%a\t%U\t%G\t%n' $q 2>/dev/null")
            val line = res.out.firstOrNull { it.isNotBlank() } ?: return@runCatching null
            val item = parseStatLine(line) ?: return@runCatching null
            if (!item.isSymlink) return@runCatching item
            val symRes = execRoot("t=\$(readlink $q 2>/dev/null); d=0; [ -d $q ] && d=1; printf '%s\t%s\n' \"\$d\" \"\$t\"")
            val symParts = symRes.out.firstOrNull()?.split("\t", limit = 2).orEmpty()
            val targetIsDir = symParts.getOrNull(0) == "1"
            val targetPath = symParts.getOrNull(1)?.ifEmpty { null }
            item.copy(
                isDirectory = targetIsDir,
                symlinkTarget = targetPath,
                size = if (targetIsDir) 0L else item.size
            )
        }.getOrNull()
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
            execRoot("([ -e $q ] || [ -L $q ]) && echo YES").out.firstOrNull() == "YES"
        }.getOrDefault(false)
    }

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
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
                ensureRoot().getOrThrow()
                val target = FormatUtils.joinUnixPath(parentPath, name)
                val q = FormatUtils.shellQuote(target)
                val res = execRoot("touch $q")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось создать файл $target" })
                }
            }
        }

    override suspend fun createSymlink(linkPath: String, targetPath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val qLink = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(linkPath))
                val qTarget = FormatUtils.shellQuote(targetPath)
                val res = execRoot("ln -sfn $qTarget $qLink")
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось создать симлинк" })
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
                val norm = FormatUtils.normalizeUnixPath(item.path)
                if (norm == "/") {
                    throw IOException("Защита: удаление корневого каталога '/' запрещено")
                }
                onProgress(item.name)
                val q = FormatUtils.shellQuote(norm)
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
                ensureRoot().getOrThrow()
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

    override suspend fun move(srcPath: String, dstPath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val dstNorm = FormatUtils.normalizeUnixPath(dstPath)
                val parent = FormatUtils.parentUnixPath(dstNorm)
                execRoot("mkdir -p ${FormatUtils.shellQuote(parent)}")
                val res = execRoot(
                    "mv -f ${FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(srcPath))} ${FormatUtils.shellQuote(dstNorm)}"
                )
                if (!res.isSuccess) {
                    throw IOException(res.err.joinToString("\n").ifBlank { "Ошибка перемещения (mv)" })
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
                    throw IOException(
                        "Файл слишком большой (${FormatUtils.formatSize(len)}, лимит ${FormatUtils.formatSize(maxBytes)})"
                    )
                }
                SuFileInputStream.open(suFile).use { it.readBytes() }
            }
        }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                val parent = FormatUtils.parentUnixPath(path)
                execRoot("mkdir -p ${FormatUtils.shellQuote(parent)}")
                val suFile = SuFile.open(path)
                SuFileOutputStream.open(suFile, false).use { it.write(bytes) }
            }
        }

    override suspend fun openInputStream(path: String): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureRoot().getOrThrow()
                SuFileInputStream.open(SuFile.open(path))
            }
        }

    override suspend fun openOutputStream(
        path: String,
        sizeHint: Long,
        append: Boolean
    ): Result<OutputStream> = withContext(Dispatchers.IO) {
        runCatching {
            ensureRoot().getOrThrow()
            val parent = FormatUtils.parentUnixPath(path)
            execRoot("mkdir -p ${FormatUtils.shellQuote(parent)}")
            SuFileOutputStream.open(SuFile.open(path), append)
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
            if (cols.size >= 4) {
                val totalKb = cols[1].toLongOrNull() ?: return@runCatching null
                val availKb = cols[3].toLongOrNull() ?: return@runCatching null
                if (totalKb <= 0L) return@runCatching null
                StorageStats(totalKb * 1024L, availKb * 1024L)
            } else null
        }.getOrNull()
    }

    suspend fun getWirelessAdbStatus(localIp: String): WirelessAdbStatus = withContext(Dispatchers.IO) {
        runCatching {
            if (!isRootGranted()) {
                return@runCatching WirelessAdbStatus(isEnabled = false, port = 5555, localIp = localIp)
            }
            val res = execRoot(
                "p=\$(getprop service.adb.tcp.port); " +
                    "[ -z \"\$p\" ] && p=\$(getprop persist.adb.tcp.port); " +
                    "s=\$(getprop init.svc.adbd); " +
                    "printf '%s|%s\n' \"\$p\" \"\$s\""
            )
            val parts = res.out.firstOrNull()?.split("|", limit = 2).orEmpty()
            val portVal = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: -1
            val svc = parts.getOrNull(1)?.trim().orEmpty()
            val running = svc.equals("running", ignoreCase = true)
            WirelessAdbStatus(
                isEnabled = portVal > 0 && running,
                port = if (portVal > 0) portVal else 5555,
                localIp = localIp,
                isAdBdRunning = running
            )
        }.getOrDefault(WirelessAdbStatus(localIp = localIp))
    }

    suspend fun setWirelessAdbEnabled(
        enabled: Boolean,
        port: Int,
        localIp: String
    ): Result<WirelessAdbStatus> = withContext(Dispatchers.IO) {
        runCatching {
            ensureRoot().getOrThrow()
            val safePort = port.coerceIn(1024, 65535)
            val propVal = if (enabled) safePort.toString() else "-1"
            val cmd = "setprop service.adb.tcp.port $propVal && stop adbd && start adbd"
            val res = execRoot(cmd)
            if (!res.isSuccess) {
                throw IOException(res.err.joinToString("\n").ifBlank { "Не удалось перезапустить adbd" })
            }
            getWirelessAdbStatus(localIp)
        }
    }
}
