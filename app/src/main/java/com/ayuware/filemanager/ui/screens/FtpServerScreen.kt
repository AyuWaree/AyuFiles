package com.ayuware.filemanager.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ayuware.filemanager.ui.MainViewModel
import com.ayuware.filemanager.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FtpServerScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val config by vm.ftpServerConfig.collectAsState()
    val runtime by vm.ftpServerRuntime.collectAsState()

    var portText by remember(config.port) { mutableStateOf(config.port.toString()) }
    var rootPath by remember(config.rootPath) { mutableStateOf(config.rootPath) }
    var username by remember(config.username) { mutableStateOf(config.username) }
    var password by remember(config.password) { mutableStateOf(config.password) }
    var allowAnonymous by remember(config.allowAnonymous) { mutableStateOf(config.allowAnonymous) }
    var readOnly by remember(config.readOnly) { mutableStateOf(config.readOnly) }

    fun saveCurrentConfig() {
        val portNum = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: 2121
        vm.updateFtpServerConfig(
            config.copy(
                port = portNum,
                rootPath = rootPath.trim().ifBlank { "/storage/emulated/0" },
                username = username.trim().ifBlank { "ayu" },
                password = password,
                allowAnonymous = allowAnonymous,
                readOnly = readOnly
            )
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { vm.navigateBackScreen() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = { Text("Встроенный Wi-Fi FTP-сервер") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = if (runtime.isRunning) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (runtime.isRunning) "Сервер активен" else "Сервер остановлен",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (runtime.isRunning) {
                                Text(
                                    runtime.serverUrl,
                                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Text(
                                    "Откройте доступ к файлам телефона по Wi-Fi для ПК или других устройств",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (runtime.isRunning) {
                            IconButton(onClick = {
                                clipboard.setText(AnnotatedString(runtime.serverUrl))
                                vm.showToast("URL скопирован")
                            }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать URL")
                            }
                        }
                    }

                    runtime.error?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    if (runtime.isRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Клиенты: ${runtime.activeConnections}", style = MaterialTheme.typography.bodySmall)
                            Text("Отдано: ${FormatUtils.formatSize(runtime.bytesSent)}", style = MaterialTheme.typography.bodySmall)
                            Text("Принято: ${FormatUtils.formatSize(runtime.bytesReceived)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    Button(
                        onClick = {
                            if (runtime.isRunning) {
                                vm.stopFtpServer(context)
                            } else {
                                saveCurrentConfig()
                                vm.startFtpServer(context)
                            }
                        },
                        colors = if (runtime.isRunning) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            if (runtime.isRunning) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                            null
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(if (runtime.isRunning) "Остановить сервер" else "Запустить FTP-сервер")
                    }
                }
            }

            Text(
                "Параметры (применяются при запуске)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { c -> c.isDigit() } },
                    label = { Text("Порт (≥1024)") },
                    enabled = !runtime.isRunning,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = rootPath,
                    onValueChange = { rootPath = it },
                    label = { Text("Корневая папка") },
                    enabled = !runtime.isRunning,
                    singleLine = true,
                    modifier = Modifier.weight(2f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Разрешить анонимный вход")
                Switch(
                    checked = allowAnonymous,
                    enabled = !runtime.isRunning,
                    onCheckedChange = { allowAnonymous = it }
                )
            }

            if (!allowAnonymous) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Логин") },
                        enabled = !runtime.isRunning,
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Пароль") },
                        enabled = !runtime.isRunning,
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Только чтение (запретить запись/удаление)")
                Switch(
                    checked = readOnly,
                    enabled = !runtime.isRunning,
                    onCheckedChange = { readOnly = it }
                )
            }

            if (runtime.logs.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    "Журнал сервера",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        runtime.logs.forEach { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
