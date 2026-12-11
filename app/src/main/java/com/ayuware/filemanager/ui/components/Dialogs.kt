package com.ayuware.filemanager.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SortConfig
import com.ayuware.filemanager.model.SortField
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.model.TransferProgress
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.launch

@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initialValue: String = "",
    confirmText: String = "ОК",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text.trim()) },
                enabled = text.trim().isNotEmpty()
            ) { Text(confirmText) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun DeleteConfirmDialog(
    items: List<FileItem>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val summary = if (items.size == 1) {
        "Удалить «${items.first().name}»?"
    } else {
        "Удалить выбранные объекты (${items.size} шт.)?"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Подтверждение удаления") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(summary)
                Text(
                    "Действие необратимо (удаление без корзины).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) { Text("Удалить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun SortDialog(
    current: SortConfig,
    onDismiss: () -> Unit,
    onApply: (SortConfig) -> Unit
) {
    var config by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сортировка и вид") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SortField.entries.forEach { field ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { config = config.copy(field = field) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = config.field == field,
                            onClick = { config = config.copy(field = field) }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(field.label)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("По возрастанию")
                    Switch(
                        checked = config.ascending,
                        onCheckedChange = { config = config.copy(ascending = it) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Папки сначала")
                    Switch(
                        checked = config.foldersFirst,
                        onCheckedChange = { config = config.copy(foldersFirst = it) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Скрытые файлы (.)")
                    Switch(
                        checked = config.showHidden,
                        onCheckedChange = { config = config.copy(showHidden = it) }
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onApply(config) }) { Text("Применить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun PermissionsDialog(
    item: FileItem,
    isRoot: Boolean,
    onDismiss: () -> Unit,
    onApply: (octal: String, owner: String, group: String, recursive: Boolean) -> Unit
) {
    val initialMode = item.octalPermissions?.toIntOrNull(8) ?: if (item.isDirectory) 0b111_101_101 else 0b110_100_100
    var mode by remember { mutableIntStateOf(initialMode and 0x1FF) }
    var ownerText by remember { mutableStateOf(item.owner.orEmpty()) }
    var groupText by remember { mutableStateOf(item.group.orEmpty()) }
    var recursive by remember { mutableStateOf(false) }

    val octalString = String.format("%03o", mode)

    fun hasBit(bit: Int) = (mode and bit) != 0
    fun toggleBit(bit: Int) {
        mode = mode xor bit
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Права доступа: ${item.name}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Режим: $octalString (${FormatUtils.formatUnixMode(mode)})",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace
                )

                PermRow("Владелец", hasBit(0x100), hasBit(0x080), hasBit(0x040),
                    onR = { toggleBit(0x100) },
                    onW = { toggleBit(0x080) },
                    onX = { toggleBit(0x040) }
                )
                PermRow("Группа", hasBit(0x020), hasBit(0x010), hasBit(0x008),
                    onR = { toggleBit(0x020) },
                    onW = { toggleBit(0x010) },
                    onX = { toggleBit(0x008) }
                )
                PermRow("Остальные", hasBit(0x004), hasBit(0x002), hasBit(0x001),
                    onR = { toggleBit(0x004) },
                    onW = { toggleBit(0x002) },
                    onX = { toggleBit(0x001) }
                )

                if (isRoot) {
                    HorizontalDivider()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = ownerText,
                            onValueChange = { ownerText = it },
                            label = { Text("Owner") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = groupText,
                            onValueChange = { groupText = it },
                            label = { Text("Group") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (item.isDirectory) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Применить рекурсивно (-R)")
                            Switch(checked = recursive, onCheckedChange = { recursive = it })
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onApply(octalString, ownerText.trim(), groupText.trim(), recursive) }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun PermRow(
    label: String,
    r: Boolean,
    w: Boolean,
    x: Boolean,
    onR: () -> Unit,
    onW: () -> Unit,
    onX: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Checkbox(checked = r, onCheckedChange = { onR() })
        Text("R", style = MaterialTheme.typography.labelSmall)
        Checkbox(checked = w, onCheckedChange = { onW() })
        Text("W", style = MaterialTheme.typography.labelSmall)
        Checkbox(checked = x, onCheckedChange = { onX() })
        Text("X", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun PropertiesDialog(
    item: FileItem,
    location: FileLocation,
    onComputeHashes: suspend (FileItem, FileLocation) -> Result<Pair<String, String>>,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var hashes by remember { mutableStateOf<Pair<String, String>?>(null) }
    var hashError by remember { mutableStateOf<String?>(null) }
    var computing by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Свойства") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PropRow("Имя", item.name)
                PropRow("Путь", item.path, mono = true)
                PropRow(
                    "Тип",
                    when {
                        item.isSymlink -> "Симлинк" + (if (item.isDirectory) " (папка)" else "")
                        item.isDirectory -> "Папка"
                        else -> "Файл"
                    }
                )
                if (!item.symlinkTarget.isNullOrBlank()) {
                    PropRow("Цель ссылки", item.symlinkTarget, mono = true)
                }
                if (!item.isDirectory) {
                    PropRow("Размер", "${FormatUtils.formatSize(item.size)} (${item.size} Б)")
                }
                PropRow("Изменён", FormatUtils.formatDate(item.lastModified))
                if (!item.permissions.isNullOrBlank()) {
                    val permText = buildString {
                        append(item.permissions)
                        if (!item.octalPermissions.isNullOrBlank()) append(" (${item.octalPermissions})")
                    }
                    PropRow("Права", permText, mono = true)
                }
                if (!item.owner.isNullOrBlank() || !item.group.isNullOrBlank()) {
                    PropRow("Владелец", "${item.owner ?: "?"}:${item.group ?: "?"}", mono = true)
                }

                if (!item.isDirectory) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    if (hashes != null) {
                        PropRow("MD5", hashes!!.first, mono = true)
                        PropRow("SHA-256", hashes!!.second, mono = true)
                    } else if (hashError != null) {
                        Text(hashError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    } else {
                        OutlinedButton(
                            onClick = {
                                computing = true
                                hashError = null
                                scope.launch {
                                    onComputeHashes(item, location)
                                        .onSuccess { hashes = it }
                                        .onFailure { hashError = it.message ?: "Ошибка расчёта" }
                                    computing = false
                                }
                            },
                            enabled = !computing,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (computing) "Вычисление хешей..." else "Вычислить MD5 / SHA-256")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { clipboard.setText(AnnotatedString(item.path)) }) {
                    Text("Копировать путь")
                }
                Button(onClick = onDismiss) { Text("Закрыть") }
            }
        }
    )
}

@Composable
private fun PropRow(label: String, value: String, mono: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
            ),
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun NewTabDialog(
    profiles: List<RemoteProfile>,
    onSelectLocation: (FileLocation, String) -> Unit,
    onOpenNetworkManager: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новая вкладка") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                ListItem(
                    headlineContent = { Text("Внутренняя память") },
                    supportingContent = { Text("/storage/emulated/0") },
                    leadingContent = { Icon(Icons.Outlined.PhoneAndroid, null) },
                    modifier = Modifier.clickable {
                        onSelectLocation(FileLocation.Local("/storage/emulated/0"), "Память")
                    }
                )
                ListItem(
                    headlineContent = { Text("Корень системы (Root)") },
                    supportingContent = { Text("/") },
                    leadingContent = { Icon(Icons.Outlined.Security, null) },
                    modifier = Modifier.clickable {
                        onSelectLocation(FileLocation.Root("/"), "Root /")
                    }
                )
                val fileProfiles = profiles.filter { it.protocol != RemoteProtocol.SSH }
                if (fileProfiles.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        "Серверы FTP / SFTP",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                    fileProfiles.forEach { profile ->
                        ListItem(
                            headlineContent = { Text(profile.name) },
                            supportingContent = { Text("${profile.protocol.label} • ${profile.host}:${profile.port}") },
                            leadingContent = { Icon(Icons.Outlined.Cloud, null) },
                            modifier = Modifier.clickable {
                                onSelectLocation(
                                    FileLocation.Remote(profile.id, profile.initialPath.ifBlank { "/" }),
                                    profile.name
                                )
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenNetworkManager) { Text("Настроить серверы") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun TransferProgressDialog(
    progress: TransferProgress,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(progress.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (progress.currentFile.isNotBlank()) {
                    Text(
                        progress.currentFile,
                        maxLines = 2,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (progress.isIndeterminate || progress.bytesTotal <= 0L) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    val ratio = (progress.bytesDone.toFloat() / progress.bytesTotal.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "${FormatUtils.formatSize(progress.bytesDone)} / ${FormatUtils.formatSize(progress.bytesTotal)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (progress.itemsTotal > 0) {
                            Text(
                                "${progress.itemsDone} / ${progress.itemsTotal}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) { Text("Отмена") }
        }
    )
}
