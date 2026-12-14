package com.ayuware.filemanager.service

import android.util.Base64
import com.ayuware.filemanager.data.fs.FileSystemBackend
import com.ayuware.filemanager.data.fs.FileSystemRegistry
import com.ayuware.filemanager.model.FileItem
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
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class FtpServerRuntimeState(
    val isRunning: Boolean = false,
    val serverUrl: String = "",
    val httpUrl: String = "",
    val useRoot: Boolean = false,
    val adbLocalOnly: Boolean = false,
    val activeConnections: Int = 0,
    val bytesSent: Long = 0L,
    val bytesReceived: Long = 0L,
    val error: String? = null,
    val logs: List<String> = emptyList()
)

class EmbeddedFtpServer(private val fsRegistry: FileSystemRegistry) {
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private var httpAcceptJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private var httpServerSocket: ServerSocket? = null

    private val activeConnCount = AtomicInteger(0)
    private val sentBytes = AtomicLong(0L)
    private val recvBytes = AtomicLong(0L)
    private val logBuffer = ArrayDeque<String>()

    private val _state = MutableStateFlow(FtpServerRuntimeState())
    val state: StateFlow<FtpServerRuntimeState> = _state.asStateFlow()

    fun start(config: FtpServerConfig) {
        stop()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        sentBytes.set(0L)
        recvBytes.set(0L)
        activeConnCount.set(0)
        synchronized(logBuffer) { logBuffer.clear() }

        acceptJob = newScope.launch {
            try {
                val backend: FileSystemBackend = if (config.useRoot) {
                    fsRegistry.root.ensureRoot().getOrThrow()
                    fsRegistry.root
                } else {
                    fsRegistry.local
                }

                val rootNorm = FormatUtils.normalizeUnixPath(config.rootPath.ifBlank {
                    if (config.useRoot) "/" else "/storage/emulated/0"
                })
                val rootStat = backend.stat(rootNorm)
                if (rootStat == null || !rootStat.isDirectory) {
                    val msg = "Корневая папка недоступна: $rootNorm"
                    addLog("Ошибка: $msg")
                    updateRuntimeState(isRunning = false, url = "", httpUrl = "", error = msg)
                    return@launch
                }

                val bindAddr = if (config.adbLocalOnly) {
                    InetAddress.getByName("127.0.0.1")
                } else null
                val ss = if (bindAddr != null) {
                    ServerSocket(config.port, 50, bindAddr)
                } else {
                    ServerSocket(config.port, 50)
                }
                serverSocket = ss

                val displayIp = if (config.adbLocalOnly) "127.0.0.1" else getBestLocalIpAddress()
                val ftpUrl = "ftp://$displayIp:${config.port}"
                var webUrl = ""

                if (config.enableHttpStream) {
                    runCatching {
                        val hss = if (bindAddr != null) {
                            ServerSocket(config.httpPort, 50, bindAddr)
                        } else {
                            ServerSocket(config.httpPort, 50)
                        }
                        httpServerSocket = hss
                        webUrl = "http://$displayIp:${config.httpPort}"
                        startHttpAcceptLoop(newScope, hss, config, backend, rootNorm)
                    }.onFailure { err ->
                        addLog("HTTP стриминг не запущен (порт ${config.httpPort}): ${err.message}")
                    }
                }

                val modeTag = buildString {
                    append(if (config.useRoot) "ROOT" else "LOCAL")
                    if (config.adbLocalOnly) append(" • ADB 127.0.0.1")
                }
                addLog("FTP запущен [$modeTag]: $ftpUrl (корень: $rootNorm)")
                if (webUrl.isNotEmpty()) {
                    addLog("HTTP Web / Stream запущен: $webUrl")
                }
                updateRuntimeState(
                    isRunning = true,
                    url = ftpUrl,
                    httpUrl = webUrl,
                    useRoot = config.useRoot,
                    adbLocalOnly = config.adbLocalOnly,
                    error = null
                )

                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    launch {
                        handleFtpClient(client, config, backend, rootNorm)
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    val msg = e.message ?: "Ошибка запуска сервера"
                    addLog("Ошибка: $msg")
                    updateRuntimeState(isRunning = false, url = "", httpUrl = "", error = msg)
                }
            }
        }
    }

