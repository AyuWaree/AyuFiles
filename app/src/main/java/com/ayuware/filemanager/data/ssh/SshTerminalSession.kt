package com.ayuware.filemanager.data.ssh

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.ayuware.filemanager.data.fs.SshSessionFactory
import com.ayuware.filemanager.model.RemoteProfile
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.InputStreamReader
import java.io.OutputStream

enum class SshState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

class SshTerminalSession(val profile: RemoteProfile) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var session: Session? = null
    private var channel: ChannelShell? = null
    private var outputStream: OutputStream? = null
    private var readerJob: Job? = null

    private val rawBuffer = StringBuilder()

    private val _state = MutableStateFlow(SshState.DISCONNECTED)
    val state: StateFlow<SshState> = _state.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _output = MutableStateFlow(AnnotatedString(""))
    val output: StateFlow<AnnotatedString> = _output.asStateFlow()

    fun connect() {
        if (_state.value == SshState.CONNECTING || _state.value == SshState.CONNECTED) return
        _state.value = SshState.CONNECTING
        _errorMessage.value = null
        appendSystemLine("Подключение к ${profile.username.ifBlank { "root" }}@${profile.host}:${profile.port}...")

        scope.launch {
            try {
                val s = SshSessionFactory.createSession(profile)
                val ch = s.openChannel("shell") as ChannelShell
                ch.setPty(true)
                ch.setPtyType("xterm-256color")
                ch.setPtySize(100, 40, 0, 0)
                val input = ch.inputStream
                val out = ch.outputStream
                ch.connect(15_000)

                session = s
                channel = ch
                outputStream = out
                _state.value = SshState.CONNECTED

                if (profile.initialPath.isNotBlank() && profile.initialPath != "/") {
                    sendRaw("cd ${escapePath(profile.initialPath)}\n")
                }

                startReading(input)
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "Ошибка подключения SSH"
                _state.value = SshState.ERROR
                appendSystemLine("\u001B[31mОшибка: ${e.message}\u001B[0m")
                disconnectInternal()
            }
        }
    }

    private fun startReading(input: java.io.InputStream) {
        readerJob?.cancel()
        readerJob = scope.launch {
            try {
                val reader = InputStreamReader(input, Charsets.UTF_8)
                val buf = CharArray(4096)
                while (true) {
                    val count = reader.read(buf)
                    if (count <= 0) break
                    val chunk = String(buf, 0, count)
                    synchronized(rawBuffer) {
                        applyTerminalChunk(chunk)
                        _output.value = AnsiParser.parse(rawBuffer.toString())
                    }
                }
            } catch (_: Exception) {
                // Connection closed
            } finally {
                if (_state.value == SshState.CONNECTED) {
                    _state.value = SshState.DISCONNECTED
                    appendSystemLine("\u001B[33m\n[Соединение закрыто]\u001B[0m")
                }
            }
        }
    }

    private fun applyTerminalChunk(chunk: String) {
        // Strip OSC sequences like ESC ] 0 ; title BEL
        val noOsc = chunk
            .replace(Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)"), "")
            .replace("\r\n", "\n")

        var i = 0
        while (i < noOsc.length) {
            val c = noOsc[i]
            if (c == '\u001B' && i + 1 < noOsc.length && noOsc[i + 1] == '[') {
                // Parse CSI sequence
                var end = i + 2
                while (end < noOsc.length && noOsc[end] !in '@'..'~') {
                    end++
                }
                if (end < noOsc.length) {
                    val seq = noOsc.substring(i, end + 1)
                    val finalChar = noOsc[end]
                    when (finalChar) {
                        'm' -> rawBuffer.append(seq) // Keep SGR color codes for parser
                        'J' -> {
                            val param = noOsc.substring(i + 2, end)
                            if (param == "2" || param == "3") {
                                rawBuffer.clear()
                            }
                        }
                        'K' -> {
                            // Erase to end of line (ignore on append-only stream)
                        }
                        else -> {
                            // Strip cursor positioning / bracketed paste sequences
                        }
                    }
                    i = end + 1
                    continue
                }
            }

            when (c) {
                '\b' -> {
                    if (rawBuffer.isNotEmpty() && rawBuffer.last() != '\n') {
                        rawBuffer.deleteCharAt(rawBuffer.length - 1)
                    }
                }
                '\r' -> {
                    // If followed by text (not \n), rewind current line
                    val lastNl = rawBuffer.lastIndexOf('\n')
                    if (lastNl >= 0) {
                        rawBuffer.delete(lastNl + 1, rawBuffer.length)
                    } else {
                        rawBuffer.clear()
                    }
                }
                '\u0007' -> Unit // ignore bell
                else -> rawBuffer.append(c)
            }
            i++
        }

        if (rawBuffer.length > 30_000) {
            val trimAt = rawBuffer.indexOf('\n', rawBuffer.length - 24_000)
            if (trimAt > 0) {
                rawBuffer.delete(0, trimAt + 1)
            }
        }
    }

    fun sendCommand(command: String) {
        sendRaw(command + "\n")
    }

    fun sendRaw(text: String) {
        scope.launch {
            runCatching {
                outputStream?.let { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
    }

    fun sendControlByte(byteValue: Int) {
        scope.launch {
            runCatching {
                outputStream?.let { out ->
                    out.write(byteValue)
                    out.flush()
                }
            }
        }
    }

    fun clearOutput() {
        synchronized(rawBuffer) {
            rawBuffer.clear()
            _output.value = AnnotatedString("")
        }
    }

    private fun appendSystemLine(line: String) {
        synchronized(rawBuffer) {
            if (rawBuffer.isNotEmpty() && rawBuffer.last() != '\n') rawBuffer.append('\n')
            rawBuffer.append(line).append('\n')
            _output.value = AnsiParser.parse(rawBuffer.toString())
        }
    }

    private fun escapePath(path: String): String = "'" + path.replace("'", "'\"'\"'") + "'"

    private fun disconnectInternal() {
        readerJob?.cancel()
        runCatching { outputStream?.close() }
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        outputStream = null
        channel = null
        session = null
    }

    fun close() {
        disconnectInternal()
        _state.value = SshState.DISCONNECTED
        scope.cancel()
    }
}

private object AnsiParser {
    private val sgrRegex = Regex("\u001B\\[([0-9;]*)m")

    private val basicColors = mapOf(
        30 to Color(0xFF475569),
        31 to Color(0xFFF87171),
        32 to Color(0xFF4ADE80),
        33 to Color(0xFFFACC15),
        34 to Color(0xFF60A5FA),
        35 to Color(0xFFC084FC),
        36 to Color(0xFF22D3EE),
        37 to Color(0xFFE2E8F0),
        90 to Color(0xFF94A3B8),
        91 to Color(0xFFFCA5A5),
        92 to Color(0xFF86EFAC),
        93 to Color(0xFFFDE047),
        94 to Color(0xFF93C5FD),
        95 to Color(0xFFD8B4FE),
        96 to Color(0xFF67E8F9),
        97 to Color(0xFFFFFFFF)
    )

    fun parse(input: String): AnnotatedString = buildAnnotatedString {
        var currentColor: Color? = null
        var isBold = false
        var lastIndex = 0

        for (match in sgrRegex.findAll(input)) {
            if (match.range.first > lastIndex) {
                val segment = input.substring(lastIndex, match.range.first)
                appendStyled(segment, currentColor, isBold)
            }
            val codes = match.groupValues[1]
                .split(';')
                .mapNotNull { it.toIntOrNull() }
                .ifEmpty { listOf(0) }

            for (code in codes) {
                when {
                    code == 0 -> {
                        currentColor = null
                        isBold = false
                    }
                    code == 1 -> isBold = true
                    code == 22 -> isBold = false
                    code == 39 -> currentColor = null
                    basicColors.containsKey(code) -> currentColor = basicColors[code]
                }
            }
            lastIndex = match.range.last + 1
        }
        if (lastIndex < input.length) {
            appendStyled(input.substring(lastIndex), currentColor, isBold)
        }
    }

    private fun AnnotatedString.Builder.appendStyled(text: String, color: Color?, bold: Boolean) {
        if (color == null && !bold) {
            append(text)
        } else {
            pushStyle(
                SpanStyle(
                    color = color ?: Color.Unspecified,
                    fontWeight = if (bold) FontWeight.Bold else null
                )
            )
            append(text)
            pop()
        }
    }
}
