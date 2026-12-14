package com.ayuware.filemanager.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ayuware.filemanager.model.AuthType
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.ui.MainViewModel
import com.ayuware.filemanager.ui.theme.AyuColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkScreen(vm: MainViewModel) {
    val profiles by vm.profiles.collectAsState()
    var editingProfile by remember { mutableStateOf<RemoteProfile?>(null) }
    var isNewProfile by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { vm.navigateBackScreen() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = { Text("Сеть: FTP / SFTP / SSH / ADB") }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    isNewProfile = true
                    editingProfile = RemoteProfile(
                        name = "",
                        protocol = RemoteProtocol.SFTP,
                        host = "",
                        port = 22
                    )
                }
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Добавить сервер")
            }
        }
    ) { padding ->
        if (profiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Outlined.Cloud,
                        null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Нет сохранённых подключений")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Нажмите +, чтобы добавить SFTP, SSH, FTP/FTPS или Wi-Fi ADB устройство",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(profiles, key = { it.id }) { profile ->
                    ProfileCard(
                        profile = profile,
                        onOpenFiles = { vm.openRemoteFiles(profile) },
                        onOpenTerminal = { vm.openSshTerminal(profile) },
                        onDuplicate = { vm.duplicateRemoteProfile(profile) },
                        onEdit = {
                            isNewProfile = false
                            editingProfile = profile
                        },
                        onDelete = { vm.deleteRemoteProfile(profile.id) }
                    )
                }
            }
        }
    }

    editingProfile?.let { initial ->
        ProfileEditDialog(
            initial = initial,
            isNew = isNewProfile,
            onTest = { vm.testRemoteProfile(it) },
            onSave = { saved ->
                vm.saveRemoteProfile(saved)
                editingProfile = null
            },
            onDismiss = { editingProfile = null }
        )
    }
}

