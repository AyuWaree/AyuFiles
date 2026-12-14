package com.ayuware.filemanager.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextDecrease
import androidx.compose.material.icons.outlined.TextIncrease
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.ui.MainViewModel
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextEditorScreen(
    vm: MainViewModel,
    item: FileItem,
    location: FileLocation
) {
    val scope = rememberCoroutineScope()
    var text by remember(item.path) { mutableStateOf("") }
    var originalText by remember(item.path) { mutableStateOf("") }
    var isLoading by remember(item.path) { mutableStateOf(true) }
    var isSaving by remember(item.path) { mutableStateOf(false) }
    var error by remember(item.path) { mutableStateOf<String?>(null) }

    var wrapLines by remember { mutableStateOf(true) }
    var showLineNumbers by remember { mutableStateOf(true) }
    var fontSizeSp by remember { mutableIntStateOf(13) }
    var showSearchBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var showDiscardDialog by remember { mutableStateOf(false) }

    val isDirty = !isLoading && text != originalText

    val matchCount = remember(text, findQuery) {
        if (findQuery.isEmpty()) 0
        else {
            var count = 0
            var idx = text.indexOf(findQuery, ignoreCase = true)
            while (idx >= 0) {
                count++
                idx = text.indexOf(findQuery, idx + findQuery.length, ignoreCase = true)
            }
            count
        }
    }

    fun requestExit() {
        if (isDirty) showDiscardDialog = true else vm.navigateBackScreen()
    }

    BackHandler(enabled = true) {
        requestExit()
    }

    LaunchedEffect(item.path, location) {
        isLoading = true
        error = null
        vm.loadTextFile(item, location)
            .onSuccess { loaded ->
                text = loaded
                originalText = loaded
            }
            .onFailure { err ->
                error = err.message ?: "Не удалось открыть файл"
            }
        isLoading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { requestExit() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = {
                    Column {
                        Text(
                            (if (isDirty) "* " else "") + item.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val linesCount = remember(text) { text.count { it == '\n' } + 1 }
                        Text(
                            "${FormatUtils.formatSize(text.toByteArray(Charsets.UTF_8).size.toLong())} • $linesCount стр.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSearchBar = !showSearchBar }) {
                        Icon(Icons.Outlined.Search, contentDescription = "Найти и заменить")
                    }
                    IconButton(onClick = { showLineNumbers = !showLineNumbers }) {
                        Icon(Icons.Outlined.FormatListNumbered, contentDescription = "Номера строк")
                    }
                    IconButton(onClick = { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(10) }) {
                        Icon(Icons.Outlined.TextDecrease, contentDescription = "Уменьшить шрифт")
                    }
                    IconButton(onClick = { fontSizeSp = (fontSizeSp + 1).coerceAtMost(24) }) {
                        Icon(Icons.Outlined.TextIncrease, contentDescription = "Увеличить шрифт")
                    }
                    IconButton(onClick = { wrapLines = !wrapLines }) {
                        Icon(Icons.AutoMirrored.Outlined.WrapText, contentDescription = "Перенос строк")
                    }
                    IconButton(
                        enabled = isDirty && !isSaving && error == null,
                        onClick = {
                            isSaving = true
                            scope.launch {
                                vm.saveTextFile(item, location, text)
                                    .onSuccess {
                                        originalText = text
                                        vm.showToast("Файл сохранён")
                                    }
                                    .onFailure {
                                        vm.showToast(it.message ?: "Ошибка сохранения")
                                    }
                                isSaving = false
                            }
                        }
                    ) {
                        Icon(Icons.Outlined.Save, contentDescription = "Сохранить")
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
        ) {
            if (showSearchBar) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = findQuery,
                                onValueChange = { findQuery = it },
                                label = { Text("Найти (${matchCount})") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = replaceQuery,
                                onValueChange = { replaceQuery = it },
                                label = { Text("Заменить на") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { showSearchBar = false }) {
                                Icon(Icons.Outlined.Close, contentDescription = "Скрыть поиск")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                enabled = findQuery.isNotEmpty() && matchCount > 0,
                                onClick = {
                                    val idx = text.indexOf(findQuery, ignoreCase = true)
                                    if (idx >= 0) {
                                        text = text.substring(0, idx) + replaceQuery + text.substring(idx + findQuery.length)
                                    }
                                }
                            ) { Text("Заменить 1") }
                            TextButton(
                                enabled = findQuery.isNotEmpty() && matchCount > 0,
                                onClick = {
                                    text = text.replace(findQuery, replaceQuery, ignoreCase = true)
                                }
                            ) { Text("Заменить все ($matchCount)") }
                        }
                    }
                }
                HorizontalDivider()
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isLoading -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                    error != null -> {
                        Text(
                            error!!,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp)
                        )
                    }
                    else -> {
                        val vScroll = rememberScrollState()
                        val hScroll = rememberScrollState()
                        val lineCount = remember(text) { text.count { it == '\n' } + 1 }
                        val lineHeightSp = (fontSizeSp + 6).sp

                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(vScroll)
                        ) {
                            if (showLineNumbers) {
                                val nums = remember(lineCount) {
                                    (1..lineCount).joinToString("\n")
                                }
                                Text(
                                    text = nums,
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = lineHeightSp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    ),
                                    modifier = Modifier
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                        .padding(horizontal = 8.dp, vertical = 12.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                            }

                            BasicTextField(
                                value = text,
                                onValueChange = { text = it },
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = lineHeightSp,
                                    color = MaterialTheme.colorScheme.onBackground
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .weight(1f)
                                    .let { if (wrapLines) it else it.horizontalScroll(hScroll) }
                                    .padding(horizontal = 10.dp, vertical = 12.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Несохранённые изменения") },
            text = { Text("Сохранить изменения в файле «${item.name}» перед выходом?") },
            confirmButton = {
                Button(onClick = {
                    showDiscardDialog = false
                    isSaving = true
                    scope.launch {
                        vm.saveTextFile(item, location, text)
                            .onSuccess {
                                vm.showToast("Файл сохранён")
                                vm.navigateBackScreen()
                            }
                            .onFailure {
                                vm.showToast(it.message ?: "Ошибка сохранения")
                            }
                        isSaving = false
                    }
                }) { Text("Сохранить") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showDiscardDialog = false
                        vm.navigateBackScreen()
                    }) { Text("Не сохранять") }
                    TextButton(onClick = { showDiscardDialog = false }) { Text("Отмена") }
                }
            }
        )
    }
}
