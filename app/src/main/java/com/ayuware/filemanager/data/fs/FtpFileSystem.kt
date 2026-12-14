package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.AuthType
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.cert.X509Certificate
import java.time.Duration
import javax.net.ssl.X509TrustManager

class FtpFileSystem(private val profile: RemoteProfile) : FileSystemBackend {
    override val sourceType: SourceType =
        if (profile.protocol == RemoteProtocol.FTP) SourceType.FTP else SourceType.FTPS

    private val mutex = Mutex()
    private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: FTPClient? = null

    private fun createClient(): FTPClient {
        val ftp = when (profile.protocol) {
            RemoteProtocol.FTPS_IMPLICIT -> FTPSClient(true).apply { trustManager = permissiveTrustManager }
            RemoteProtocol.FTPS_EXPLICIT -> FTPSClient(false).apply { trustManager = permissiveTrustManager }
            else -> FTPClient()
        }
        val timeoutMs = profile.connectTimeoutMs.coerceIn(5_000, 60_000)
        ftp.controlEncoding = profile.charset.ifBlank { "UTF-8" }
        ftp.connectTimeout = timeoutMs
        ftp.defaultTimeout = timeoutMs
        ftp.setDataTimeout(Duration.ofSeconds(45))
        if (profile.keepAliveSeconds > 0) {
            ftp.setControlKeepAliveTimeout(Duration.ofSeconds(profile.keepAliveSeconds.toLong()))
        }
        ftp.autodetectUTF8 = profile.charset.isBlank() || profile.charset.equals("UTF-8", ignoreCase = true)

        val safePort = profile.port.coerceIn(1, 65535)
        ftp.connect(profile.host.trim(), safePort)
        ftp.soTimeout = 45_000
        val reply = ftp.replyCode
        if (!FTPReply.isPositiveCompletion(reply)) {
            runCatching { ftp.disconnect() }
            throw IOException("FTP сервер отклонил подключение (код $reply)")
        }

        val user = if (profile.authType == AuthType.ANONYMOUS || profile.username.isBlank()) {
            "anonymous"
        } else {
            profile.username
        }
        val pass = if (profile.authType == AuthType.ANONYMOUS) "anonymous@ayufiles" else profile.password

        if (!ftp.login(user, pass)) {
            runCatching { ftp.disconnect() }
            throw IOException("Ошибка авторизации FTP для пользователя '$user'")
        }

        if (ftp is FTPSClient) {
            runCatching {
                ftp.execPBSZ(0)
                ftp.execPROT("P")
            }
        }

        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        applyTransferMode(ftp)
        if (ftp.autodetectUTF8) {
            runCatching { ftp.sendCommand("OPTS", "UTF8 ON") }
        }
        return ftp
    }

    private fun applyTransferMode(ftp: FTPClient) {
        if (profile.passiveMode) {
            ftp.enterLocalPassiveMode()
        } else {
            ftp.enterLocalActiveMode()
        }
    }