@Composable
private fun ProfileCard(
    profile: RemoteProfile,
    onOpenFiles: () -> Unit,
    onOpenTerminal: () -> Unit,
    onDuplicate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val isSshCapable = profile.protocol == RemoteProtocol.SFTP || profile.protocol == RemoteProtocol.SSH
    val accent = when {
        profile.protocol == RemoteProtocol.ADB_WIFI -> AyuColors.AdbAccent
        isSshCapable -> AyuColors.SftpAccent
        else -> AyuColors.FtpAccent
    }
    val userLabel = when (profile.protocol) {
        RemoteProtocol.ADB_WIFI -> if (profile.useRoot) "su" else "shell"
        else -> profile.username.ifBlank { "anonymous" }
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        when (profile.protocol) {
                            RemoteProtocol.SSH -> Icons.Outlined.Terminal
                            RemoteProtocol.ADB_WIFI -> Icons.Outlined.Usb
                            else -> Icons.Outlined.Cloud
                        },
                        null,
                        tint = accent
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(profile.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${profile.protocol.label} • $userLabel@${profile.host}:${profile.port}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row {
                    IconButton(onClick = onDuplicate) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Дублировать")
                    }
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Outlined.Edit, contentDescription = "Редактировать")
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Удалить")
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (profile.protocol != RemoteProtocol.SSH) {
                    Button(
                        onClick = onOpenFiles,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.FolderOpen, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Файлы")
                    }
                }
                if (isSshCapable) {
                    OutlinedButton(
                        onClick = onOpenTerminal,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Terminal, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("SSH терминал")
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileEditDialog(
    initial: RemoteProfile,
    isNew: Boolean,
    onTest: suspend (RemoteProfile) -> Result<String>,
    onSave: (RemoteProfile) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var name by remember { mutableStateOf(initial.name) }
    var protocol by remember { mutableStateOf(initial.protocol) }
    var host by remember { mutableStateOf(initial.host) }
    var portText by remember { mutableStateOf(initial.port.toString()) }
    var username by remember { mutableStateOf(initial.username) }
    var authType by remember { mutableStateOf(initial.authType) }
    var password by remember { mutableStateOf(initial.password) }
    var privateKeyPem by remember { mutableStateOf(initial.privateKeyPem) }
    var keyPassphrase by remember { mutableStateOf(initial.keyPassphrase) }
    var initialPath by remember { mutableStateOf(initial.initialPath) }
    var passiveMode by remember { mutableStateOf(initial.passiveMode) }
    var charset by remember { mutableStateOf(initial.charset.ifBlank { "UTF-8" }) }
    var useRoot by remember { mutableStateOf(initial.useRoot) }
    var keepAliveText by remember { mutableStateOf(initial.keepAliveSeconds.toString()) }
    var timeoutText by remember { mutableStateOf(initial.connectTimeoutMs.toString()) }

    var protoMenu by remember { mutableStateOf(false) }
    var authMenu by remember { mutableStateOf(false) }
    var charsetMenu by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val keyFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use {
                    privateKeyPem = String(it.readBytes(), Charsets.UTF_8)
                }
            }
        }
    }

    fun buildCandidate(): RemoteProfile {
        val portNum = portText.toIntOrNull() ?: protocol.defaultPort
        val ka = (keepAliveText.toIntOrNull() ?: 30).coerceIn(0, 600)
        val to = (timeoutText.toIntOrNull() ?: 15000).coerceIn(5000, 60000)
        return initial.copy(
            name = name.trim().ifBlank { "${protocol.label} ${host.trim()}" },
            protocol = protocol,
            host = host.trim(),
            port = portNum,
            username = username.trim(),
            authType = authType,
            password = password,
            privateKeyPem = privateKeyPem,
            keyPassphrase = keyPassphrase,
            initialPath = initialPath.trim().ifBlank { "/" },
            passiveMode = passiveMode,
            charset = charset,
            useRoot = useRoot,
            keepAliveSeconds = ka,
            connectTimeoutMs = to
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Новое подключение" else "Редактировать подключение") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Protocol selector
                Box {
                    OutlinedTextField(
                        value = protocol.label,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Протокол") },
                        trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clickable { protoMenu = true }
                    )
                    DropdownMenu(expanded = protoMenu, onDismissRequest = { protoMenu = false }) {
                        RemoteProtocol.entries.forEach { p ->
                            DropdownMenuItem(
                                text = { Text(p.label) },
                                onClick = {
                                    protoMenu = false
                                    protocol = p
                                    portText = p.defaultPort.toString()
                                    when (p) {
                                        RemoteProtocol.SFTP, RemoteProtocol.SSH -> {
                                            if (authType != AuthType.PASSWORD && authType != AuthType.PRIVATE_KEY) {
                                                authType = AuthType.PASSWORD
                                            }
                                        }
                                        RemoteProtocol.ADB_WIFI -> {
                                            authType = AuthType.ADB_KEY
                                        }
                                        else -> {
                                            if (authType != AuthType.PASSWORD && authType != AuthType.ANONYMOUS) {
                                                authType = AuthType.PASSWORD
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Хост / IP") },
                        singleLine = true,
                        modifier = Modifier.weight(2.2f)
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Порт") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }

                if (protocol == RemoteProtocol.ADB_WIFI) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Выполнять команды с Root (su -c)")
                            Text(
                                "Позволяет читать и стримить /, /data, /system на удалённом устройстве",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = useRoot, onCheckedChange = { useRoot = it })
                    }
                    Text(
                        "Используется встроенный RSA-2048 ключ ADB. При первом подключении подтвердите диалог отладки по сети/USB на целевом устройстве.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val availableAuth = if (protocol == RemoteProtocol.SFTP || protocol == RemoteProtocol.SSH) {
                        listOf(AuthType.PASSWORD, AuthType.PRIVATE_KEY)
                    } else {
                        listOf(AuthType.PASSWORD, AuthType.ANONYMOUS)
                    }
                    Box {
                        OutlinedTextField(
                            value = authType.label,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Авторизация") },
                            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clickable { authMenu = true }
                        )
                        DropdownMenu(expanded = authMenu, onDismissRequest = { authMenu = false }) {
                            availableAuth.forEach { a ->
                                DropdownMenuItem(
                                    text = { Text(a.label) },
                                    onClick = {
                                        authMenu = false
                                        authType = a
                                    }
                                )
                            }
                        }
                    }

                    if (authType != AuthType.ANONYMOUS) {
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it },
                            label = { Text("Пользователь") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (authType == AuthType.PASSWORD) {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Пароль") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (authType == AuthType.PRIVATE_KEY) {
                        OutlinedButton(
                            onClick = { keyFilePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Outlined.Key, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (privateKeyPem.isBlank()) "Выбрать файл ключа" else "Ключ загружен (${privateKeyPem.length} симв.)")
                        }
                        OutlinedTextField(
                            value = privateKeyPem,
                            onValueChange = { privateKeyPem = it },
                            label = { Text("Приватный ключ (PEM / OpenSSH)") },
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = keyPassphrase,
                            onValueChange = { keyPassphrase = it },
                            label = { Text("Passphrase (если есть)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                OutlinedTextField(
                    value = initialPath,
                    onValueChange = { initialPath = it },
                    label = { Text("Начальный путь") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (protocol == RemoteProtocol.FTP || protocol == RemoteProtocol.FTPS_EXPLICIT || protocol == RemoteProtocol.FTPS_IMPLICIT) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Пассивный режим (PASV)")
                        Switch(checked = passiveMode, onCheckedChange = { passiveMode = it })
                    }
                }

                // Charset + KeepAlive + Timeout
                if (protocol != RemoteProtocol.ADB_WIFI && protocol != RemoteProtocol.SSH) {
                    val charsets = listOf("UTF-8", "windows-1251", "CP866", "ISO-8859-1")
                    Box {
                        OutlinedTextField(
                            value = charset,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Кодировка имён файлов") },
                            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clickable { charsetMenu = true }
                        )
                        DropdownMenu(expanded = charsetMenu, onDismissRequest = { charsetMenu = false }) {
                            charsets.forEach { cs ->
                                DropdownMenuItem(
                                    text = { Text(cs) },
                                    onClick = {
                                        charsetMenu = false
                                        charset = cs
                                    }
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = keepAliveText,
                        onValueChange = { keepAliveText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Keep-Alive (сек)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = timeoutText,
                        onValueChange = { timeoutText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Таймаут (мс)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }

                HorizontalDivider()
                OutlinedButton(
                    onClick = {
                        testing = true
                        testResult = null
                        val candidate = buildCandidate()
                        scope.launch {
                            val res = onTest(candidate)
                            testResult = res.fold(
                                onSuccess = { true to it },
                                onFailure = { false to (it.message ?: "Ошибка") }
                            )
                            testing = false
                        }
                    },
                    enabled = !testing && host.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (testing) "Проверка соединения..." else "Проверить подключение")
                }

                testResult?.let { (ok, msg) ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(buildCandidate()) },
                enabled = host.isNotBlank()
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
