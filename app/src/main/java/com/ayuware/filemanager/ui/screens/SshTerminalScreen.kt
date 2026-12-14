package com.ayuware.filemanager.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TextDecrease
import androidx.compose.material.icons.outlined.TextIncrease
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ayuware.filemanager.data.ssh.SshState
import com.ayuware.filemanager.ui.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SshTerminalScreen(vm: MainViewModel, profileId: String) {
    val session = remember(profileId) { vm.getOrCreateSshSession(profileId) }
    if (session == null) {
        LaunchedEffect(Unit) { vm.navigateBackScreen() }
        return
    }

    val clipboard = LocalClipboardManager.current
    val state by session.state.collectAsState()
    val output by session.output.collectAsState()

    var inputCmd by remember { mutableStateOf("") }
    var fontSizeSp by remember { mutableIntStateOf(12) }
    val history = remember { mutableStateListOf<String>() }
    var historyCursor by remember { mutableIntStateOf(-1) }

    val scrollState = rememberScrollState()

    LaunchedEffect(session) {
        if (state == SshState.DISCONNECTED) {
            session.connect()
        }
    }

    LaunchedEffect(output.length) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    fun submitCommand() {
        val cmd = inputCmd
        if (cmd.isNotBlank()) {
            history.add(cmd)
            if (history.size > 100) history.removeAt(0)
        }
        historyCursor = -1
        session.sendCommand(cmd)
        inputCmd = ""
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { vm.navigateBackScreen() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = {
                    Column {
                        Text(session.profile.name, maxLines = 1)
                        val statusText = when (state) {
                            SshState.DISCONNECTED -> "Отключено"
                            SshState.CONNECTING -> "Подключение..."
                            SshState.CONNECTED -> "${session.profile.username.ifBlank { "root" }}@${session.profile.host}"
                            SshState.ERROR -> "Ошибка подключения"
                        }
                        Text(
                            statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (state) {
                                SshState.CONNECTED -> MaterialTheme.colorScheme.tertiary
                                SshState.ERROR -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(9) }) {
                        Icon(Icons.Outlined.TextDecrease, contentDescription = "Уменьшить шрифт")
                    }
                    IconButton(onClick = { fontSizeSp = (fontSizeSp + 1).coerceAtMost(22) }) {
                        Icon(Icons.Outlined.TextIncrease, contentDescription = "Увеличить шрифт")
                    }
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(output.text))
                        vm.showToast("Вывод скопирован")
                    }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать вывод")
                    }
                    IconButton(onClick = { vm.openRemoteFiles(session.profile) }) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = "SFTP файлы")
                    }
                    IconButton(onClick = { session.clearOutput() }) {
                        Icon(Icons.Outlined.ClearAll, contentDescription = "Очистить")
                    }
                    IconButton(onClick = { session.connect() }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Переподключить")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .background(Color(0xFF0A0D12))
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(10.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = output,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = fontSizeSp.sp,
                            lineHeight = (fontSizeSp + 5).sp,
                            color = Color(0xFFE2E8F0)
                        )
                    )
                }
            }

            // Extra terminal keys & quick commands bar
            Surface(color = Color(0xFF131821), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val keys = listOf(
                        "Tab" to { session.sendControlByte(0x09) },
                        "Ctrl+C" to { session.sendControlByte(0x03) },
                        "Ctrl+D" to { session.sendControlByte(0x04) },
                        "Esc" to { session.sendControlByte(0x1B) },
                        "↑" to {
                            if (history.isNotEmpty()) {
                                val next = if (historyCursor < 0) history.lastIndex else (historyCursor - 1).coerceAtLeast(0)
                                historyCursor = next
                                inputCmd = history[next]
                            }
                        },
                        "↓" to {
                            if (historyCursor >= 0) {
                                if (historyCursor >= history.lastIndex) {
                                    historyCursor = -1
                                    inputCmd = ""
                                } else {
                                    historyCursor++
                                    inputCmd = history[historyCursor]
                                }
                            }
                        },
                        "ls -la" to { session.sendCommand("ls -la") },
                        "df -h" to { session.sendCommand("df -h") },
                        "uname -a" to { session.sendCommand("uname -a") },
                        "/" to { inputCmd += "/" },
                        "-" to { inputCmd += "-" },
                        "|" to { inputCmd += "|" },
                        "~" to { inputCmd += "~" }
                    )
                    keys.forEach { (label, action) ->
                        FilterChip(
                            selected = false,
                            onClick = action,
                            label = {
                                Text(
                                    label,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = Color(0xFFCBD5E1)
                                )
                            }
                        )
                    }
                }
            }

            // Command input bar
            Surface(color = Color(0xFF161C26), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputCmd,
                        onValueChange = { inputCmd = it },
                        placeholder = { Text("Введите команду...", color = Color(0xFF64748B)) },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp,
                            color = Color(0xFFF8FAFC)
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF3B82F6),
                            unfocusedBorderColor = Color(0xFF2D3748)
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitCommand() }),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF2563EB)),
                        contentAlignment = Alignment.Center
                    ) {
                        IconButton(onClick = { submitCommand() }) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Send,
                                contentDescription = "Отправить",
                                tint = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}