    private suspend fun <T> withClient(block: (FTPClient) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ftp = ensureConnectedLocked()
            try {
                applyTransferMode(ftp)
                block(ftp)
            } catch (e: Exception) {
                disconnectLocked()
                throw e
            }
        }
    }

    private fun ensureConnectedLocked(): FTPClient {
        val current = client
        if (current != null && current.isConnected) {
            val alive = runCatching { current.sendNoOp() }.getOrDefault(false)
            if (alive) return current
        }
        disconnectLocked()
        val created = createClient()
        client = created
        return created
    }

    private fun disconnectLocked() {
        val old = client
        client = null
        if (old != null) {
            runCatching {
                if (old.isConnected) {
                    runCatching { old.logout() }
                    runCatching { old.disconnect() }
                }
            }
        }
    }

    fun close() {
        val old = client
        client = null
        if (old != null) {
            teardownScope.launch {
                runCatching {
                    if (old.isConnected) {
                        runCatching { old.logout() }
                        runCatching { old.disconnect() }
                    }
                }
            }
        }
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            withClient { ftp ->
                val pwd = ftp.printWorkingDirectory() ?: "/"
                val sys = runCatching { ftp.systemType }.getOrNull().orEmpty()
                val suffix = if (sys.isNotBlank()) ", $sys" else ""
                "Подключено к ${profile.host}:${profile.port} (каталог: $pwd$suffix)"
            }
        }
    }

    override suspend fun list(path: String): Result<List<FileItem>> = runCatching {
        withClient { ftp ->
            val target = FormatUtils.normalizeUnixPath(path)
            // CWD first avoids FTP globbing issues with spaces and brackets like [2026]
            val cwdChanged = ftp.changeWorkingDirectory(target)
            val ftpFiles: Array<FTPFile> = if (cwdChanged) {
                runCatching {
                    if (ftp.hasFeature("MLSD")) ftp.mlistDir() else ftp.listFiles()
                }.getOrElse {
                    ftp.listFiles()
                }
            } else if (target == "/") {
                runCatching {
                    if (ftp.hasFeature("MLSD")) ftp.mlistDir() else ftp.listFiles()
                }.getOrElse {
                    ftp.listFiles()
                }
            } else {
                runCatching {
                    if (ftp.hasFeature("MLSD")) ftp.mlistDir(target) else ftp.listFiles(target)
                }.getOrElse {
                    throw IOException("Не удалось открыть каталог $target: ${ftp.replyString.trim()}")
                }
            }

            ftpFiles.mapNotNull { f -> toFileItem(f, target) }.distinctBy { it.path }
        }
    }

    private fun extractFtpEntryName(rawName: String?): String? {
        val raw = rawName?.replace('\\', '/')?.trim()?.trimEnd('/') ?: return null
        val leaf = raw.substringAfterLast('/')
        if (leaf.isEmpty() || leaf == "." || leaf == "..") return null
        return leaf
    }

    private fun toFileItem(f: FTPFile, parentDir: String): FileItem? {
        val listing = f.rawListing.orEmpty()
        if (listing.contains("type=cdir", ignoreCase = true) ||
            listing.contains("type=pdir", ignoreCase = true)
        ) {
            return null
        }
        val name = extractFtpEntryName(f.name) ?: return null
        val fullPath = FormatUtils.joinUnixPath(parentDir, name)
        val isDir = f.isDirectory
        val perms = formatFtpPerms(f)
        return FileItem(
            name = name,
            path = fullPath,
            isDirectory = isDir,
            isSymlink = f.isSymbolicLink,
            symlinkTarget = f.link,
            size = if (isDir) 0L else f.size.coerceAtLeast(0L),
            lastModified = f.timestamp?.timeInMillis ?: 0L,
            permissions = perms,
            octalPermissions = permsToOctal(perms),
            owner = f.user?.ifBlank { null },
            group = f.group?.ifBlank { null },
            sourceType = sourceType
        )
    }

    private fun formatFtpPerms(f: FTPFile): String {
        val sb = StringBuilder(9)
        val scopes = intArrayOf(FTPFile.USER_ACCESS, FTPFile.GROUP_ACCESS, FTPFile.WORLD_ACCESS)
        for (scope in scopes) {
            sb.append(if (f.hasPermission(scope, FTPFile.READ_PERMISSION)) 'r' else '-')
            sb.append(if (f.hasPermission(scope, FTPFile.WRITE_PERMISSION)) 'w' else '-')
            sb.append(if (f.hasPermission(scope, FTPFile.EXECUTE_PERMISSION)) 'x' else '-')
        }
        return sb.toString()
    }

    private fun permsToOctal(perms: String): String? {
        if (perms.length < 9) return null
        var mode = 0
        val bits = intArrayOf(0x100, 0x080, 0x040, 0x020, 0x010, 0x008, 0x004, 0x002, 0x001)
        for (i in 0 until 9) {
            if (perms[i] != '-') mode = mode or bits[i]
        }
        return FormatUtils.modeToOctal(mode)
    }

    override suspend fun stat(path: String): FileItem? = runCatching {
        withClient { ftp ->
            val normalized = FormatUtils.normalizeUnixPath(path)
            if (normalized == "/") {
                return@withClient FileItem(
                    name = "/",
                    path = "/",
                    isDirectory = true,
                    sourceType = sourceType
                )
            }
            val parent = FormatUtils.parentUnixPath(normalized)
            val targetName = FormatUtils.fileNameFromPath(normalized)

            if (runCatching { ftp.hasFeature("MLST") }.getOrDefault(false)) {
                val mFile = runCatching { ftp.mlistFile(normalized) }.getOrNull()
                if (mFile != null) {
                    return@withClient toFileItem(mFile, parent)?.copy(name = targetName, path = normalized)
                }
            }

            val files = if (ftp.changeWorkingDirectory(parent)) {
                runCatching {
                    if (ftp.hasFeature("MLSD")) ftp.mlistDir() else ftp.listFiles()
                }.getOrElse { ftp.listFiles() }
            } else {
                ftp.listFiles(parent)
            }
            val found = files.firstOrNull { extractFtpEntryName(it.name) == targetName }
                ?: return@withClient null
            toFileItem(found, parent)?.copy(name = targetName, path = normalized)
        }
    }.getOrNull()

    override suspend fun exists(path: String): Boolean = stat(path) != null

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val target = FormatUtils.joinUnixPath(parentPath, name)
            if (!ftp.makeDirectory(target)) {
                throw IOException("Не удалось создать папку '$name': ${ftp.replyString.trim()}")
            }
        }
    }

    override suspend fun createFile(parentPath: String, name: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val target = FormatUtils.joinUnixPath(parentPath, name)
            if (!ftp.storeFile(target, ByteArrayInputStream(byteArrayOf()))) {
                throw IOException("Не удалось создать файл '$name': ${ftp.replyString.trim()}")
            }
        }
    }

    override suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit
    ): Result<Unit> = runCatching {
        withClient { ftp ->
            for (item in items) {
                deleteRecursive(ftp, item.path, item.isDirectory && !item.isSymlink, onProgress)
            }
        }
    }

    private fun deleteRecursive(
        ftp: FTPClient,
        path: String,
        isDir: Boolean,
        onProgress: (String) -> Unit
    ) {
        onProgress(FormatUtils.fileNameFromPath(path))
        if (isDir) {
            val children = if (ftp.changeWorkingDirectory(path)) {
                runCatching {
                    if (ftp.hasFeature("MLSD")) ftp.mlistDir() else ftp.listFiles()
                }.getOrElse { ftp.listFiles() }
            } else {
                ftp.listFiles(path)
            }
            for (child in children) {
                val cName = extractFtpEntryName(child.name) ?: continue
                val childPath = FormatUtils.joinUnixPath(path, cName)
                deleteRecursive(ftp, childPath, child.isDirectory && !child.isSymbolicLink, onProgress)
            }
            runCatching { ftp.changeWorkingDirectory(FormatUtils.parentUnixPath(path)) }
            if (!ftp.removeDirectory(path)) {
                throw IOException("Ошибка удаления папки $path: ${ftp.replyString.trim()}")
            }
        } else {
            if (!ftp.deleteFile(path)) {
                throw IOException("Ошибка удаления файла $path: ${ftp.replyString.trim()}")
            }
        }
    }

    override suspend fun rename(item: FileItem, newName: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val dst = FormatUtils.joinUnixPath(FormatUtils.parentUnixPath(item.path), newName)
            if (!ftp.rename(item.path, dst)) {
                throw IOException("Не удалось переименовать: ${ftp.replyString.trim()}")
            }
        }
    }

    override suspend fun move(srcPath: String, dstPath: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val srcNorm = FormatUtils.normalizeUnixPath(srcPath)
            val dstNorm = FormatUtils.normalizeUnixPath(dstPath)
            ensureDirs(ftp, FormatUtils.parentUnixPath(dstNorm))
            runCatching { ftp.deleteFile(dstNorm) }
            if (!ftp.rename(srcNorm, dstNorm)) {
                throw IOException("Серверное перемещение FTP (RNFR/RNTO) отклонено: ${ftp.replyString.trim()}")
            }
        }
    }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Stream with strict byte cap to prevent OutOfMemoryError on huge remote files
                openInputStream(path).getOrThrow().use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) {
                            throw IOException(
                                "Файл превышает лимит предпросмотра (${FormatUtils.formatSize(maxBytes)})"
                            )
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }
        }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = runCatching {
        withClient { ftp ->
            ensureDirs(ftp, FormatUtils.parentUnixPath(path))
            if (!ftp.storeFile(path, ByteArrayInputStream(bytes))) {
                throw IOException("Ошибка записи $path: ${ftp.replyString.trim()}")
            }
        }
    }

    override suspend fun openInputStream(path: String): Result<InputStream> =
        openInputStreamAt(path, 0L)

    override suspend fun openInputStreamAt(path: String, offset: Long): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                val streamClient = createClient()
                if (offset > 0L) {
                    streamClient.restartOffset = offset
                }
                val raw = streamClient.retrieveFileStream(path)
                    ?: run {
                        val reply = streamClient.replyString
                        runCatching { streamClient.disconnect() }
                        throw IOException("Не удалось открыть поток чтения $path: ${reply?.trim()}")
                    }
                object : FilterInputStream(raw) {
                    override fun close() {
                        try {
                            super.close()
                            runCatching { streamClient.completePendingCommand() }
                        } finally {
                            runCatching { streamClient.logout() }
                            runCatching { streamClient.disconnect() }
                        }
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
            val streamClient = createClient()
            ensureDirs(streamClient, FormatUtils.parentUnixPath(path))
            val raw = (if (append) streamClient.appendFileStream(path) else streamClient.storeFileStream(path))
                ?: run {
                    val reply = streamClient.replyString
                    runCatching { streamClient.disconnect() }
                    throw IOException("Не удалось открыть поток записи $path: ${reply?.trim()}")
                }
            object : FilterOutputStream(raw) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                }

                override fun close() {
                    try {
                        super.close()
                        if (!streamClient.completePendingCommand()) {
                            throw IOException("FTP не подтвердил запись $path: ${streamClient.replyString?.trim()}")
                        }
                    } finally {
                        runCatching { streamClient.logout() }
                        runCatching { streamClient.disconnect() }
                    }
                }
            }
        }
    }

    override suspend fun setPermissions(
        path: String,
        octalMode: String,
        owner: String?,
        group: String?,
        recursive: Boolean
    ): Result<Unit> = runCatching {
        withClient { ftp ->
            val cleanMode = octalMode.trim().ifBlank { "644" }
            chmodFtpRecursive(ftp, FormatUtils.normalizeUnixPath(path), cleanMode, recursive)
        }
    }

    private fun chmodFtpRecursive(ftp: FTPClient, path: String, mode: String, recursive: Boolean) {
        if (!ftp.sendSiteCommand("CHMOD $mode $path")) {
            throw IOException("Сервер FTP не поддерживает SITE CHMOD: ${ftp.replyString.trim()}")
        }
        if (recursive) {
            val children = if (ftp.changeWorkingDirectory(path)) {
                runCatching {
                    if (ftp.hasFeature("MLSD")) ftp.mlistDir() else ftp.listFiles()
                }.getOrElse { emptyArray() }
            } else emptyArray()
            for (child in children) {
                val cName = extractFtpEntryName(child.name) ?: continue
                val childPath = FormatUtils.joinUnixPath(path, cName)
                chmodFtpRecursive(ftp, childPath, mode, recursive = child.isDirectory && !child.isSymbolicLink)
            }
        }
    }

    private fun ensureDirs(ftp: FTPClient, dirPath: String) {
        val normalized = FormatUtils.normalizeUnixPath(dirPath)
        if (normalized == "/") return
        val parts = normalized.split('/').filter { it.isNotEmpty() }
        var cur = ""
        for (part in parts) {
            cur += "/$part"
            if (!ftp.changeWorkingDirectory(cur)) {
                ftp.makeDirectory(cur)
            }
        }
    }

    companion object {
        private val permissiveTrustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }
}
