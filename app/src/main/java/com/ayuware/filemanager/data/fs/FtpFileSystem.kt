package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.AuthType
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.Dispatchers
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
import javax.net.ssl.X509TrustManager

class FtpFileSystem(private val profile: RemoteProfile) : FileSystemBackend {
    override val sourceType: SourceType =
        if (profile.protocol == RemoteProtocol.FTP) SourceType.FTP else SourceType.FTPS

    private val mutex = Mutex()
    private var client: FTPClient? = null

    private fun createClient(): FTPClient {
        val ftp = when (profile.protocol) {
            RemoteProtocol.FTPS_IMPLICIT -> FTPSClient(true).apply { trustManager = permissiveTrustManager }
            RemoteProtocol.FTPS_EXPLICIT -> FTPSClient(false).apply { trustManager = permissiveTrustManager }
            else -> FTPClient()
        }
        ftp.controlEncoding = profile.charset.ifBlank { "UTF-8" }
        ftp.connectTimeout = 12_000
        ftp.defaultTimeout = 15_000
        ftp.autodetectUTF8 = true

        ftp.connect(profile.host.trim(), profile.port)
        val reply = ftp.replyCode
        if (!FTPReply.isPositiveCompletion(reply)) {
            ftp.disconnect()
            throw IOException("FTP сервер отклонил подключение (код $reply)")
        }

        val user = if (profile.authType == AuthType.ANONYMOUS || profile.username.isBlank()) {
            "anonymous"
        } else {
            profile.username
        }
        val pass = if (profile.authType == AuthType.ANONYMOUS) "anonymous@ayufiles" else profile.password

        if (!ftp.login(user, pass)) {
            ftp.disconnect()
            throw IOException("Ошибка авторизации FTP для пользователя '$user'")
        }

        if (ftp is FTPSClient) {
            runCatching {
                ftp.execPBSZ(0)
                ftp.execPROT("P")
            }
        }

        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        if (profile.passiveMode) {
            ftp.enterLocalPassiveMode()
        } else {
            ftp.enterLocalActiveMode()
        }
        runCatching { ftp.sendCommand("OPTS", "UTF8 ON") }
        return ftp
    }

    private suspend fun <T> withClient(block: (FTPClient) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ftp = ensureConnectedLocked()
            try {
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
        runCatching {
            if (client?.isConnected == true) {
                client?.logout()
                client?.disconnect()
            }
        }
        client = null
    }

    fun close() {
        disconnectLocked()
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            withClient { ftp ->
                val pwd = ftp.printWorkingDirectory() ?: "/"
                "Подключено к ${profile.host}:${profile.port} (каталог: $pwd)"
            }
        }
    }

