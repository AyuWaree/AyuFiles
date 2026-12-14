package com.ayuware.filemanager.ui.screens

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
    val rootGranted by vm.rootGranted.collectAsState()
    val adbStatus by vm.wirelessAdbStatus.collectAsState()

    var portText by remember(config.port) { mutableStateOf(config.port.toString()) }
    var httpPortText by remember(config.httpPort) { mutableStateOf(config.httpPort.toString()) }
    var rootPath by remember(config.rootPath) { mutableStateOf(config.rootPath) }
    var username by remember(config.username) { mutableStateOf(config.username) }
    var password by remember(config.password) { mutableStateOf(config.password) }
    var allowAnonymous by remember(config.allowAnonymous) { mutableStateOf(config.allowAnonymous) }
    var readOnly by remember(config.readOnly) { mutableStateOf(config.readOnly) }
    var useRoot by remember(config.useRoot) { mutableStateOf(config.useRoot) }
    var adbLocalOnly by remember(config.adbLocalOnly) { mutableStateOf(config.adbLocalOnly) }
    var enableHttpStream by remember(config.enableHttpStream) { mutableStateOf(config.enableHttpStream) }
    var adbTcpPortText by remember(adbStatus.port) { mutableStateOf(adbStatus.port.toString()) }

    LaunchedEffect(Unit) {
        vm.refreshWirelessAdbStatus()
    }

    fun saveCurrentConfig() {
        val portNum = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: 2121
        val httpPortNum = httpPortText.toIntOrNull()?.coerceIn(1024, 65535) ?: 8080
        vm.updateFtpServerConfig(
            config.copy(
                port = portNum,
                httpPort = httpPortNum,
                rootPath = rootPath.trim().ifBlank { if (useRoot) "/" else "/storage/emulated/0" },
                username = username.trim().ifBlank { "ayu" },
                password = password,
                allowAnonymous = allowAnonymous,
                readOnly = readOnly,
                useRoot = useRoot,
                adbLocalOnly = adbLocalOnly,
                enableHttpStream = enableHttpStream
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
                title = { Text("Стриминг: Wi-Fi / ADB / Root") }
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
            // Runtime Status Card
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
                                if (runtime.isRunning) {
                                    "Сервер активен" + if (runtime.useRoot) " (ROOT)" else ""
                                } else {
                                    "Сервер остановлен"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (runtime.isRunning) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        runtime.serverUrl,
                                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = {
                                        clipboard.setText(AnnotatedString(runtime.serverUrl))
                                        vm.showToast("FTP URL скопирован")
                                    }) {
                                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать FTP URL")
                                    }
                                }
                                if (runtime.httpUrl.isNotBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            runtime.httpUrl,
                                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(onClick = {
                                            clipboard.setText(AnnotatedString(runtime.httpUrl))
                                            vm.showToast("HTTP Stream URL скопирован")
                                        }) {
                                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать HTTP URL")
                                        }
                                    }
                                }
                            } else {
                                Text(
                                    "Стримьте локальные и Root-папки (/, /data, /system) по Wi-Fi или ADB-туннелю через FTP и HTTP Range.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (runtime.isRunning && runtime.adbLocalOnly) {
                        val ftpFwd = "adb forward tcp:${config.port} tcp:${config.port}"
                        val httpFwd = if (config.enableHttpStream) " && adb forward tcp:${config.httpPort} tcp:${config.httpPort}" else ""
                        val fullCmd = "$ftpFwd$httpFwd"
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Команда на ПК (USB / Wi-Fi ADB):", style = MaterialTheme.typography.labelSmall)
                                    Text(
                                        fullCmd,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                                    )
                                }
                                IconButton(onClick = {
                                    clipboard.setText(AnnotatedString(fullCmd))
                                    vm.showToast("Команда adb forward скопирована")
                                }) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать")
                                }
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
                        Text(if (runtime.isRunning) "Остановить сервер" else "Запустить стриминг-сервер")
                    }
                }
            }

            // Wireless ADB (adbd over TCP) control card
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Wi-Fi ADB демон на этом устройстве (Root)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                if (adbStatus.isEnabled) {
                                    "Активен: adb connect ${adbStatus.localIp}:${adbStatus.port}"
                                } else if (!rootGranted) {
                                    "Требуется Root для включения adbd по TCP"
                                } else {
                                    "Отключён (TCP порт не слушается)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (adbStatus.isEnabled) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { vm.refreshWirelessAdbStatus() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Обновить статус ADB")
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = adbTcpPortText,
                            onValueChange = { adbTcpPortText = it.filter { c -> c.isDigit() } },
                            label = { Text("ADB порт") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                val p = adbTcpPortText.toIntOrNull() ?: 5555
                                vm.setWirelessAdbEnabled(!adbStatus.isEnabled, p)
                            },
                            modifier = Modifier.weight(1.4f)
                        ) {
                            Text(if (adbStatus.isEnabled) "Выключить Wi-Fi ADB" else "Включить Wi-Fi ADB")
                        }
                        if (adbStatus.isEnabled) {
                            IconButton(onClick = {
                                clipboard.setText(AnnotatedString("adb connect ${adbStatus.localIp}:${adbStatus.port}"))
                                vm.showToast("Команда adb connect скопирована")
                            }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать adb connect")
                            }
                        }
                    }
                }
            }

            Text(
                "Параметры сервера (применяются при запуске)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Root-стриминг системных каталогов")
                    Text(
                        "Позволяет стримить /data, /system, /vendor и любые root-файлы",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = useRoot,
                    enabled = !runtime.isRunning,
                    onCheckedChange = { checked ->
                        useRoot = checked
                        if (checked && rootPath == "/storage/emulated/0") {
                            rootPath = "/"
                        } else if (!checked && rootPath == "/") {
                            rootPath = "/storage/emulated/0"
                        }
                    }
                )
            }

            // Quick root path presets
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val presets = listOf(
                    "/" to true,
                    "/data" to true,
                    "/system" to true,
                    "/data/local/tmp" to true,
                    "/storage/emulated/0" to false
                )
                presets.forEach { (p, needsRoot) ->
                    FilterChip(
                        selected = rootPath == p,
                        enabled = !runtime.isRunning,
                        onClick = {
                            rootPath = p
                            if (needsRoot) useRoot = true
                        },
                        label = { Text(p, fontFamily = FontFamily.Monospace) }
                    )
                }
            }

            OutlinedTextField(
                value = rootPath,
                onValueChange = { rootPath = it },
                label = { Text("Корневая папка стриминга") },
                enabled = !runtime.isRunning,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Только localhost (ADB forward туннель)")
                    Text(
                        "Слушать только 127.0.0.1 вместо Wi-Fi (безопасный туннель через ADB)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = adbLocalOnly,
                    enabled = !runtime.isRunning,
                    onCheckedChange = { adbLocalOnly = it }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("HTTP Web-проводник и медиа-стриминг")
                    Text(
                        "Браузер + Range-стриминг видео/аудио и загрузка файлов в один клик",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enableHttpStream,
                    enabled = !runtime.isRunning,
                    onCheckedChange = { enableHttpStream = it }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { c -> c.isDigit() } },
                    label = { Text("FTP порт") },
                    enabled = !runtime.isRunning,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                if (enableHttpStream) {
                    OutlinedTextField(
                        value = httpPortText,
                        onValueChange = { httpPortText = it.filter { c -> c.isDigit() } },
                        label = { Text("HTTP порт") },
                        enabled = !runtime.isRunning,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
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
