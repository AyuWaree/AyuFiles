package com.ayuware.filemanager.service

import com.ayuware.filemanager.model.FtpServerConfig
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class FtpServerRuntimeState(
    val isRunning: Boolean = false,
    val serverUrl: String = "",
    val activeConnections: Int = 0,
    val bytesSent: Long = 0L,
    val bytesReceived: Long = 0L,
    val error: String? = null,
    val logs: List<String> = emptyList()
)

class EmbeddedFtpServer {
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private var serverSocket: ServerSocket? = null

    private val activeConnCount = AtomicInteger(0)
    private val sentBytes = AtomicLong(0L)
    private val recvBytes = AtomicLong(0L)
    private val logBuffer = ArrayDeque<String>()

    private val _state = MutableStateFlow(FtpServerRuntimeState())
    val state: StateFlow<FtpServerRuntimeState> = _state.asStateFlow()

    fun start(config: FtpServerConfig) {
        stop()
        val rootDir = File(config.rootPath)
        if (!rootDir.exists() || !rootDir.isDirectory) {
            _state.value = FtpServerRuntimeState(
                isRunning = false,
                error = "Корневая папка не найдена: ${config.rootPath}"
            )
            return
        }

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        sentBytes.set(0L)
        recvBytes.set(0L)
        activeConnCount.set(0)
        synchronized(logBuffer) { logBuffer.clear() }

        acceptJob = newScope.launch {
            try {
                val ss = ServerSocket(config.port)
                serverSocket = ss
                val ip = getBestLocalIpAddress()
                val url = "ftp://$ip:${config.port}"
                addLog("FTP сервер запущен: $url (корень: ${rootDir.absolutePath})")
                updateRuntimeState(isRunning = true, url = url, error = null)

                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    launch {
                        handleClient(client, config, rootDir.canonicalFile)
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    val msg = e.message ?: "Ошибка FTP-сервера"
                    addLog("Ошибка: $msg")
                    updateRuntimeState(isRunning = false, url = "", error = msg)
                }
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
        activeConnCount.set(0)
        addLog("FTP сервер остановлен")
        updateRuntimeState(isRunning = false, url = "", error = null)
    }

    private fun handleClient(socket: Socket, config: FtpServerConfig, rootCanonical: File) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        activeConnCount.incrementAndGet()
        updateRuntimeState()
        addLog("Подключился клиент: $remoteIp")

        var dataServerSocket: ServerSocket? = null
        var activeDataTarget: Pair<String, Int>? = null
        var authenticated = false
        var pendingUser = ""
        var cwdVirtual = "/"
        var renameFrom: File? = null
        var restartOffset = 0L

        try {
            socket.soTimeout = 180_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)

            fun reply(code: Int, msg: String) {
                writer.print("$code $msg\r\n")
                writer.flush()
            }

            fun openDataSocket(): Socket? {
                val pss = dataServerSocket
                if (pss != null) {
                    return try {
                        pss.soTimeout = 20_000
                        pss.accept()
                    } finally {
                        runCatching { pss.close() }
                        dataServerSocket = null
                    }
                }
                val active = activeDataTarget
                if (active != null) {
                    activeDataTarget = null
                    return Socket(active.first, active.second).apply { soTimeout = 20_000 }
                }
                return null
            }

            reply(220, "AyuFiles FTP Server Ready")

            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue

                val spaceIdx = line.indexOf(' ')
                val cmd = (if (spaceIdx > 0) line.substring(0, spaceIdx) else line)
                    .uppercase(Locale.ROOT)
                val arg = if (spaceIdx > 0) line.substring(spaceIdx + 1) else ""

                when (cmd) {
                    "USER" -> {
                        pendingUser = arg.trim()
                        if (config.allowAnonymous && pendingUser.equals("anonymous", ignoreCase = true)) {
                            authenticated = true
                            reply(230, "Anonymous login ok")
                        } else {
                            reply(331, "Password required for $pendingUser")
                        }
                    }
                    "PASS" -> {
                        if (config.allowAnonymous && pendingUser.equals("anonymous", ignoreCase = true)) {
                            authenticated = true
                            reply(230, "Login ok")
                        } else if (pendingUser == config.username && arg == config.password) {
                            authenticated = true
                            addLog("Авторизован $pendingUser ($remoteIp)")
                            reply(230, "User $pendingUser logged in")
                        } else {
                            authenticated = false
                            reply(530, "Login incorrect")
                        }
                    }
                    "QUIT" -> {
                        reply(221, "Goodbye")
                        break
                    }
                    "NOOP" -> reply(200, "OK")
                    "SYST" -> reply(215, "UNIX Type: L8")
                    "FEAT" -> {
                        writer.print(
                            "211-Features:\r\n" +
                                " UTF8\r\n" +
                                " SIZE\r\n" +
                                " MDTM\r\n" +
                                " MLST type*;size*;modify*;perm*;\r\n" +
                                " MLSD\r\n" +
                                " REST STREAM\r\n" +
                                " PASV\r\n" +
                                " EPSV\r\n" +
                                "211 End\r\n"
                        )
                        writer.flush()
                    }
                    "OPTS" -> reply(200, "UTF8 mode enabled")
                    "TYPE" -> reply(200, "Type set to ${arg.ifBlank { "I" }}")
                    "MODE" -> reply(200, "Mode set")
                    "STRU" -> reply(200, "Structure set")
                    else -> {
                        if (!authenticated) {
                            reply(530, "Please login with USER and PASS")
                            continue
                        }
                        when (cmd) {
                            "PWD", "XPWD" -> reply(257, "\"$cwdVirtual\" is current directory")
                            "CWD", "XCWD" -> {
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real != null && real.exists() && real.isDirectory) {
                                    cwdVirtual = targetVirtual
                                    reply(250, "Directory changed to $cwdVirtual")
                                } else {
                                    reply(550, "Failed to change directory")
                                }
                            }
                            "CDUP", "XCUP" -> {
                                cwdVirtual = FormatUtils.parentUnixPath(cwdVirtual)
                                reply(250, "Directory changed to $cwdVirtual")
                            }
                            "PASV" -> {
                                runCatching { dataServerSocket?.close() }
                                val localAddr = socket.localAddress ?: InetAddress.getByName("127.0.0.1")
                                val pss = ServerSocket(0, 1, localAddr)
                                dataServerSocket = pss
                                activeDataTarget = null
                                val ipBytes = localAddr.address
                                val p = pss.localPort
                                val hostTuple = if (ipBytes.size == 4) {
                                    "${ipBytes[0].toInt() and 0xFF},${ipBytes[1].toInt() and 0xFF},${ipBytes[2].toInt() and 0xFF},${ipBytes[3].toInt() and 0xFF}"
                                } else {
                                    "127,0,0,1"
                                }
                                reply(227, "Entering Passive Mode ($hostTuple,${p shr 8},${p and 0xFF})")
                            }
                            "EPSV" -> {
                                runCatching { dataServerSocket?.close() }
                                val localAddr = socket.localAddress ?: InetAddress.getByName("127.0.0.1")
                                val pss = ServerSocket(0, 1, localAddr)
                                dataServerSocket = pss
                                activeDataTarget = null
                                reply(229, "Entering Extended Passive Mode (|||${pss.localPort}|)")
                            }
                            "PORT" -> {
                                val parts = arg.split(',').mapNotNull { it.trim().toIntOrNull() }
                                if (parts.size == 6) {
                                    val host = "${parts[0]}.${parts[1]}.${parts[2]}.${parts[3]}"
                                    val port = (parts[4] shl 8) or parts[5]
                                    activeDataTarget = host to port
                                    runCatching { dataServerSocket?.close() }
                                    dataServerSocket = null
                                    reply(200, "PORT command successful")
                                } else {
                                    reply(501, "Invalid PORT arguments")
                                }
                            }
                            "LIST", "NLST", "MLSD" -> {
                                val cleanArg = arg.trim().let {
                                    if (it.startsWith("-")) "" else it
                                }
                                val targetVirtual = if (cleanArg.isEmpty()) cwdVirtual else resolveVirtualPath(cwdVirtual, cleanArg)
                                val realDir = resolveSafeFile(rootCanonical, targetVirtual)
                                if (realDir == null || !realDir.exists() || !realDir.isDirectory) {
                                    reply(550, "Directory not found")
                                    continue
                                }
                                reply(150, "Opening data connection for directory listing")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    reply(425, "Can't open data connection")
                                    continue
                                }
                                try {
                                    dataSock.use { ds ->
                                        val out = OutputStreamWriter(ds.getOutputStream(), Charsets.UTF_8)
                                        val children = realDir.listFiles()?.sortedWith(
                                            compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }
                                        ).orEmpty()
                                        for (child in children) {
                                            val lineOut = when (cmd) {
                                                "NLST" -> "${child.name}\r\n"
                                                "MLSD" -> formatMlsdEntry(child, config.readOnly) + "\r\n"
                                                else -> formatUnixListEntry(child) + "\r\n"
                                            }
                                            out.write(lineOut)
                                        }
                                        out.flush()
                                    }
                                    reply(226, "Transfer complete")
                                } catch (e: Exception) {
                                    reply(426, "Connection closed: ${e.message}")
                                }
                            }
                            "MLST" -> {
                                val targetVirtual = if (arg.isBlank()) cwdVirtual else resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real == null || !real.exists()) {
                                    reply(550, "File not found")
                                } else {
                                    writer.print("250-Listing $targetVirtual\r\n")
                                    writer.print(" ${formatMlsdEntry(real, config.readOnly)}\r\n")
                                    writer.print("250 End\r\n")
                                    writer.flush()
                                }
                            }
                            "SIZE" -> {
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real != null && real.exists() && real.isFile) {
                                    reply(213, real.length().toString())
                                } else {
                                    reply(550, "Not a regular file")
                                }
                            }
                            "MDTM" -> {
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real != null && real.exists()) {
                                    reply(213, formatUtcMdtm(real.lastModified()))
                                } else {
                                    reply(550, "File not found")
                                }
                            }
                            "REST" -> {
                                restartOffset = arg.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                                reply(350, "Restarting at $restartOffset")
                            }
                            "RETR" -> {
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real == null || !real.exists() || !real.isFile) {
                                    reply(550, "File not found")
                                    continue
                                }
                                reply(150, "Opening binary connection for ${real.name}")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    reply(425, "Can't open data connection")
                                    continue
                                }
                                val offset = restartOffset
                                restartOffset = 0L
                                try {
                                    dataSock.use { ds ->
                                        val out = ds.getOutputStream()
                                        val buf = ByteArray(65536)
                                        if (offset > 0L) {
                                            RandomAccessFile(real, "r").use { raf ->
                                                raf.seek(offset)
                                                while (true) {
                                                    val n = raf.read(buf)
                                                    if (n <= 0) break
                                                    out.write(buf, 0, n)
                                                    sentBytes.addAndGet(n.toLong())
                                                }
                                            }
                                        } else {
                                            FileInputStream(real).use { fis ->
                                                while (true) {
                                                    val n = fis.read(buf)
                                                    if (n <= 0) break
                                                    out.write(buf, 0, n)
                                                    sentBytes.addAndGet(n.toLong())
                                                }
                                            }
                                        }
                                        out.flush()
                                    }
                                    updateRuntimeState()
                                    reply(226, "Transfer complete")
                                } catch (e: Exception) {
                                    reply(426, "Transfer aborted: ${e.message}")
                                }
                            }
                            "STOR", "APPE" -> {
                                if (config.readOnly) {
                                    reply(550, "Server is in read-only mode")
                                    continue
                                }
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real == null || real.isDirectory) {
                                    reply(550, "Invalid path")
                                    continue
                                }
                                real.parentFile?.mkdirs()
                                reply(150, "Ready to receive ${real.name}")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    reply(425, "Can't open data connection")
                                    continue
                                }
                                val append = cmd == "APPE"
                                val offset = restartOffset
                                restartOffset = 0L
                                try {
                                    dataSock.use { ds ->
                                        val input = ds.getInputStream()
                                        val buf = ByteArray(65536)
                                        if (!append && offset > 0L && real.exists()) {
                                            RandomAccessFile(real, "rw").use { raf ->
                                                raf.seek(offset)
                                                while (true) {
                                                    val n = input.read(buf)
                                                    if (n <= 0) break
                                                    raf.write(buf, 0, n)
                                                    recvBytes.addAndGet(n.toLong())
                                                }
                                            }
                                        } else {
                                            FileOutputStream(real, append).use { fos ->
                                                while (true) {
                                                    val n = input.read(buf)
                                                    if (n <= 0) break
                                                    fos.write(buf, 0, n)
                                                    recvBytes.addAndGet(n.toLong())
                                                }
                                            }
                                        }
                                    }
                                    updateRuntimeState()
                                    reply(226, "Transfer complete")
                                } catch (e: Exception) {
                                    reply(426, "Upload failed: ${e.message}")
                                }
                            }
                            "DELE" -> {
                                if (config.readOnly) {
                                    reply(550, "Read-only mode")
                                    continue
                                }
                                val real = resolveSafeFile(rootCanonical, resolveVirtualPath(cwdVirtual, arg))
                                if (real != null && real.exists() && real.isFile && real.delete()) {
                                    reply(250, "File deleted")
                                } else {
                                    reply(550, "Delete failed")
                                }
                            }
                            "MKD", "XMKD" -> {
                                if (config.readOnly) {
                                    reply(550, "Read-only mode")
                                    continue
                                }
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val real = resolveSafeFile(rootCanonical, targetVirtual)
                                if (real != null && !real.exists() && real.mkdirs()) {
                                    reply(257, "\"$targetVirtual\" created")
                                } else {
                                    reply(550, "Create directory failed")
                                }
                            }
                            "RMD", "XRMD" -> {
                                if (config.readOnly) {
                                    reply(550, "Read-only mode")
                                    continue
                                }
                                val real = resolveSafeFile(rootCanonical, resolveVirtualPath(cwdVirtual, arg))
                                if (real != null && real != rootCanonical && real.exists() && real.isDirectory && real.deleteRecursively()) {
                                    reply(250, "Directory removed")
                                } else {
                                    reply(550, "Remove directory failed")
                                }
                            }
                            "RNFR" -> {
                                if (config.readOnly) {
                                    reply(550, "Read-only mode")
                                    continue
                                }
                                val real = resolveSafeFile(rootCanonical, resolveVirtualPath(cwdVirtual, arg))
                                if (real != null && real.exists()) {
                                    renameFrom = real
                                    reply(350, "Ready for RNTO")
                                } else {
                                    reply(550, "Source not found")
                                }
                            }
                            "RNTO" -> {
                                if (config.readOnly) {
                                    reply(550, "Read-only mode")
                                    continue
                                }
                                val src = renameFrom
                                renameFrom = null
                                val dst = resolveSafeFile(rootCanonical, resolveVirtualPath(cwdVirtual, arg))
                                if (src != null && dst != null && src.renameTo(dst)) {
                                    reply(250, "Rename successful")
                                } else {
                                    reply(550, "Rename failed")
                                }
                            }
                            else -> reply(502, "Command $cmd not implemented")
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Client disconnected
        } finally {
            runCatching { dataServerSocket?.close() }
            runCatching { socket.close() }
            activeConnCount.decrementAndGet()
            updateRuntimeState()
            addLog("Отключился клиент: $remoteIp")
        }
    }

    private fun resolveVirtualPath(cwd: String, arg: String): String {
        val clean = arg.trim()
        if (clean.isEmpty()) return cwd
        return if (clean.startsWith("/")) {
            FormatUtils.normalizeUnixPath(clean)
        } else {
            FormatUtils.normalizeUnixPath(FormatUtils.joinUnixPath(cwd, clean))
        }
    }

    private fun resolveSafeFile(rootCanonical: File, virtualPath: String): File? {
        val rel = virtualPath.trimStart('/')
        val candidate = if (rel.isEmpty()) rootCanonical else File(rootCanonical, rel)
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        val rootPath = rootCanonical.path
        val candPath = canonical.path
        return if (candPath == rootPath || candPath.startsWith(rootPath + File.separator)) {
            canonical
        } else null
    }

    private fun formatUnixListEntry(file: File): String {
        val typeChar = if (file.isDirectory) "d" else "-"
        val perms = if (file.isDirectory) "rwxr-xr-x" else "rw-r--r--"
        val size = if (file.isDirectory) 4096L else file.length()
        val sdf = SimpleDateFormat("MMM dd HH:mm", Locale.US)
        val dateStr = sdf.format(Date(file.lastModified()))
        return "$typeChar$perms 1 user group $size $dateStr ${file.name}"
    }

    private fun formatMlsdEntry(file: File, readOnly: Boolean): String {
        val type = if (file.isDirectory) "dir" else "file"
        val sizePart = if (file.isDirectory) "" else "size=${file.length()};"
        val perm = when {
            file.isDirectory && readOnly -> "el"
            file.isDirectory -> "elcmp"
            readOnly -> "r"
            else -> "adfrw"
        }
        val modify = formatUtcMdtm(file.lastModified())
        return "type=$type;$sizePart" + "modify=$modify;perm=$perm; ${file.name}"
    }

    private fun formatUtcMdtm(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(epochMs))
    }

    private fun updateRuntimeState(
        isRunning: Boolean = _state.value.isRunning,
        url: String = _state.value.serverUrl,
        error: String? = _state.value.error
    ) {
        val logsSnapshot = synchronized(logBuffer) { logBuffer.toList() }
        _state.value = FtpServerRuntimeState(
            isRunning = isRunning,
            serverUrl = url,
            activeConnections = activeConnCount.get().coerceAtLeast(0),
            bytesSent = sentBytes.get(),
            bytesReceived = recvBytes.get(),
            error = error,
            logs = logsSnapshot
        )
    }

    private fun addLog(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(logBuffer) {
            logBuffer.addLast("[$time] $message")
            while (logBuffer.size > 40) logBuffer.removeFirst()
        }
        updateRuntimeState()
    }

    companion object {
        fun getBestLocalIpAddress(): String {
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces().toList()
                var fallback: String? = null
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = intf.name.lowercase(Locale.ROOT)
                    for (addr in intf.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("rndis")) {
                                return host
                            }
                            if (fallback == null) fallback = host
                        }
                    }
                }
                if (fallback != null) return fallback
            }
            return "127.0.0.1"
        }
    }
}
