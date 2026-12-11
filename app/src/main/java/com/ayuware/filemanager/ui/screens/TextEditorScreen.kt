package com.ayuware.filemanager.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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

    val isDirty = !isLoading && text != originalText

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
                    IconButton(onClick = { vm.navigateBackScreen() }) {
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
                        Text(
                            FormatUtils.formatSize(text.toByteArray(Charsets.UTF_8).size.toLong()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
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
                    val editorModifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(vScroll)
                        .let { if (wrapLines) it else it.horizontalScroll(hScroll) }
                        .padding(12.dp)

                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = editorModifier
                    )
                }
            }
        }
    }
}
