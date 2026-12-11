package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.AuthType
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Properties
import java.util.Vector

object SshSessionFactory {
    fun createSession(profile: RemoteProfile): Session {
        val jsch = JSch()
        if (profile.authType == AuthType.PRIVATE_KEY && profile.privateKeyPem.isNotBlank()) {
            val keyBytes = profile.privateKeyPem.toByteArray(Charsets.UTF_8)
            val passBytes = if (profile.keyPassphrase.isNotEmpty()) {
                profile.keyPassphrase.toByteArray(Charsets.UTF_8)
            } else null
            jsch.addIdentity("key_${profile.id}", keyBytes, null, passBytes)
        }

        val session = jsch.getSession(
            profile.username.ifBlank { "root" },
            profile.host.trim(),
            profile.port
        )

        if (profile.authType == AuthType.PASSWORD) {
            session.setPassword(profile.password)
        }

        val config = Properties().apply {
            put("StrictHostKeyChecking", "no")
            put("PreferredAuthentications", "publickey,password,keyboard-interactive")
        }
        session.setConfig(config)
        session.timeout = 15_000
        session.serverAliveInterval = 15_000
        session.serverAliveCountMax = 3
        session.connect(15_000)
        return session
    }
}

class SftpFileSystem(private val profile: RemoteProfile) : FileSystemBackend {
    override val sourceType: SourceType = SourceType.SFTP

    private val mutex = Mutex()
    private var session: Session? = null
    private var channel: ChannelSftp? = null

