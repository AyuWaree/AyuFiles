package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.model.AuthType
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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
        val timeout = profile.connectTimeoutMs.coerceIn(5_000, 60_000)
        session.setConfig(config)
        session.timeout = timeout
        if (profile.keepAliveSeconds > 0) {
            session.serverAliveInterval = profile.keepAliveSeconds * 1000
            session.serverAliveCountMax = 3
        }
        session.connect(timeout)
        return session
    }
}

class SftpFileSystem(private val profile: RemoteProfile) : FileSystemBackend {
    override val sourceType: SourceType = SourceType.SFTP

    private val mutex = Mutex()
    private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
        val timeout = profile.connectTimeoutMs.coerceIn(5_000, 60_000)
        val newSession = SshSessionFactory.createSession(profile)
        val newChannel = newSession.openChannel("sftp") as ChannelSftp
        newChannel.connect(timeout)
        runCatching { newChannel.setFilenameEncoding(profile.charset.ifBlank { "UTF-8" }) }
        session = newSession
        channel = newChannel
        return newSession to newChannel
    }

    private fun disconnectLocked() {
        val ch = channel
        val s = session
        channel = null
        session = null
        runCatching { ch?.disconnect() }
        runCatching { s?.disconnect() }
    }

    fun close() {
        val ch = channel
        val s = session
        channel = null
        session = null
        if (ch != null || s != null) {
            teardownScope.launch {
                runCatching { ch?.disconnect() }
                runCatching { s?.disconnect() }
            }
        }
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            withChannel { ch, s ->
                val pwd = ch.pwd()
                val ver = runCatching { s.serverVersion }.getOrNull().orEmpty()
                val extra = if (ver.isNotBlank()) " • $ver" else ""
                "Подключено к ${profile.host}:${profile.port} (каталог: $pwd$extra)"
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
                val fullPath = FormatUtils.joinUnixPath(targetPath, name)
                items.add(attrsToFileItem(ch, name, fullPath, entry.attrs))
            }
            items
        }
    }

    private fun attrsToFileItem(
        ch: ChannelSftp,
        name: String,
        fullPath: String,
        attrs: SftpATTRS
    ): FileItem {
        val isSymlink = attrs.isLink
        var isDir = attrs.isDir
        var symlinkTarget: String? = null

        if (isSymlink) {
            symlinkTarget = runCatching { ch.readlink(fullPath) }.getOrNull()
            isDir = runCatching { ch.stat(fullPath).isDir }.getOrDefault(false)
        }

        val modeBits = attrs.permissions and 0xFFF
        return FileItem(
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
    }

    override suspend fun stat(path: String): FileItem? = runCatching {
        withChannel { ch, _ ->
            val normalized = FormatUtils.normalizeUnixPath(path)
            val attrs = ch.lstat(normalized)
            val name = FormatUtils.fileNameFromPath(normalized)
            attrsToFileItem(ch, name, normalized, attrs)
        }
    }.getOrNull()

    override suspend fun exists(path: String): Boolean = runCatching {
        withChannel { ch, _ ->
            runCatching { ch.lstat(FormatUtils.normalizeUnixPath(path)) }.isSuccess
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

    override suspend fun createSymlink(linkPath: String, targetPath: String): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            val normLink = FormatUtils.normalizeUnixPath(linkPath)
            runCatching { ch.rm(normLink) }
            ch.symlink(targetPath, normLink)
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

    override suspend fun move(srcPath: String, dstPath: String): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            val srcNorm = FormatUtils.normalizeUnixPath(srcPath)
            val dstNorm = FormatUtils.normalizeUnixPath(dstPath)
            ensureDirs(ch, FormatUtils.parentUnixPath(dstNorm))
            runCatching {
                val existing = ch.lstat(dstNorm)
                if (!existing.isDir) ch.rm(dstNorm)
            }
            ch.rename(srcNorm, dstNorm)
        }
    }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> = runCatching {
        withChannel { ch, _ ->
            val attrs = ch.stat(path)
            if (attrs.size > maxBytes) {
                throw IOException(
                    "Файл слишком большой (${FormatUtils.formatSize(attrs.size)}, лимит ${FormatUtils.formatSize(maxBytes)})"
                )
            }
            val out = ByteArrayOutputStream()
            ch.get(path, out)
            out.toByteArray()
        }
    }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = runCatching {
        withChannel { ch, _ ->
            ensureDirs(ch, FormatUtils.parentUnixPath(path))
            ch.put(bytes.inputStream(), path, ChannelSftp.OVERWRITE)
        }
    }

    override suspend fun openInputStream(path: String): Result<InputStream> =
        openInputStreamAt(path, 0L)

    override suspend fun openInputStreamAt(path: String, offset: Long): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                val timeout = profile.connectTimeoutMs.coerceIn(5_000, 60_000)
                val streamChannel = mutex.withLock {
                    val (s, _) = ensureConnectedLocked()
                    val newCh = s.openChannel("sftp") as ChannelSftp
                    newCh.connect(timeout)
                    runCatching { newCh.setFilenameEncoding(profile.charset.ifBlank { "UTF-8" }) }
                    newCh
                }
                val rawStream = try {
                    if (offset > 0L) streamChannel.get(path, null, offset) else streamChannel.get(path)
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
        }

    override suspend fun openOutputStream(
        path: String,
        sizeHint: Long,
        append: Boolean
    ): Result<OutputStream> = withContext(Dispatchers.IO) {
        runCatching {
            val timeout = profile.connectTimeoutMs.coerceIn(5_000, 60_000)
            val streamChannel = mutex.withLock {
                val (s, _) = ensureConnectedLocked()
                val newCh = s.openChannel("sftp") as ChannelSftp
                newCh.connect(timeout)
                runCatching { newCh.setFilenameEncoding(profile.charset.ifBlank { "UTF-8" }) }
                newCh
            }
            val mode = if (append) ChannelSftp.APPEND else ChannelSftp.OVERWRITE
            val rawStream = try {
                ensureDirs(streamChannel, FormatUtils.parentUnixPath(path))
                streamChannel.put(path, mode)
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
        withChannel { ch, s ->
            val norm = FormatUtils.normalizeUnixPath(path)
            val modeInt = octalMode.trim().takeIf { it.isNotEmpty() }?.toInt(8)
            val uid = owner?.trim()?.toIntOrNull()
            val gid = group?.trim()?.toIntOrNull()

            applySftpPerms(ch, norm, modeInt, uid, gid, recursive)

            // If non-numeric username/group name was supplied, try via SSH exec channel
            val needNamedChown = (!owner.isNullOrBlank() && uid == null) || (!group.isNullOrBlank() && gid == null)
            if (needNamedChown) {
                val spec = when {
                    !owner.isNullOrBlank() && !group.isNullOrBlank() -> "${owner.trim()}:${group.trim()}"
                    !owner.isNullOrBlank() -> owner.trim()
                    else -> ":${group!!.trim()}"
                }
                val rec = if (recursive) "-R " else ""
                execSshCommand(s, "chown $rec${FormatUtils.shellQuote(spec)} ${FormatUtils.shellQuote(norm)}")
            }
        }
    }

    private fun applySftpPerms(
        ch: ChannelSftp,
        path: String,
        mode: Int?,
        uid: Int?,
        gid: Int?,
        recursive: Boolean
    ) {
        if (mode != null) ch.chmod(mode, path)
        if (uid != null) ch.chown(uid, path)
        if (gid != null) ch.chgrp(gid, path)

        if (recursive) {
            val attrs = runCatching { ch.lstat(path) }.getOrNull() ?: return
            if (attrs.isDir && !attrs.isLink) {
                @Suppress("UNCHECKED_CAST")
                val children = ch.ls(path) as Vector<ChannelSftp.LsEntry>
                for (child in children) {
                    if (child.filename == "." || child.filename == "..") continue
                    val childPath = FormatUtils.joinUnixPath(path, child.filename)
                    val childIsDir = child.attrs.isDir && !child.attrs.isLink
                    applySftpPerms(ch, childPath, mode, uid, gid, childIsDir)
                }
            }
        }
    }

    suspend fun computeRemoteHashesFast(path: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        runCatching {
            withChannel { _, s ->
                val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
                val out = execSshCommand(
                    s,
                    "m=\$(md5sum $q 2>/dev/null | awk '{print \$1}'); " +
                        "s=\$(sha256sum $q 2>/dev/null | awk '{print \$1}'); " +
                        "printf '%s|%s\n' \"\$m\" \"\$s\""
                ).trim()
                val parts = out.split("|")
                val md5 = parts.getOrNull(0)?.trim().orEmpty()
                val sha = parts.getOrNull(1)?.trim().orEmpty()
                if (md5.length == 32 && sha.length == 64) md5 to sha else null
            }
        }.getOrNull()
    }

    private fun execSshCommand(s: Session, command: String): String {
        val exec = s.openChannel("exec") as ChannelExec
        return try {
            exec.setCommand(command)
            val input = exec.inputStream
            exec.connect(10_000)
            val bytes = input.readBytes()
            String(bytes, Charsets.UTF_8)
        } finally {
            runCatching { exec.disconnect() }
        }
    }

    override suspend fun getStorageStats(path: String): StorageStats? = withContext(Dispatchers.IO) {
        runCatching {
            withChannel { ch, _ ->
                val stat = ch.statVFS(FormatUtils.normalizeUnixPath(path))
                val unit = if (stat.fragmentSize > 0L) stat.fragmentSize else stat.blockSize
                if (unit <= 0L || stat.blocks <= 0L) return@withChannel null
                val total = stat.blocks * unit
                val avail = stat.availBlocks.coerceAtLeast(0L) * unit
                StorageStats(totalBytes = total, freeBytes = avail)
            }
        }.getOrNull()
    }
}
