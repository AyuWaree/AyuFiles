package com.ayuware.filemanager.data.fs

import android.util.Base64
import com.ayuware.filemanager.data.prefs.AppPreferences
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

object AdbKeyManager {
    private val sha1DigestInfoPrefix = byteArrayOf(
        0x30.toByte(), 0x21.toByte(), 0x30.toByte(), 0x09.toByte(),
        0x06.toByte(), 0x05.toByte(), 0x2b.toByte(), 0x0e.toByte(),
        0x03.toByte(), 0x02.toByte(), 0x1a.toByte(), 0x05.toByte(),
        0x00.toByte(), 0x04.toByte(), 0x14.toByte()
    )

    @Synchronized
    fun getOrCreateKeyPair(prefs: AppPreferences): KeyPair {
        val saved = prefs.getAdbKeyPairBase64()
        if (saved != null) {
            runCatching {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(saved.first, Base64.NO_WRAP)))
                val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(saved.second, Base64.NO_WRAP)))
                return KeyPair(pub, priv)
            }
        }
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
        val kp = gen.generateKeyPair()
        prefs.saveAdbKeyPairBase64(
            Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP),
            Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP)
        )
        return kp
    }

    fun signToken(token: ByteArray, privateKey: PrivateKey): ByteArray {
        require(token.size == 20) { "Некорректная длина ADB AUTH токена: ${token.size}" }
        val block = ByteArray(256)
        block[0] = 0x00
        block[1] = 0x01
        val ffLen = 256 - 3 - sha1DigestInfoPrefix.size - token.size
        for (i in 0 until ffLen) {
            block[2 + i] = 0xFF.toByte()
        }
        block[2 + ffLen] = 0x00
        val prefixStart = 3 + ffLen
        System.arraycopy(sha1DigestInfoPrefix, 0, block, prefixStart, sha1DigestInfoPrefix.size)
        System.arraycopy(token, 0, block, prefixStart + sha1DigestInfoPrefix.size, token.size)

        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(block)
    }

    fun formatAdbPublicKeyPayload(rsaPub: RSAPublicKey): ByteArray {
        val modulus = rsaPub.modulus
        val exponent = rsaPub.publicExponent.toInt()
        val bitLen = 2048
        val words = bitLen / 32
        val byteLen = bitLen / 8

        val r32 = BigInteger.ZERO.setBit(32)
        val n0 = modulus.remainder(r32)
        val n0inv = r32.subtract(n0.modInverse(r32)).mod(r32).toInt()

        val r = BigInteger.ZERO.setBit(bitLen)
        val rr = r.pow(2).remainder(modulus)

        val modLe = toLittleEndian(modulus, byteLen)
        val rrLe = toLittleEndian(rr, byteLen)

        val structBuf = ByteBuffer.allocate(4 + 4 + byteLen + byteLen + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(words)
            .putInt(n0inv)
            .put(modLe)
            .put(rrLe)
            .putInt(exponent)
            .array()

        val b64 = Base64.encodeToString(structBuf, Base64.NO_WRAP)
        return "$b64 ayufiles@android\u0000".toByteArray(Charsets.UTF_8)
    }

    private fun toLittleEndian(bigInt: BigInteger, length: Int): ByteArray {
        val be = bigInt.toByteArray()
        val clean = if (be.size > length && be[0] == 0.toByte()) {
            be.copyOfRange(1, be.size)
        } else be
        val padded = ByteArray(length)
        val copyLen = minOf(length, clean.size)
        System.arraycopy(clean, clean.size - copyLen, padded, length - copyLen, copyLen)
        return padded.reversedArray()
    }
}

private class AdbPacket(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val payload: ByteArray
)