    fun stop() {
        val wasRunning = _state.value.isRunning
        runCatching { serverSocket?.close() }
        runCatching { httpServerSocket?.close() }
        serverSocket = null
        httpServerSocket = null
        acceptJob?.cancel()
        httpAcceptJob?.cancel()
        acceptJob = null
        httpAcceptJob = null
        scope?.cancel()
        scope = null
        activeConnCount.set(0)
        if (wasRunning) {
            addLog("Сервер остановлен")
        }
        updateRuntimeState(isRunning = false, url = "", httpUrl = "", error = null)
    }

    private suspend fun handleFtpClient(
        socket: Socket,
        config: FtpServerConfig,
        backend: FileSystemBackend,
        rootNorm: String
    ) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        activeConnCount.incrementAndGet()
        updateRuntimeState()
        addLog("FTP клиент: $remoteIp")

        var dataServerSocket: ServerSocket? = null
        var activeDataTarget: Pair<String, Int>? = null
        var authenticated = false
        var pendingUser = ""
        var cwdVirtual = "/"
        var renameFromPath: String? = null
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
                        pss.soTimeout = 25_000
                        pss.accept()
                    } finally {
                        runCatching { pss.close() }
                        dataServerSocket = null
                    }
                }
                val active = activeDataTarget
                if (active != null) {
                    activeDataTarget = null
                    return Socket(active.first, active.second).apply { soTimeout = 25_000 }
                }
                return null
            }

            reply(220, "AyuFiles FTP Server Ready (${if (config.useRoot) "ROOT" else "LOCAL"})")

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
                            addLog("FTP авторизован: $pendingUser ($remoteIp)")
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
                                " MLST type*;size*;modify*;perm*;UNIX.mode*;\r\n" +
                                " MLSD\r\n" +
                                " REST STREAM\r\n" +
                                " PASV\r\n" +
                                " EPSV\r\n" +
                                " SITE CHMOD\r\n" +
                                "211 End\r\n"
                        )
                        writer.flush()
                    }
                    "OPTS" -> reply(200, "UTF8 mode enabled")
                    "TYPE" -> reply(200, "Type set to ${arg.ifBlank { "I" }}")
                    "MODE" -> reply(200, "Mode set")
                    "STRU" -> reply(200, "Structure set")
                    "ABOR" -> {
                        restartOffset = 0L
                        reply(226, "Abort successful")
                    }
                    else -> {
                        if (!authenticated) {
                            reply(530, "Please login with USER and PASS")
                            continue
                        }
                        when (cmd) {
                            "PWD", "XPWD" -> reply(257, "\"$cwdVirtual\" is current directory")
                            "CWD", "XCWD" -> {
                                val targetVirtual = resolveVirtualPath(cwdVirtual, arg)
                                val realPath = resolveSafeBackendPath(rootNorm, targetVirtual)
                                val st = realPath?.let { backend.stat(it) }
                                if (st != null && st.isDirectory) {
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
                                val bindAddr = if (config.adbLocalOnly) {
                                    InetAddress.getByName("127.0.0.1")
                                } else null
                                val pss = if (bindAddr != null) {
                                    ServerSocket(0, 5, bindAddr)
                                } else {
                                    ServerSocket(0, 5)
                                }
                                dataServerSocket = pss
                                activeDataTarget = null
                                val hostTuple = resolvePasvIpv4Tuple(socket, config.adbLocalOnly)
                                val p = pss.localPort
                                reply(227, "Entering Passive Mode ($hostTuple,${p shr 8},${p and 0xFF})")
                            }
                            "EPSV" -> {
                                runCatching { dataServerSocket?.close() }
                                val bindAddr = if (config.adbLocalOnly) {
                                    InetAddress.getByName("127.0.0.1")
                                } else null
                                val pss = if (bindAddr != null) {
                                    ServerSocket(0, 5, bindAddr)
                                } else {
                                    ServerSocket(0, 5)
                                }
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
                                val cleanArg = arg.trim().let { a ->
                                    if (a.startsWith("-")) {
                                        val sp = a.indexOf(' ')
                                        if (sp > 0) a.substring(sp + 1).trim() else ""
                                    } else a
                                }
                                val targetVirtual = if (cleanArg.isEmpty()) cwdVirtual else resolveVirtualPath(cwdVirtual, cleanArg)
                                val realDir = resolveSafeBackendPath(rootNorm, targetVirtual)
                                if (realDir == null) {
                                    reply(550, "Invalid directory")
                                    continue
                                }
                                val listRes = backend.list(realDir)
                                if (listRes.isFailure) {
                                    reply(550, "Directory unavailable: ${listRes.exceptionOrNull()?.message}")
                                    continue
                                }
                                val items = listRes.getOrThrow().sortedWith(
                                    compareBy<FileItem> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) }
                                )
                                reply(150, "Opening data connection for directory listing")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    reply(425, "Can't open data connection")
                                    continue
                                }
                                try {
                                    dataSock.use { ds ->
                                        val out = OutputStreamWriter(ds.getOutputStream(), Charsets.UTF_8)
                                        for (child in items) {
                                            val lineOut = when (cmd) {
                                                "NLST" -> "${child.name}\r\n"
                                                "MLSD" -> formatMlsdItem(child, config.readOnly) + "\r\n"
                                                else -> formatUnixListItem(child) + "\r\n"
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
                                val realPath = resolveSafeBackendPath(rootNorm, targetVirtual)
                                val st = realPath?.let { backend.stat(it) }
                                if (st == null) {
                                    reply(550, "File not found")
                                } else {
                                    writer.print("250-Listing $targetVirtual\r\n")
                                    writer.print(" ${formatMlsdItem(st, config.readOnly)}\r\n")
                                    writer.print("250 End\r\n")
                                    writer.flush()
                                }
                            }
                            "SIZE" -> {
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                val st = realPath?.let { backend.stat(it) }
                                if (st != null && !st.isDirectory) {
                                    reply(213, st.size.toString())
                                } else {
                                    reply(550, "Not a regular file")
                                }
                            }
                            "MDTM" -> {
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                val st = realPath?.let { backend.stat(it) }
                                if (st != null) {
                                    reply(213, formatUtcMdtm(st.lastModified))
                                } else {
                                    reply(550, "File not found")
                                }
                            }
                            "REST" -> {
                                restartOffset = arg.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                                reply(350, "Restarting at $restartOffset")
                            }
                            "RETR" -> {
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                val st = realPath?.let { backend.stat(it) }
                                if (realPath == null || st == null || st.isDirectory) {
                                    reply(550, "File not found")
                                    continue
                                }
                                val offset = restartOffset
                                restartOffset = 0L
                                val inRes = backend.openInputStreamAt(realPath, offset)
                                if (inRes.isFailure) {
                                    reply(550, "Cannot open file: ${inRes.exceptionOrNull()?.message}")
                                    continue
                                }
                                reply(150, "Opening binary connection for ${st.name}")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    runCatching { inRes.getOrNull()?.close() }
                                    reply(425, "Can't open data connection")
                                    continue
                                }
                                try {
                                    inRes.getOrThrow().use { fis ->
                                        dataSock.use { ds ->
                                            val out = ds.getOutputStream()
                                            val buf = ByteArray(65536)
                                            while (true) {
                                                val n = fis.read(buf)
                                                if (n <= 0) break
                                                out.write(buf, 0, n)
                                                sentBytes.addAndGet(n.toLong())
                                            }
                                            out.flush()
                                        }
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
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                if (realPath == null) {
                                    reply(550, "Invalid path")
                                    continue
                                }
                                val existing = backend.stat(realPath)
                                if (existing != null && existing.isDirectory) {
                                    reply(550, "Cannot overwrite directory with file")
                                    continue
                                }
                                val append = cmd == "APPE" || restartOffset > 0L
                                restartOffset = 0L
                                val outRes = backend.openOutputStream(realPath, append = append)
                                if (outRes.isFailure) {
                                    reply(550, "Cannot write file: ${outRes.exceptionOrNull()?.message}")
                                    continue
                                }
                                reply(150, "Ready to receive ${FormatUtils.fileNameFromPath(realPath)}")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    runCatching { outRes.getOrNull()?.close() }
                                    reply(425, "Can't open data connection")
                                    continue
                                }
                                try {
                                    outRes.getOrThrow().use { fos ->
                                        dataSock.use { ds ->
                                            val input = ds.getInputStream()
                                            val buf = ByteArray(65536)
                                            while (true) {
                                                val n = input.read(buf)
                                                if (n <= 0) break
                                                fos.write(buf, 0, n)
                                                recvBytes.addAndGet(n.toLong())
                                            }
                                            fos.flush()
                                        }
                                    }
                                    addLog("Загружен файл: ${FormatUtils.fileNameFromPath(realPath)}")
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
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                val st = realPath?.let { backend.stat(it) }
                                if (st != null && !st.isDirectory && backend.delete(listOf(st)).isSuccess) {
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
                                val realPath = resolveSafeBackendPath(rootNorm, targetVirtual)
                                if (realPath != null &&
                                    backend.createDirectory(
                                        FormatUtils.parentUnixPath(realPath),
                                        FormatUtils.fileNameFromPath(realPath)
                                    ).isSuccess
                                ) {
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
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                val st = realPath?.let { backend.stat(it) }
                                if (realPath != null && realPath != rootNorm && st != null && st.isDirectory &&
                                    backend.delete(listOf(st)).isSuccess
                                ) {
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
                                val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                if (realPath != null && realPath != rootNorm && backend.exists(realPath)) {
                                    renameFromPath = realPath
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
                                val src = renameFromPath
                                renameFromPath = null
                                val dst = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, arg))
                                if (src != null && dst != null && backend.move(src, dst).isSuccess) {
                                    reply(250, "Rename successful")
                                } else {
                                    reply(550, "Rename failed")
                                }
                            }
                            "SITE" -> {
                                if (config.readOnly) {
                                    reply(550, "Read-only mode")
                                    continue
                                }
                                val tokens = arg.trim().split(Regex("\\s+"), limit = 3)
                                if (tokens.size == 3 && tokens[0].equals("CHMOD", ignoreCase = true)) {
                                    val mode = tokens[1]
                                    val realPath = resolveSafeBackendPath(rootNorm, resolveVirtualPath(cwdVirtual, tokens[2]))
                                    if (realPath != null && backend.setPermissions(realPath, mode).isSuccess) {
                                        reply(200, "SITE CHMOD command ok")
                                    } else {
                                        reply(550, "CHMOD failed")
                                    }
                                } else {
                                    reply(502, "Unsupported SITE command")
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
            addLog("FTP отключился: $remoteIp")
        }
    }

    private fun startHttpAcceptLoop(
        scope: CoroutineScope,
        hss: ServerSocket,
        config: FtpServerConfig,
        backend: FileSystemBackend,
        rootNorm: String
    ) {
        httpAcceptJob = scope.launch {
            while (isActive && !hss.isClosed) {
                val sock = try {
                    hss.accept()
                } catch (_: Exception) {
                    break
                }
                launch {
                    handleHttpClient(sock, config, backend, rootNorm)
                }
            }
        }
    }

    private suspend fun handleHttpClient(
        socket: Socket,
        config: FtpServerConfig,
        backend: FileSystemBackend,
        rootNorm: String
    ) {
        activeConnCount.incrementAndGet()
        updateRuntimeState()
        try {
            socket.soTimeout = 60_000
            val rawIn = BufferedInputStream(socket.getInputStream(), 32768)
            val rawOut = socket.getOutputStream()

            val headerBlock = readHttpHeaderBlock(rawIn) ?: return
            val headerLines = headerBlock.split("\r\n")
            val requestLine = headerLines.firstOrNull()?.trim().orEmpty()
            val reqParts = requestLine.split(' ')
            if (reqParts.size < 2) return
            val method = reqParts[0].uppercase(Locale.ROOT)
            val fullTarget = reqParts[1]

            val headers = mutableMapOf<String, String>()
            for (i in 1 until headerLines.size) {
                val l = headerLines[i]
                val colon = l.indexOf(':')
                if (colon > 0) {
                    headers[l.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        l.substring(colon + 1).trim()
                }
            }

            // HTTP Basic Auth check when anonymous access is disabled
            if (!config.allowAnonymous) {
                val authHeader = headers["authorization"].orEmpty()
                val ok = if (authHeader.startsWith("Basic ", ignoreCase = true)) {
                    val decoded = runCatching {
                        String(Base64.decode(authHeader.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrDefault("")
                    decoded == "${config.username}:${config.password}"
                } else false

                if (!ok) {
                    sendHttpSimple(
                        rawOut,
                        status = "401 Unauthorized",
                        contentType = "text/plain; charset=utf-8",
                        extraHeaders = listOf("WWW-Authenticate: Basic realm=\"AyuFiles Stream Server\""),
                        body = "Требуется авторизация AyuFiles".toByteArray(Charsets.UTF_8)
                    )
                    return
                }
            }

            val qIdx = fullTarget.indexOf('?')
            val routePath = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val queryStr = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""
            val queryParams = parseQueryParams(queryStr)
            val virtualPath = FormatUtils.normalizeUnixPath(queryParams["path"] ?: "/")
            val realPath = resolveSafeBackendPath(rootNorm, virtualPath)

            if (realPath == null) {
                sendHttpSimple(rawOut, "403 Forbidden", "text/plain; charset=utf-8", body = "Доступ запрещён".toByteArray())
                return
            }

            when {
                method == "POST" && routePath == "/upload" -> {
                    if (config.readOnly) {
                        sendHttpSimple(rawOut, "403 Forbidden", "text/plain; charset=utf-8", body = "Режим только чтение".toByteArray())
                        return
                    }
                    val fileName = FormatUtils.fileNameFromPath(queryParams["name"] ?: "upload_${System.currentTimeMillis()}.bin")
                    val contentLen = headers["content-length"]?.toLongOrNull() ?: 0L
                    val destReal = resolveSafeBackendPath(rootNorm, FormatUtils.joinUnixPath(virtualPath, fileName))
                    if (destReal == null || contentLen < 0L) {
                        sendHttpSimple(rawOut, "400 Bad Request", "text/plain; charset=utf-8", body = "Некорректный запрос".toByteArray())
                        return
                    }
                    backend.openOutputStream(destReal, contentLen).getOrThrow().use { fos ->
                        val buf = ByteArray(65536)
                        var rem = contentLen
                        while (rem > 0L) {
                            val step = minOf(rem, buf.size.toLong()).toInt()
                            val n = rawIn.read(buf, 0, step)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            rem -= n
                            recvBytes.addAndGet(n.toLong())
                        }
                        fos.flush()
                    }
                    addLog("HTTP загружен: $fileName")
                    updateRuntimeState()
                    sendHttpSimple(rawOut, "200 OK", "text/plain; charset=utf-8", body = "OK".toByteArray())
                }

                (method == "GET" || method == "HEAD") && (routePath == "/stream" || routePath == "/download") -> {
                    val st = backend.stat(realPath)
                    if (st == null || st.isDirectory) {
                        sendHttpSimple(rawOut, "404 Not Found", "text/plain; charset=utf-8", body = "Файл не найден".toByteArray())
                        return
                    }
                    streamHttpFileWithRange(
                        rawOut = rawOut,
                        backend = backend,
                        realPath = realPath,
                        item = st,
                        rangeHeader = headers["range"],
                        asAttachment = routePath == "/download",
                        headOnly = method == "HEAD"
                    )
                }

                else -> {
                    // Directory explorer HTML UI
                    val listRes = backend.list(realPath)
                    if (listRes.isFailure) {
                        sendHttpSimple(
                            rawOut,
                            "500 Internal Server Error",
                            "text/plain; charset=utf-8",
                            body = (listRes.exceptionOrNull()?.message ?: "Ошибка чтения каталога").toByteArray(Charsets.UTF_8)
                        )
                        return
                    }
                    val html = renderWebExplorerHtml(
                        virtualPath = virtualPath,
                        realRoot = rootNorm,
                        useRoot = config.useRoot,
                        readOnly = config.readOnly,
                        items = listRes.getOrThrow()
                    )
                    val htmlBytes = html.toByteArray(Charsets.UTF_8)
                    sentBytes.addAndGet(htmlBytes.size.toLong())
                    updateRuntimeState()
                    sendHttpSimple(rawOut, "200 OK", "text/html; charset=utf-8", body = htmlBytes)
                }
            }
        } catch (_: Exception) {
            // Connection closed by browser/player
        } finally {
            runCatching { socket.close() }
            activeConnCount.decrementAndGet()
            updateRuntimeState()
        }
    }

    private suspend fun streamHttpFileWithRange(
        rawOut: OutputStream,
        backend: FileSystemBackend,
        realPath: String,
        item: FileItem,
        rangeHeader: String?,
        asAttachment: Boolean,
        headOnly: Boolean
    ) {
        val totalSize = item.size.coerceAtLeast(0L)
        var start = 0L
        var end = (totalSize - 1L).coerceAtLeast(0L)
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=") && totalSize > 0L) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startPart = spec.substring(0, dash).trim()
                val endPart = spec.substring(dash + 1).trim()
                if (startPart.isEmpty() && endPart.isNotEmpty()) {
                    val suffixLen = endPart.toLongOrNull() ?: 0L
                    start = (totalSize - suffixLen).coerceIn(0L, totalSize - 1L)
                    end = totalSize - 1L
                    isPartial = true
                } else if (startPart.isNotEmpty()) {
                    start = (startPart.toLongOrNull() ?: 0L).coerceIn(0L, totalSize - 1L)
                    end = if (endPart.isNotEmpty()) {
                        (endPart.toLongOrNull() ?: (totalSize - 1L)).coerceIn(start, totalSize - 1L)
                    } else {
                        totalSize - 1L
                    }
                    isPartial = true
                }
            }
        }

        val contentLength = if (totalSize == 0L) 0L else (end - start + 1L)
        val mime = FormatUtils.guessMimeType(item.name)
        val encodedName = URLEncoder.encode(item.name, "UTF-8").replace("+", "%20")
        val disposition = if (asAttachment) {
            "attachment; filename*=UTF-8''$encodedName"
        } else {
            "inline; filename*=UTF-8''$encodedName"
        }

        val status = if (isPartial) "206 Partial Content" else "200 OK"
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status\r\n")
        sb.append("Content-Type: $mime\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Content-Disposition: $disposition\r\n")
        if (totalSize > 0L || !isPartial) {
            sb.append("Content-Length: $contentLength\r\n")
        }
        if (isPartial) {
            sb.append("Content-Range: bytes $start-$end/$totalSize\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        rawOut.write(sb.toString().toByteArray(Charsets.UTF_8))
        rawOut.flush()

        if (headOnly) return

        // For procfs/sysfs root pseudo-files where stat size is 0, stream until EOF when not partial
        backend.openInputStreamAt(realPath, start).getOrThrow().use { input ->
            val buf = ByteArray(65536)
            if (totalSize == 0L && !isPartial) {
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    rawOut.write(buf, 0, n)
                    sentBytes.addAndGet(n.toLong())
                }
            } else {
                var rem = contentLength
                while (rem > 0L) {
                    val step = minOf(rem, buf.size.toLong()).toInt()
                    val n = input.read(buf, 0, step)
                    if (n <= 0) break
                    rawOut.write(buf, 0, n)
                    rem -= n
                    sentBytes.addAndGet(n.toLong())
                }
            }
            rawOut.flush()
        }
        updateRuntimeState()
    }

    private fun renderWebExplorerHtml(
        virtualPath: String,
        realRoot: String,
        useRoot: Boolean,
        readOnly: Boolean,
        items: List<FileItem>
    ): String {
        val sorted = items.sortedWith(
            compareBy<FileItem> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
        val badge = if (useRoot) "ROOT STREAM ($realRoot)" else "LOCAL ($realRoot)"
        val parentPath = FormatUtils.parentUnixPath(virtualPath)
        val encVirtual = urlEnc(virtualPath)

        val rowsHtml = buildString {
            if (virtualPath != "/") {
                append(
                    "<tr><td><a class='dir' href='/?path=${urlEnc(parentPath)}'>📁 .. (Наверх)</a></td>" +
                        "<td>—</td><td>—</td><td></td></tr>"
                )
            }
            for (item in sorted) {
                val childVirtual = FormatUtils.joinUnixPath(virtualPath, item.name)
                val encChild = urlEnc(childVirtual)
                val safeName = htmlEsc(item.name) + (if (item.isSymlink) " →" else "")
                val permsInfo = htmlEsc(
                    listOfNotNull(item.permissions, item.owner?.let { "$it:${item.group ?: ""}" })
                        .joinToString(" ")
                )
                if (item.isDirectory) {
                    append(
                        "<tr><td><a class='dir' href='/?path=$encChild'>📁 $safeName</a></td>" +
                            "<td>Папка</td><td class='mono'>$permsInfo</td><td></td></tr>"
                    )
                } else {
                    append(
                        "<tr><td><a href='/stream?path=$encChild' target='_blank'>📄 $safeName</a></td>" +
                            "<td>${FormatUtils.formatSize(item.size)}</td>" +
                            "<td class='mono'>$permsInfo</td>" +
                            "<td><a class='btn' href='/stream?path=$encChild' target='_blank'>Стрим</a> " +
                            "<a class='btn' href='/download?path=$encChild'>Скачать</a></td></tr>"
                    )
                }
            }
        }

        val uploadBlock = if (!readOnly) {
            """
            <div class="upload-bar">
              <input type="file" id="f" multiple />
              <button onclick="uploadFiles()">Загрузить в эту папку</button>
              <span id="st"></span>
            </div>
            <script>
            async function uploadFiles() {
              const inp = document.getElementById('f');
              const st = document.getElementById('st');
              if (!inp.files.length) return;
              for (let i = 0; i < inp.files.length; i++) {
                const file = inp.files[i];
                st.textContent = 'Загрузка ' + file.name + ' (' + (i+1) + '/' + inp.files.length + ')...';
                await fetch('/upload?path=$encVirtual&name=' + encodeURIComponent(file.name), {
                  method: 'POST',
                  body: file
                });
              }
              location.reload();
            }
            </script>
            """.trimIndent()
        } else ""

        return """
            <!DOCTYPE html>
            <html lang="ru"><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1"/>
            <title>AyuFiles • ${htmlEsc(virtualPath)}</title>
            <style>
              body{background:#0e1117;color:#e6edf3;font-family:system-ui,-apple-system,sans-serif;margin:0;padding:20px}
              .top{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:10px;margin-bottom:16px}
              .badge{background:#1f2937;color:#5b9bff;padding:4px 10px;border-radius:6px;font-size:12px;font-family:monospace}
              .path{font-family:monospace;font-size:16px;color:#93c5fd}
              table{width:100%;border-collapse:collapse;background:#131720;border-radius:10px;overflow:hidden}
              th,td{text-align:left;padding:10px 14px;border-bottom:1px solid #232a38;font-size:14px}
              th{color:#94a3b8;font-weight:600;background:#171c28}
              a{color:#e6edf3;text-decoration:none}
              a:hover{color:#5b9bff}
              a.dir{color:#e5a93c;font-weight:500}
              .mono{font-family:monospace;font-size:12px;color:#94a3b8}
              .btn{background:#1e293b;color:#93c5fd;padding:4px 8px;border-radius:5px;font-size:12px;margin-right:4px}
              .upload-bar{margin-bottom:14px;padding:12px;background:#151923;border-radius:8px;display:flex;gap:10px;align-items:center;flex-wrap:wrap}
              button{background:#2563eb;color:#fff;border:none;padding:7px 14px;border-radius:6px;cursor:pointer}
            </style></head><body>
            <div class="top">
              <div><strong>AyuFiles Web Streamer</strong> <span class="path">${htmlEsc(virtualPath)}</span></div>
              <span class="badge">${htmlEsc(badge)}</span>
            </div>
            $uploadBlock
            <table>
              <thead><tr><th>Имя</th><th>Размер</th><th>Права</th><th>Действия</th></tr></thead>
              <tbody>$rowsHtml</tbody>
            </table>
            </body></html>
        """.trimIndent()
    }

    private fun readHttpHeaderBlock(input: InputStream): String? {
        val bos = ByteArrayOutputStream()
        var state = 0
        while (bos.size() < 32768) {
            val b = input.read()
            if (b < 0) return if (bos.size() > 0) String(bos.toByteArray(), Charsets.UTF_8) else null
            bos.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return String(bos.toByteArray(), Charsets.UTF_8)
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return String(bos.toByteArray(), Charsets.UTF_8)
    }

    private fun sendHttpSimple(
        rawOut: OutputStream,
        status: String,
        contentType: String,
        extraHeaders: List<String> = emptyList(),
        body: ByteArray
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status\r\n")
        sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        for (h in extraHeaders) sb.append("$h\r\n")
        sb.append("Connection: close\r\n\r\n")
        rawOut.write(sb.toString().toByteArray(Charsets.UTF_8))
        rawOut.write(body)
        rawOut.flush()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) null
            else {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                k to v
            }
        }.toMap()
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun htmlEsc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun resolvePasvIpv4Tuple(controlSocket: Socket, adbLocalOnly: Boolean): String {
        if (adbLocalOnly) return "127,0,0,1"
        val localAddr = controlSocket.localAddress
        val bytes = localAddr?.address
        if (bytes != null) {
            if (bytes.size == 4 && !(bytes[0].toInt() == 0)) {
                return "${bytes[0].toInt() and 0xFF},${bytes[1].toInt() and 0xFF},${bytes[2].toInt() and 0xFF},${bytes[3].toInt() and 0xFF}"
            }
            // IPv4-mapped IPv6 address ::ffff:a.b.c.d on Android dual-stack sockets
            if (bytes.size == 16 &&
                bytes[10] == 0xFF.toByte() &&
                bytes[11] == 0xFF.toByte()
            ) {
                return "${bytes[12].toInt() and 0xFF},${bytes[13].toInt() and 0xFF},${bytes[14].toInt() and 0xFF},${bytes[15].toInt() and 0xFF}"
            }
        }
        return getBestLocalIpAddress().replace('.', ',')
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

    private fun resolveSafeBackendPath(rootNorm: String, virtualPath: String): String? {
        val cleanVirtual = FormatUtils.normalizeUnixPath(virtualPath)
        val joined = FormatUtils.joinUnixPath(rootNorm, cleanVirtual.trimStart('/'))
        return if (FormatUtils.isPathInsideRoot(rootNorm, joined)) joined else null
    }

    private fun formatUnixListItem(item: FileItem): String {
        val typeChar = when {
            item.isSymlink -> "l"
            item.isDirectory -> "d"
            else -> "-"
        }
        val rawPerms = item.permissions?.takeLast(9)?.takeIf { it.length == 9 }
            ?: if (item.isDirectory) "rwxr-xr-x" else "rw-r--r--"
        val size = if (item.isDirectory) 4096L else item.size
        val sdf = SimpleDateFormat("MMM dd HH:mm", Locale.US)
        val ts = if (item.lastModified > 0L) item.lastModified else System.currentTimeMillis()
        val dateStr = sdf.format(Date(ts))
        val owner = item.owner?.ifBlank { "root" } ?: "user"
        val group = item.group?.ifBlank { "root" } ?: "group"
        return "$typeChar$rawPerms 1 $owner $group $size $dateStr ${item.name}"
    }

    private fun formatMlsdItem(item: FileItem, readOnly: Boolean): String {
        val type = if (item.isDirectory) "dir" else "file"
        val sizePart = if (item.isDirectory) "" else "size=${item.size};"
        val perm = when {
            item.isDirectory && readOnly -> "el"
            item.isDirectory -> "elcmp"
            readOnly -> "r"
            else -> "adfrw"
        }
        val modePart = item.octalPermissions?.let { "UNIX.mode=0$it;" }.orEmpty()
        val ts = if (item.lastModified > 0L) item.lastModified else System.currentTimeMillis()
        val modify = formatUtcMdtm(ts)
        return "type=$type;$sizePart" + "modify=$modify;perm=$perm;$modePart ${item.name}"
    }

    private fun formatUtcMdtm(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(if (epochMs > 0L) epochMs else System.currentTimeMillis()))
    }

    private fun updateRuntimeState(
        isRunning: Boolean = _state.value.isRunning,
        url: String = _state.value.serverUrl,
        httpUrl: String = _state.value.httpUrl,
        useRoot: Boolean = _state.value.useRoot,
        adbLocalOnly: Boolean = _state.value.adbLocalOnly,
        error: String? = _state.value.error
    ) {
        val logsSnapshot = synchronized(logBuffer) { logBuffer.toList() }
        _state.value = FtpServerRuntimeState(
            isRunning = isRunning,
            serverUrl = url,
            httpUrl = httpUrl,
            useRoot = useRoot,
            adbLocalOnly = adbLocalOnly,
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
            while (logBuffer.size > 60) logBuffer.removeFirst()
        }
        updateRuntimeState()
    }

    companion object {
        fun getBestLocalIpAddress(): String {
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                var fallback: String? = null
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = intf.name.lowercase(Locale.ROOT)
                    for (addr in intf.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("rndis") || name.startsWith("eth")) {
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