    private suspend fun <T> withChannel(block: (ChannelSftp, Session) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (s, ch) = ensureConnectedLocked()
            try {
                block(ch, s)
            } catch (e: Exception) {
                if (!s.isConnected || !ch.isConnected) {
                    disconnectLocked()
                }
                throw e
            }
        }
    }

    private fun ensureConnectedLocked(): Pair<Session, ChannelSftp> {
        val curSession = session
        val curChannel = channel
        if (curSession != null && curSession.isConnected && curChannel != null && curChannel.isConnected) {
            return curSession to curChannel
        }
        disconnectLocked()
        val newSession = SshSessionFactory.createSession(profile)
        val newChannel = newSession.openChannel("sftp") as ChannelSftp
        newChannel.connect(15_000)
        runCatching { newChannel.setFilenameEncoding(profile.charset.ifBlank { "UTF-8" }) }
        session = newSession
        channel = newChannel
        return newSession to newChannel
    }

    private fun disconnectLocked() {
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        channel = null
        session = null
    }

    fun close() {
        disconnectLocked()
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            withChannel { ch, _ ->
                val pwd = ch.pwd()
                "Подключено к ${profile.host}:${profile.port} (каталог: $pwd)"
            }
        }
    }

    override suspend fun list(path: String): Result<List<FileItem>> = runCatching {
        withChannel { ch, _ ->
            val targetPath = FormatUtils.normalizeUnixPath(path)
            @Suppress("UNCHECKED_CAST")
            val entries = ch.ls(targetPath) as Vector<ChannelSftp.LsEntry>
            val items = mutableListOf<FileItem>()

            for (entry in entries) {
                val name = entry.filename
                if (name == "." || name == "..") continue
                val attrs: SftpATTRS = entry.attrs
                val fullPath = FormatUtils.joinUnixPath(targetPath, name)
                val isSymlink = attrs.isLink
                var isDir = attrs.isDir
                var symlinkTarget: String? = null

                if (isSymlink) {
                    symlinkTarget = runCatching { ch.readlink(fullPath) }.getOrNull()
                    isDir = runCatching { ch.stat(fullPath).isDir }.getOrDefault(false)
                }

                val modeBits = attrs.permissions and 0xFFF
                items.add(
                    FileItem(
                        name = name,
                        path = fullPath,
                        isDirectory = isDir,
                        isSymlink = isSymlink,
                        symlinkTarget = symlinkTarget,
                        size = if (isDir) 0L else attrs.size,
                        lastModified = attrs.mTime.toLong() * 1000L,
                        permissions = FormatUtils.formatUnixMode(modeBits),
                        octalPermissions = FormatUtils.modeToOctal(modeBits),
                        owner = attrs.uId.toString(),
                        group = attrs.gId.toString(),
                        sourceType = SourceType.SFTP
                    )
                )
            }
            items
        }
    }

    override suspend fun exists(path: String): Boolean = runCatching {
        withChannel { ch, _ ->
            runCatching { ch.lstat(path) }.isSuccess
        }
    }.getOrDefault(false)

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            ch.mkdir(FormatUtils.joinUnixPath(parentPath, name))
        }
    }

    override suspend fun createFile(parentPath: String, name: String): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            val target = FormatUtils.joinUnixPath(parentPath, name)
            ch.put(byteArrayOf().inputStream(), target)
        }
    }

    override suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit
    ): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            for (item in items) {
                deleteRecursive(ch, item.path, item.isDirectory && !item.isSymlink, onProgress)
            }
        }
    }

    private fun deleteRecursive(
        ch: ChannelSftp,
        path: String,
        isRealDirectory: Boolean,
        onProgress: (String) -> Unit
    ) {
        onProgress(FormatUtils.fileNameFromPath(path))
        if (isRealDirectory) {
            @Suppress("UNCHECKED_CAST")
            val children = ch.ls(path) as Vector<ChannelSftp.LsEntry>
            for (child in children) {
                if (child.filename == "." || child.filename == "..") continue
                val childPath = FormatUtils.joinUnixPath(path, child.filename)
                val childRealDir = child.attrs.isDir && !child.attrs.isLink
                deleteRecursive(ch, childPath, childRealDir, onProgress)
            }
            ch.rmdir(path)
        } else {
            ch.rm(path)
        }
    }

    override suspend fun rename(item: FileItem, newName: String): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            val parent = FormatUtils.parentUnixPath(item.path)
            val dst = FormatUtils.joinUnixPath(parent, newName)
            ch.rename(item.path, dst)
        }
    }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> = runCatching {
        withChannel { ch, _ ->
            val attrs = ch.stat(path)
            if (attrs.size > maxBytes) {
                throw IOException("Файл слишком большой (${FormatUtils.formatSize(attrs.size)}, лимит ${FormatUtils.formatSize(maxBytes)})")
            }
            val out = ByteArrayOutputStream()
            ch.get(path, out)
            out.toByteArray()
        }
    }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            ch.put(bytes.inputStream(), path, ChannelSftp.OVERWRITE)
        }
    }

    override suspend fun openInputStream(path: String): Result<InputStream> = runCatching {
        val streamChannel = mutex.withLock {
            val (s, _) = ensureConnectedLocked()
            val newCh = s.openChannel("sftp") as ChannelSftp
            newCh.connect(15_000)
            runCatching { newCh.setFilenameEncoding(profile.charset.ifBlank { "UTF-8" }) }
            newCh
        }
        val rawStream = try {
            streamChannel.get(path)
        } catch (e: Exception) {
            runCatching { streamChannel.disconnect() }
            throw e
        }
        object : FilterInputStream(rawStream) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { streamChannel.disconnect() }
                }
            }
        }
    }

    override suspend fun openOutputStream(path: String, sizeHint: Long): Result<OutputStream> = runCatching {
        val streamChannel = mutex.withLock {
            val (s, _) = ensureConnectedLocked()
            val newCh = s.openChannel("sftp") as ChannelSftp
            newCh.connect(15_000)
            runCatching { newCh.setFilenameEncoding(profile.charset.ifBlank { "UTF-8" }) }
            newCh
        }
        val rawStream = try {
            ensureDirs(streamChannel, FormatUtils.parentUnixPath(path))
            streamChannel.put(path, ChannelSftp.OVERWRITE)
        } catch (e: Exception) {
            runCatching { streamChannel.disconnect() }
            throw e
        }
        object : FilterOutputStream(rawStream) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
            }

            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { streamChannel.disconnect() }
                }
            }
        }
    }

    private fun ensureDirs(ch: ChannelSftp, dirPath: String) {
        val normalized = FormatUtils.normalizeUnixPath(dirPath)
        if (normalized == "/") return
        val parts = normalized.split('/').filter { it.isNotEmpty() }
        var cur = ""
        for (part in parts) {
            cur += "/$part"
            if (runCatching { ch.stat(cur) }.isFailure) {
                runCatching { ch.mkdir(cur) }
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
        withChannel { ch, _ ->
            val mode = octalMode.toInt(8)
            ch.chmod(mode, path)
        }
    }
}