private class SingleStreamAdbClient(
    private val profile: RemoteProfile,
    private val keyPair: KeyPair
) : AutoCloseable {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    var maxPayloadSize: Int = 64 * 1024
        private set

    fun connect() {
        val sock = Socket()
        val timeout = profile.connectTimeoutMs.coerceIn(5_000, 60_000)
        sock.connect(InetSocketAddress(profile.host.trim(), profile.port), timeout)
        sock.soTimeout = 45_000
        sock.tcpNoDelay = true
        socket = sock
        input = DataInputStream(sock.getInputStream().buffered())
        output = sock.getOutputStream()

        sendPacket(CMD_CNXN, ADB_VERSION, MAX_DATA, "host::\u0000".toByteArray(Charsets.UTF_8))

        var sentSignature = false
        while (true) {
            val pkt = readPacket()
            when (pkt.command) {
                CMD_CNXN -> {
                    if (pkt.arg1 > 1024) {
                        maxPayloadSize = minOf(pkt.arg1, MAX_DATA)
                    }
                    return
                }
                CMD_AUTH -> {
                    if (pkt.arg0 == AUTH_TOKEN) {
                        if (!sentSignature) {
                            sentSignature = true
                            val sig = AdbKeyManager.signToken(pkt.payload, keyPair.private)
                            sendPacket(CMD_AUTH, AUTH_SIGNATURE, 0, sig)
                        } else {
                            sock.soTimeout = 60_000
                            val pubPayload = AdbKeyManager.formatAdbPublicKeyPayload(keyPair.public as RSAPublicKey)
                            sendPacket(CMD_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                        }
                    } else {
                        throw IOException("Неизвестный запрос авторизации ADB (тип ${pkt.arg0})")
                    }
                }
                else -> throw IOException("Неожиданный ответ ADB при рукопожатии: 0x${pkt.command.toString(16)}")
            }
        }
    }

    private fun openService(service: String): Int? {
        sendPacket(CMD_OPEN, LOCAL_ID, 0, "$service\u0000".toByteArray(Charsets.UTF_8))
        val firstPkt = readPacket()
        return if (firstPkt.command == CMD_OKAY) firstPkt.arg0 else null
    }

    fun openCommandReadStream(shellCommand: String): InputStream {
        // Prefer shell,v2 (binary-clean, explicit stdout/stderr/exit framing)
        val v2Remote = openService("shell,v2:$shellCommand")
        if (v2Remote != null) {
            return createShellV2InputStream(v2Remote)
        }
        val execRemote = openService("exec:$shellCommand")
            ?: run {
                close()
                throw IOException("ADB отклонил открытие потока команды")
            }
        return createRawExecInputStream(execRemote)
    }

    private fun createShellV2InputStream(remoteId: Int): InputStream {
        val rawIncoming = ByteArrayOutputStream()
        val stdoutQueue = ArrayDeque<ByteArray>()
        var stdoutOffset = 0
        val stderrText = StringBuilder()
        var exitCode: Int? = null
        var eof = false

        fun parseIncomingFrames() {
            while (rawIncoming.size() >= 5) {
                val all = rawIncoming.toByteArray()
                val pktId = all[0].toInt() and 0xFF
                val pktLen = ByteBuffer.wrap(all, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (pktLen < 0 || pktLen > 16 * 1024 * 1024) {
                    throw IOException("Некорректный shell_v2 фрейм: $pktLen")
                }
                if (all.size < 5 + pktLen) break

                val body = if (pktLen > 0) all.copyOfRange(5, 5 + pktLen) else ByteArray(0)
                rawIncoming.reset()
                if (all.size > 5 + pktLen) {
                    rawIncoming.write(all, 5 + pktLen, all.size - (5 + pktLen))
                }

                when (pktId) {
                    SHELL_ID_STDOUT -> if (body.isNotEmpty()) stdoutQueue.addLast(body)
                    SHELL_ID_STDERR -> if (body.isNotEmpty()) stderrText.append(String(body, Charsets.UTF_8))
                    SHELL_ID_EXIT -> if (body.isNotEmpty()) exitCode = body[0].toInt() and 0xFF
                }
            }
        }

        return object : InputStream() {
            private fun fillStdout(): Boolean {
                while (stdoutQueue.isEmpty() && !eof) {
                    val pkt = try {
                        readPacket()
                    } catch (_: Exception) {
                        eof = true
                        break
                    }
                    when (pkt.command) {
                        CMD_WRTE -> {
                            sendPacket(CMD_OKAY, LOCAL_ID, remoteId, ByteArray(0))
                            if (pkt.payload.isNotEmpty()) {
                                rawIncoming.write(pkt.payload)
                                parseIncomingFrames()
                            }
                        }
                        CMD_CLSE -> {
                            runCatching { sendPacket(CMD_CLSE, LOCAL_ID, remoteId, ByteArray(0)) }
                            eof = true
                        }
                        CMD_OKAY -> Unit
                    }
                }
                return stdoutQueue.isNotEmpty()
            }

            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n <= 0) -1 else (one[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (!fillStdout()) {
                    if (exitCode != null && exitCode != 0 && stderrText.isNotBlank()) {
                        throw IOException(stderrText.toString().trim())
                    }
                    return -1
                }
                val head = stdoutQueue.first()
                val avail = head.size - stdoutOffset
                val toCopy = minOf(len, avail)
                System.arraycopy(head, stdoutOffset, b, off, toCopy)
                stdoutOffset += toCopy
                if (stdoutOffset >= head.size) {
                    stdoutQueue.removeFirst()
                    stdoutOffset = 0
                }
                return toCopy
            }

            override fun close() {
                eof = true
                this@SingleStreamAdbClient.close()
            }
        }
    }

    private fun createRawExecInputStream(remoteId: Int): InputStream {
        val currentChunks = ArrayDeque<ByteArray>()
        var currentOffset = 0
        var eof = false

        return object : InputStream() {
            private fun fillBuffer(): Boolean {
                while (currentChunks.isEmpty() && !eof) {
                    val pkt = try {
                        readPacket()
                    } catch (_: Exception) {
                        eof = true
                        break
                    }
                    when (pkt.command) {
                        CMD_WRTE -> {
                            sendPacket(CMD_OKAY, LOCAL_ID, remoteId, ByteArray(0))
                            if (pkt.payload.isNotEmpty()) {
                                currentChunks.addLast(pkt.payload)
                            }
                        }
                        CMD_CLSE -> {
                            runCatching { sendPacket(CMD_CLSE, LOCAL_ID, remoteId, ByteArray(0)) }
                            eof = true
                        }
                        CMD_OKAY -> Unit
                    }
                }
                return currentChunks.isNotEmpty()
            }

            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n <= 0) -1 else (one[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (!fillBuffer()) return -1
                val head = currentChunks.first()
                val avail = head.size - currentOffset
                val toCopy = minOf(len, avail)
                System.arraycopy(head, currentOffset, b, off, toCopy)
                currentOffset += toCopy
                if (currentOffset >= head.size) {
                    currentChunks.removeFirst()
                    currentOffset = 0
                }
                return toCopy
            }

            override fun close() {
                eof = true
                this@SingleStreamAdbClient.close()
            }
        }
    }

    fun openCommandWriteStream(shellCommand: String): OutputStream {
        val v2Remote = openService("shell,v2:$shellCommand")
        if (v2Remote != null) {
            return createShellV2OutputStream(v2Remote)
        }
        val execRemote = openService("exec:$shellCommand")
            ?: run {
                close()
                throw IOException("ADB не разрешил поток записи")
            }
        return createRawExecOutputStream(execRemote)
    }

    private fun createShellV2OutputStream(remoteId: Int): OutputStream {
        val dataChunkLimit = (minOf(maxPayloadSize, 32 * 1024) - 5).coerceAtLeast(1024)
        val rawIncoming = ByteArrayOutputStream()
        val stderrText = StringBuilder()
        var exitCode: Int? = null

        fun parseFrames() {
            while (rawIncoming.size() >= 5) {
                val all = rawIncoming.toByteArray()
                val pktId = all[0].toInt() and 0xFF
                val pktLen = ByteBuffer.wrap(all, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (pktLen < 0 || all.size < 5 + pktLen) break
                val body = if (pktLen > 0) all.copyOfRange(5, 5 + pktLen) else ByteArray(0)
                rawIncoming.reset()
                if (all.size > 5 + pktLen) {
                    rawIncoming.write(all, 5 + pktLen, all.size - (5 + pktLen))
                }
                when (pktId) {
                    SHELL_ID_STDERR -> if (body.isNotEmpty()) stderrText.append(String(body, Charsets.UTF_8))
                    SHELL_ID_EXIT -> if (body.isNotEmpty()) exitCode = body[0].toInt() and 0xFF
                }
            }
        }

        fun sendV2Frame(id: Int, payload: ByteArray, offset: Int, len: Int) {
            val frame = ByteArray(5 + len)
            frame[0] = id.toByte()
            ByteBuffer.wrap(frame, 1, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(len)
            if (len > 0) {
                System.arraycopy(payload, offset, frame, 5, len)
            }
            sendPacket(CMD_WRTE, LOCAL_ID, remoteId, frame)
            while (true) {
                val ack = readPacket()
                when (ack.command) {
                    CMD_OKAY -> return
                    CMD_WRTE -> {
                        sendPacket(CMD_OKAY, LOCAL_ID, remoteId, ByteArray(0))
                        if (ack.payload.isNotEmpty()) {
                            rawIncoming.write(ack.payload)
                            parseFrames()
                        }
                    }
                    CMD_CLSE -> throw IOException(
                        stderrText.toString().trim().ifBlank { "Удалённый процесс ADB завершился досрочно" }
                    )
                }
            }
        }

        return object : OutputStream() {
            private var closed = false

            override fun write(b: Int) {
                write(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (closed) throw IOException("Поток ADB закрыт")
                var pos = off
                var rem = len
                while (rem > 0) {
                    val step = minOf(rem, dataChunkLimit)
                    sendV2Frame(SHELL_ID_STDIN, b, pos, step)
                    pos += step
                    rem -= step
                }
            }

            override fun close() {
                if (closed) return
                closed = true
                try {
                    // Send kIdCloseStdin (4) so remote `cat` flushes and exits gracefully
                    runCatching { sendV2Frame(SHELL_ID_CLOSE_STDIN, ByteArray(0), 0, 0) }
                    while (exitCode == null) {
                        val pkt = runCatching { readPacket() }.getOrNull() ?: break
                        when (pkt.command) {
                            CMD_WRTE -> {
                                sendPacket(CMD_OKAY, LOCAL_ID, remoteId, ByteArray(0))
                                if (pkt.payload.isNotEmpty()) {
                                    rawIncoming.write(pkt.payload)
                                    parseFrames()
                                }
                            }
                            CMD_CLSE -> {
                                runCatching { sendPacket(CMD_CLSE, LOCAL_ID, remoteId, ByteArray(0)) }
                                break
                            }
                        }
                    }
                    val code = exitCode
                    if (code != null && code != 0) {
                        throw IOException(stderrText.toString().trim().ifBlank { "Ошибка записи ADB (код $code)" })
                    }
                } finally {
                    this@SingleStreamAdbClient.close()
                }
            }
        }
    }

    private fun createRawExecOutputStream(remoteId: Int): OutputStream {
        val chunkLimit = minOf(maxPayloadSize, 32 * 1024)
        return object : OutputStream() {
            private var closed = false

            override fun write(b: Int) {
                write(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (closed) throw IOException("Поток ADB уже закрыт")
                var pos = off
                var rem = len
                while (rem > 0) {
                    val step = minOf(rem, chunkLimit)
                    val slice = b.copyOfRange(pos, pos + step)
                    sendPacket(CMD_WRTE, LOCAL_ID, remoteId, slice)
                    while (true) {
                        val ack = readPacket()
                        when (ack.command) {
                            CMD_OKAY -> break
                            CMD_WRTE -> sendPacket(CMD_OKAY, LOCAL_ID, remoteId, ByteArray(0))
                            CMD_CLSE -> {
                                closed = true
                                throw IOException("Удалённый процесс ADB завершил приём данных досрочно")
                            }
                        }
                    }
                    pos += step
                    rem -= step
                }
            }

            override fun close() {
                if (closed) return
                closed = true
                try {
                    runCatching { sendPacket(CMD_CLSE, LOCAL_ID, remoteId, ByteArray(0)) }
                } finally {
                    this@SingleStreamAdbClient.close()
                }
            }
        }
    }

    @Synchronized
    private fun sendPacket(command: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        val out = output ?: throw IOException("ADB сокет не открыт")
        var checksum = 0
        for (b in payload) {
            checksum += (b.toInt() and 0xFF)
        }
        val header = ByteBuffer.allocate(24)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(payload.size)
            .putInt(checksum)
            .putInt(command xor -1)
            .array()
        out.write(header)
        if (payload.isNotEmpty()) {
            out.write(payload)
        }
        out.flush()
    }

    private fun readPacket(): AdbPacket {
        val din = input ?: throw IOException("ADB сокет закрыт")
        val headerBytes = ByteArray(24)
        din.readFully(headerBytes)
        val bb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val command = bb.int
        val arg0 = bb.int
        val arg1 = bb.int
        val dataLen = bb.int
        bb.int
        bb.int
        if (dataLen < 0 || dataLen > 4 * 1024 * 1024) {
            throw IOException("Некорректный размер пакета ADB: $dataLen")
        }
        val payload = ByteArray(dataLen)
        if (dataLen > 0) {
            din.readFully(payload)
        }
        return AdbPacket(command, arg0, arg1, payload)
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    companion object {
        private const val LOCAL_ID = 1
        private const val ADB_VERSION = 0x01000000
        private const val MAX_DATA = 256 * 1024

        private const val CMD_CNXN = 0x4e584e43
        private const val CMD_AUTH = 0x48545541
        private const val CMD_OPEN = 0x4e45504f
        private const val CMD_OKAY = 0x59414b4f
        private const val CMD_CLSE = 0x45534c43
        private const val CMD_WRTE = 0x45545257

        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3

        private const val SHELL_ID_STDIN = 0
        private const val SHELL_ID_STDOUT = 1
        private const val SHELL_ID_STDERR = 2
        private const val SHELL_ID_EXIT = 3
        private const val SHELL_ID_CLOSE_STDIN = 4
    }
}

class AdbFileSystem(
    private val profile: RemoteProfile,
    private val prefs: AppPreferences
) : FileSystemBackend {
    override val sourceType: SourceType = SourceType.ADB

    private fun wrapCommand(rawCmd: String): String {
        return if (profile.useRoot) {
            "su -c ${FormatUtils.shellQuote(rawCmd)}"
        } else {
            "sh -c ${FormatUtils.shellQuote(rawCmd)}"
        }
    }

    private fun execCommandText(rawCmd: String): String {
        val keyPair = AdbKeyManager.getOrCreateKeyPair(prefs)
        SingleStreamAdbClient(profile, keyPair).use { client ->
            client.connect()
            client.openCommandReadStream(wrapCommand(rawCmd)).use { stream ->
                return String(stream.readBytes(), Charsets.UTF_8)
            }
        }
    }

    fun close() {
        // Each operation uses a clean ADB TCP stream
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val out = execCommandText("id && uname -sr").trim()
            if (out.isBlank()) {
                throw IOException("Соединение установлено, но ответ пуст (проверьте доступ su / adbd)")
            }
            val mode = if (profile.useRoot) "Root (su)" else "Shell"
            "Подключено по Wi-Fi ADB ($mode): ${out.lines().firstOrNull().orEmpty()}"
        }
    }

    override suspend fun list(path: String): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = FormatUtils.normalizeUnixPath(path)
            val qPath = FormatUtils.shellQuote(normalized)
            val script = """
                if [ ! -d $qPath ]; then
                  echo "__AYU_ERR_NOT_DIR__"
                  exit 1
                fi
                find -H $qPath -mindepth 1 -maxdepth 1 -print0 2>/dev/null | xargs -0 -r stat -c '%F	%s	%Y	%A	%a	%U	%G	%n' 2>/dev/null
            """.trimIndent()
            val output = execCommandText(script)
            val lines = output.lines()
            if (lines.firstOrNull()?.trim() == "__AYU_ERR_NOT_DIR__") {
                throw IOException("Папка недоступна или не существует по Wi-Fi ADB: $normalized")
            }

            val rawItems = mutableListOf<FileItem>()
            val symlinks = mutableListOf<String>()

            for (line in lines) {
                if (line.isBlank()) continue
                val item = parseStatLine(line) ?: continue
                if (item.isSymlink) symlinks.add(item.path)
                rawItems.add(item)
            }

            if (symlinks.isEmpty()) return@runCatching rawItems

            val symMap = mutableMapOf<String, Pair<Boolean, String?>>()
            symlinks.chunked(80).forEach { chunk ->
                val quoted = chunk.joinToString(" ") { FormatUtils.shellQuote(it) }
                val symScript = """
                    for p in $quoted; do
                      t=${'$'}(readlink "${'$'}p" 2>/dev/null)
                      d=0
                      [ -d "${'$'}p" ] && d=1
                      printf "%s\t%s\t%s\n" "${'$'}d" "${'$'}t" "${'$'}p"
                    done
                """.trimIndent()
                for (sLine in execCommandText(symScript).lines()) {
                    val p = sLine.split("\t", limit = 3)
                    if (p.size == 3) {
                        symMap[p[2]] = (p[0] == "1") to p[1].ifEmpty { null }
                    }
                }
            }

            rawItems.map { item ->
                if (!item.isSymlink) item
                else {
                    val info = symMap[item.path]
                    val isDir = info?.first ?: false
                    item.copy(
                        isDirectory = isDir,
                        symlinkTarget = info?.second,
                        size = if (isDir) 0L else item.size
                    )
                }
            }
        }
    }

    private fun parseStatLine(line: String): FileItem? {
        val parts = line.trimEnd('\r').split("\t", limit = 8)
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
            sourceType = SourceType.ADB
        )
    }

    override suspend fun stat(path: String): FileItem? = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = FormatUtils.normalizeUnixPath(path)
            val q = FormatUtils.shellQuote(normalized)
            val out = execCommandText("stat -c '%F\t%s\t%Y\t%A\t%a\t%U\t%G\t%n' $q 2>/dev/null")
            val line = out.lines().firstOrNull { it.isNotBlank() } ?: return@runCatching null
            val item = parseStatLine(line) ?: return@runCatching null
            if (!item.isSymlink) return@runCatching item
            val symOut = execCommandText("t=\$(readlink $q 2>/dev/null); d=0; [ -d $q ] && d=1; printf '%s\t%s\n' \"\$d\" \"\$t\"")
            val sp = symOut.lines().firstOrNull()?.split("\t", limit = 2).orEmpty()
            val isDir = sp.getOrNull(0) == "1"
            item.copy(
                isDirectory = isDir,
                symlinkTarget = sp.getOrNull(1)?.ifEmpty { null },
                size = if (isDir) 0L else item.size
            )
        }.getOrNull()
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
            execCommandText("([ -e $q ] || [ -L $q ]) && echo YES").trim() == "YES"
        }.getOrDefault(false)
    }

    override suspend fun createDirectory(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = FormatUtils.joinUnixPath(parentPath, name)
                val out = execCommandText("mkdir -p ${FormatUtils.shellQuote(target)} && echo __OK__")
                if (!out.contains("__OK__")) throw IOException("Не удалось создать папку: $out")
            }
        }

    override suspend fun createFile(parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = FormatUtils.joinUnixPath(parentPath, name)
                val out = execCommandText("touch ${FormatUtils.shellQuote(target)} && echo __OK__")
                if (!out.contains("__OK__")) throw IOException("Не удалось создать файл: $out")
            }
        }

    override suspend fun createSymlink(linkPath: String, targetPath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val out = execCommandText(
                    "ln -sfn ${FormatUtils.shellQuote(targetPath)} ${FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(linkPath))} && echo __OK__"
                )
                if (!out.contains("__OK__")) throw IOException("Не удалось создать симлинк: $out")
            }
        }

    override suspend fun delete(
        items: List<FileItem>,
        onProgress: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            for (item in items) {
                val norm = FormatUtils.normalizeUnixPath(item.path)
                if (norm == "/") throw IOException("Удаление корня '/' запрещено")
                onProgress(item.name)
                val out = execCommandText("rm -rf ${FormatUtils.shellQuote(norm)} && echo __OK__")
                if (!out.contains("__OK__")) throw IOException("Ошибка удаления ${item.name}: $out")
            }
        }
    }

    override suspend fun rename(item: FileItem, newName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dst = FormatUtils.joinUnixPath(FormatUtils.parentUnixPath(item.path), newName)
                val out = execCommandText(
                    "mv -f ${FormatUtils.shellQuote(item.path)} ${FormatUtils.shellQuote(dst)} && echo __OK__"
                )
                if (!out.contains("__OK__")) throw IOException("Ошибка переименования: $out")
            }
        }

    override suspend fun move(srcPath: String, dstPath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dstNorm = FormatUtils.normalizeUnixPath(dstPath)
                val parent = FormatUtils.parentUnixPath(dstNorm)
                val out = execCommandText(
                    "mkdir -p ${FormatUtils.shellQuote(parent)} && " +
                        "mv -f ${FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(srcPath))} ${FormatUtils.shellQuote(dstNorm)} && echo __OK__"
                )
                if (!out.contains("__OK__")) throw IOException("Ошибка перемещения: $out")
            }
        }

    override suspend fun readBytes(path: String, maxBytes: Long): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                val st = stat(path) ?: throw IOException("Файл не найден: $path")
                if (st.size > maxBytes) {
                    throw IOException(
                        "Файл слишком большой (${FormatUtils.formatSize(st.size)}, лимит ${FormatUtils.formatSize(maxBytes)})"
                    )
                }
                openInputStream(path).getOrThrow().use { stream ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) {
                            throw IOException("Превышен лимит чтения (${FormatUtils.formatSize(maxBytes)})")
                        }
                        bos.write(buf, 0, n)
                    }
                    bos.toByteArray()
                }
            }
        }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                openOutputStream(path, bytes.size.toLong(), append = false).getOrThrow().use { out ->
                    out.write(bytes)
                    out.flush()
                }
            }
        }

    override suspend fun openInputStream(path: String): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                val keyPair = AdbKeyManager.getOrCreateKeyPair(prefs)
                val client = SingleStreamAdbClient(profile, keyPair)
                try {
                    client.connect()
                    val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
                    client.openCommandReadStream(wrapCommand("cat $q"))
                } catch (e: Exception) {
                    client.close()
                    throw e
                }
            }
        }

    override suspend fun openInputStreamAt(path: String, offset: Long): Result<InputStream> =
        withContext(Dispatchers.IO) {
            if (offset <= 0L) return@withContext openInputStream(path)
            runCatching {
                val keyPair = AdbKeyManager.getOrCreateKeyPair(prefs)
                val client = SingleStreamAdbClient(profile, keyPair)
                try {
                    client.connect()
                    val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
                    val startByte = offset + 1L
                    client.openCommandReadStream(wrapCommand("tail -c +$startByte $q"))
                } catch (e: Exception) {
                    client.close()
                    throw e
                }
            }
        }

    override suspend fun openOutputStream(
        path: String,
        sizeHint: Long,
        append: Boolean
    ): Result<OutputStream> = withContext(Dispatchers.IO) {
        runCatching {
            val norm = FormatUtils.normalizeUnixPath(path)
            val parent = FormatUtils.parentUnixPath(norm)
            val qParent = FormatUtils.shellQuote(parent)
            val qPath = FormatUtils.shellQuote(norm)
            val redir = if (append) ">>" else ">"

            val keyPair = AdbKeyManager.getOrCreateKeyPair(prefs)
            val client = SingleStreamAdbClient(profile, keyPair)
            try {
                client.connect()
                client.openCommandWriteStream(wrapCommand("mkdir -p $qParent && cat $redir $qPath"))
            } catch (e: Exception) {
                client.close()
                throw e
            }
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
            val qPath = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
            val recFlag = if (recursive) "-R " else ""
            if (octalMode.isNotBlank()) {
                val out = execCommandText("chmod $recFlag${FormatUtils.shellQuote(octalMode)} $qPath && echo __OK__")
                if (!out.contains("__OK__")) throw IOException("Не удалось выполнить chmod: $out")
            }
            if (!owner.isNullOrBlank()) {
                val ownerArg = if (!group.isNullOrBlank()) "$owner:$group" else owner
                val out = execCommandText("chown $recFlag${FormatUtils.shellQuote(ownerArg)} $qPath && echo __OK__")
                if (!out.contains("__OK__")) throw IOException("Не удалось выполнить chown: $out")
            }
        }
    }

    override suspend fun getStorageStats(path: String): StorageStats? = withContext(Dispatchers.IO) {
        runCatching {
            val q = FormatUtils.shellQuote(FormatUtils.normalizeUnixPath(path))
            val out = execCommandText("df -k $q 2>/dev/null | tail -n 1").trim()
            val cols = out.split(Regex("\\s+"))
            if (cols.size >= 4) {
                val totalKb = cols[1].toLongOrNull() ?: return@runCatching null
                val availKb = cols[3].toLongOrNull() ?: return@runCatching null
                if (totalKb <= 0L) return@runCatching null
                StorageStats(totalKb * 1024L, availKb * 1024L)
            } else null
        }.getOrNull()
    }
}
