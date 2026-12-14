package com.ayuware.filemanager.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Usb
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ayuware.filemanager.model.Bookmark
import com.ayuware.filemanager.model.BrowserTab
import com.ayuware.filemanager.model.ConflictAction
import com.ayuware.filemanager.model.ConflictDecision
import com.ayuware.filemanager.model.FileConflict
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.FolderUsageEntry
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SortConfig
import com.ayuware.filemanager.model.SortField
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.model.SyncCandidate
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
fun CreateSymlinkDialog(
    onDismiss: () -> Unit,
    onConfirm: (linkName: String, targetPath: String) -> Unit
) {
    var linkName by remember { mutableStateOf("") }
    var targetPath by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Создать символическую ссылку") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = linkName,
                    onValueChange = { linkName = it },
                    label = { Text("Имя новой ссылки") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetPath,
                    onValueChange = { targetPath = it },
                    label = { Text("Целевой путь (куда ведёт)") },
                    placeholder = { Text("/data/local/tmp/file") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(linkName.trim(), targetPath.trim()) },
                enabled = linkName.trim().isNotEmpty() && targetPath.trim().isNotEmpty()
            ) { Text("Создать") }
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
fun FileConflictDialog(
    conflict: FileConflict,
    onDecision: (ConflictDecision) -> Unit
) {
    var applyToAll by remember(conflict.destPath) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = {},
        title = { Text("Файл уже существует") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "В назначении (${conflict.targetSourceType.name}) уже есть объект с таким именем:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    conflict.destPath,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.SemiBold
                )

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Новый (источник):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(
                            "${if (conflict.sourceItem.isDirectory) "Папка" else FormatUtils.formatSize(conflict.sourceItem.size)} • ${FormatUtils.formatDate(conflict.sourceItem.lastModified)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        HorizontalDivider()
                        Text("Существующий (назначение):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        Text(
                            "${if (conflict.existingItem.isDirectory) "Папка" else FormatUtils.formatSize(conflict.existingItem.size)} • ${FormatUtils.formatDate(conflict.existingItem.lastModified)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { applyToAll = !applyToAll },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = applyToAll, onCheckedChange = { applyToAll = it })
                    Text("Применить ко всем конфликтам", style = MaterialTheme.typography.bodyMedium)
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { onDecision(ConflictDecision(ConflictAction.OVERWRITE, applyToAll)) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Заменить") }

                    if (conflict.canResume) {
                        OutlinedButton(
                            onClick = { onDecision(ConflictDecision(ConflictAction.RESUME, applyToAll)) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Докачать с ${FormatUtils.formatSize(conflict.existingItem.size)}")
                        }
                    }

                    OutlinedButton(
                        onClick = { onDecision(ConflictDecision(ConflictAction.KEEP_BOTH, applyToAll)) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Сохранить оба (добавить «копия»)") }

                    OutlinedButton(
                        onClick = { onDecision(ConflictDecision(ConflictAction.SKIP, applyToAll)) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Пропустить") }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { onDecision(ConflictDecision(ConflictAction.CANCEL, false)) }) {
                Text("Прервать всё", color = MaterialTheme.colorScheme.error)
            }
        }
    )
}

@Composable
fun BatchRenameDialog(
    items: List<FileItem>,
    onDismiss: () -> Unit,
    onApply: (prefix: String, suffix: String, find: String, replace: String, addIndex: Boolean) -> Unit
) {
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var addIndex by remember { mutableStateOf(true) }

    val previewFirst = remember(items, prefix, suffix, findText, replaceText, addIndex) {
        val sample = items.firstOrNull() ?: return@remember ""
        val dot = if (!sample.isDirectory) sample.name.lastIndexOf('.') else -1
        val (base, ext) = if (dot > 0) sample.name.substring(0, dot) to sample.name.substring(dot) else sample.name to ""
        val rep = if (findText.isNotEmpty()) base.replace(findText, replaceText) else base
        val pad = items.size.toString().length.coerceAtLeast(2)
        val idx = if (addIndex) "_${"1".padStart(pad, '0')}" else ""
        "$prefix$rep$suffix$idx$ext"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Групповое переименование (${items.size})") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text("Префикс") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = suffix,
                    onValueChange = { suffix = it },
                    label = { Text("Суффикс (перед расширением)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = findText,
                        onValueChange = { findText = it },
                        label = { Text("Найти") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = replaceText,
                        onValueChange = { replaceText = it },
                        label = { Text("Заменить") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Добавить нумерацию (_01, _02...)")
                    Switch(checked = addIndex, onCheckedChange = { addIndex = it })
                }
                if (previewFirst.isNotEmpty()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Пример:", style = MaterialTheme.typography.labelMedium)
                            Text(
                                "${items.first().name} → $previewFirst",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onApply(prefix, suffix, findText, replaceText, addIndex) }) {
                Text("Переименовать")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun FolderUsageDialog(
    entries: List<FolderUsageEntry>,
    onNavigateInto: (FileItem) -> Unit,
    onDismiss: () -> Unit
) {
    val totalSum = remember(entries) { entries.sumOf { it.totalBytes } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Анализ размера каталога") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Всего занято: ${FormatUtils.formatSize(totalSum)} • Объектов: ${entries.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(entries, key = { it.item.path }) { entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = entry.item.isDirectory) {
                                    onNavigateInto(entry.item)
                                }
                                .padding(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        if (entry.item.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
                                        null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        entry.item.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                                Text(
                                    FormatUtils.formatSize(entry.totalBytes),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { entry.fraction },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                "${(entry.fraction * 100f).toInt()}% • файлов: ${entry.fileCount}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}

@Composable
fun SyncTargetPickerDialog(
    tabs: List<BrowserTab>,
    activeTabId: String,
    bookmarks: List<Bookmark>,
    onSelectTarget: (FileLocation) -> Unit,
    onDismiss: () -> Unit
) {
    val otherTabs = tabs.filter { it.id != activeTabId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выберите папку назначения") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Сравнение и односторонняя синхронизация (текущая папка → выбранная):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                if (otherTabs.isNotEmpty()) {
                    Text("Открытые вкладки", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    otherTabs.forEach { t ->
                        ListItem(
                            headlineContent = { Text(t.title) },
                            supportingContent = { Text(t.location.path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.clickable { onSelectTarget(t.location) }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
                Text("Закладки", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                bookmarks.forEach { bm ->
                    ListItem(
                        headlineContent = { Text(bm.name) },
                        supportingContent = { Text(bm.location.path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.clickable { onSelectTarget(bm.location) }
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun SyncPreviewDialog(
    sourceLocation: FileLocation,
    targetLocation: FileLocation,
    candidates: List<SyncCandidate>,
    onStartSync: (List<SyncCandidate>) -> Unit,
    onDismiss: () -> Unit
) {
    val items = remember(candidates) { mutableStateListOf<SyncCandidate>().apply { addAll(candidates) } }
    val selectedCount = items.count { it.selected }
    val totalSelectedBytes = items.filter { it.selected }.sumOf { it.sourceItem.size.coerceAtLeast(0L) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Синхронизация (${items.size} изм.)") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${sourceLocation.path} → ${targetLocation.path}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Выбрано: $selectedCount (${FormatUtils.formatSize(totalSelectedBytes)})",
                        style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(onClick = {
                        val nextSel = selectedCount < items.size
                        for (i in items.indices) {
                            items[i] = items[i].copy(selected = nextSel)
                        }
                    }) {
                        Text(if (selectedCount < items.size) "Выбрать все" else "Снять все")
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    items(items.size) { idx ->
                        val c = items[idx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { items[idx] = c.copy(selected = !c.selected) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = c.selected,
                                onCheckedChange = { items[idx] = c.copy(selected = it) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(c.relativePath, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${c.reason.label} • ${FormatUtils.formatSize(c.sourceItem.size)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onStartSync(items.toList()) },
                enabled = selectedCount > 0
            ) {
                Text("Синхронизировать")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun TransferToTabDialog(
    tabs: List<BrowserTab>,
    activeTabId: String,
    itemCount: Int,
    onTransfer: (target: FileLocation, isMove: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val others = tabs.filter { it.id != activeTabId }
    var isMove by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Отправить в другую вкладку ($itemCount)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Режим перемещения (удалить исходные)")
                    Switch(checked = isMove, onCheckedChange = { isMove = it })
                }
                HorizontalDivider()
                if (others.isEmpty()) {
                    Text(
                        "Откройте ещё одну вкладку (например, SFTP, FTP, Root или Wi-Fi ADB) для быстрого переноса.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    others.forEach { tab ->
                        ListItem(
                            headlineContent = { Text(tab.title) },
                            supportingContent = { Text(tab.location.path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.clickable { onTransfer(tab.location, isMove) }
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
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
    supportsOwnerAndRecursive: Boolean,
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

                if (supportsOwnerAndRecursive) {
                    HorizontalDivider()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = ownerText,
                            onValueChange = { ownerText = it },
                            label = { Text("Owner / UID") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = groupText,
                            onValueChange = { groupText = it },
                            label = { Text("Group / GID") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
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
                        "Серверы FTP / SFTP / Wi-Fi ADB",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                    fileProfiles.forEach { profile ->
                        ListItem(
                            headlineContent = { Text(profile.name) },
                            supportingContent = { Text("${profile.protocol.label} • ${profile.host}:${profile.port}") },
                            leadingContent = {
                                Icon(
                                    if (profile.protocol == RemoteProtocol.ADB_WIFI) Icons.Outlined.Usb else Icons.Outlined.Cloud,
                                    null
                                )
                            },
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
                        overflow = TextOverflow.Ellipsis,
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
                    val speedStr = FormatUtils.formatSpeed(progress.speedBytesPerSec)
                    val etaStr = FormatUtils.formatEta(progress.etaSeconds)
                    if (speedStr.isNotEmpty() || etaStr.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                speedStr,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (etaStr.isNotEmpty()) {
                                Text(
                                    "Осталось: $etaStr",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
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