    override suspend fun list(path: String): Result<List<FileItem>> = runCatching {
        withClient { ftp ->
            val target = FormatUtils.normalizeUnixPath(path)
            val ftpFiles: Array<FTPFile> = runCatching {
                if (ftp.hasFeature("MLSD")) ftp.mlistDir(target) else ftp.listFiles(target)
            }.getOrElse {
                ftp.listFiles(target)
            }

            ftpFiles.mapNotNull { f ->
                val name = f.name ?: return@mapNotNull null
                if (name == "." || name == "..") return@mapNotNull null
                val fullPath = FormatUtils.joinUnixPath(target, name)
                val isDir = f.isDirectory
                FileItem(
                    name = name,
                    path = fullPath,
                    isDirectory = isDir,
                    isSymlink = f.isSymbolicLink,
                    symlinkTarget = f.link,
                    size = if (isDir) 0L else f.size.coerceAtLeast(0L),
                    lastModified = f.timestamp?.timeInMillis ?: 0L,
                    permissions = formatFtpPerms(f),
                    owner = f.user?.ifBlank { null },
                    group = f.group?.ifBlank { null },
                    sourceType = sourceType
                )
            }
        }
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

    override suspend fun exists(path: String): Boolean = runCatching {
        withClient { ftp ->
            val parent = FormatUtils.parentUnixPath(path)
            val name = FormatUtils.fileNameFromPath(path)
            ftp.listFiles(parent).any { it.name == name }
        }
    }.getOrDefault(false)

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val target = FormatUtils.joinUnixPath(parentPath, name)
            if (!ftp.makeDirectory(target)) {
                throw IOException("Не удалось создать папку '$name': ${ftp.replyString}")
            }
        }
    }

    override suspend fun createFile(parentPath: String, name: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val target = FormatUtils.joinUnixPath(parentPath, name)
            if (!ftp.storeFile(target, ByteArrayInputStream(byteArrayOf()))) {
                throw IOException("Не удалось создать файл '$name': ${ftp.replyString}")
            }
        }
    }

    override suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit
    ): Result<Unit> = runCatching {
        withClient { ftp ->
            for (item in items) {
                deleteRecursive(ftp, item.path, item.isDirectory, onProgress)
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
            val children = ftp.listFiles(path)
            for (child in children) {
                if (child.name == "." || child.name == "..") continue
                val childPath = FormatUtils.joinUnixPath(path, child.name)
                deleteRecursive(ftp, childPath, child.isDirectory, onProgress)
            }
            if (!ftp.removeDirectory(path)) {
                throw IOException("Ошибка удаления папки $path: ${ftp.replyString}")
            }
        } else {
            if (!ftp.deleteFile(path)) {
                throw IOException("Ошибка удаления файла $path: ${ftp.replyString}")
            }
        }
    }

    override suspend fun rename(item: FileItem, newName: String): Result<Unit> = runCatching {
        withClient { ftp ->
            val dst = FormatUtils.joinUnixPath(FormatUtils.parentUnixPath(item.path), newName)
            if (!ftp.rename(item.path, dst)) {
                throw IOException("Не удалось переименовать: ${ftp.replyString}")
            }
        }
    }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> = runCatching {
        withClient { ftp ->
            val out = ByteArrayOutputStream()
            if (!ftp.retrieveFile(path, out)) {
                throw IOException("Ошибка чтения файла $path: ${ftp.replyString}")
            }
            if (out.size() > maxBytes) {
                throw IOException("Файл слишком большой (${FormatUtils.formatSize(out.size().toLong())})")
            }
            out.toByteArray()
        }
    }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = runCatching {
        withClient { ftp ->
            if (!ftp.storeFile(path, ByteArrayInputStream(bytes))) {
                throw IOException("Ошибка записи $path: ${ftp.replyString}")
            }
        }
    }

    override suspend fun openInputStream(path: String): Result<InputStream> = withContext(Dispatchers.IO) {
        runCatching {
            val streamClient = createClient()
            val raw = streamClient.retrieveFileStream(path)
                ?: run {
                    val reply = streamClient.replyString
                    runCatching { streamClient.disconnect() }
                    throw IOException("Не удалось открыть поток чтения $path: $reply")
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

    override suspend fun openOutputStream(path: String, sizeHint: Long): Result<OutputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                val streamClient = createClient()
                ensureDirs(streamClient, FormatUtils.parentUnixPath(path))
                val raw = streamClient.storeFileStream(path)
                    ?: run {
                        val reply = streamClient.replyString
                        runCatching { streamClient.disconnect() }
                        throw IOException("Не удалось открыть поток записи $path: $reply")
                    }
                object : FilterOutputStream(raw) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        out.write(b, off, len)
                    }

                    override fun close() {
                        try {
                            super.close()
                            if (!streamClient.completePendingCommand()) {
                                throw IOException("FTP не подтвердил запись $path: ${streamClient.replyString}")
                            }
                        } finally {
                            runCatching { streamClient.logout() }
                            runCatching { streamClient.disconnect() }
                        }
                    }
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
            ftp.makeDirectory(cur)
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
