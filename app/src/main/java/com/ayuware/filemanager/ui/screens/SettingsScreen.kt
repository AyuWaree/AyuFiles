package com.ayuware.filemanager.ui.screens

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ayuware.filemanager.BuildConfig
import com.ayuware.filemanager.model.DefaultConflictPolicy
import com.ayuware.filemanager.model.ThemeMode
import com.ayuware.filemanager.ui.MainViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val rootGranted by vm.rootGranted.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { vm.navigateBackScreen() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = { Text("Настройки") }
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
            Text(
                "Оформление",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )

            ThemeMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { vm.updateThemeMode(mode) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = settings.themeMode == mode,
                        onClick = { vm.updateThemeMode(mode) }
                    )
                    Text(mode.label)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Динамические цвета системы (Material You)")
                    Switch(
                        checked = settings.useDynamicColor,
                        onCheckedChange = { vm.updateDynamicColor(it) }
                    )
                }
            }

            HorizontalDivider()
            Text(
                "Конфликты при переносе (FTP / SFTP / Local / Root / ADB)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )

            DefaultConflictPolicy.entries.forEach { policy ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { vm.updateDefaultConflictPolicy(policy) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = settings.defaultConflictPolicy == policy,
                        onClick = { vm.updateDefaultConflictPolicy(policy) }
                    )
                    Text(policy.label)
                }
            }

            HorizontalDivider()
            Text(
                "Проводник и безопасность",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Показывать скрытые файлы (.)")
                Switch(
                    checked = settings.sortConfig.showHidden,
                    onCheckedChange = { show -> vm.updateSortConfig { it.copy(showHidden = show) } }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Подтверждать удаление")
                Switch(
                    checked = settings.confirmDelete,
                    onCheckedChange = { vm.updateConfirmDelete(it) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Root-доступ (su / KernelSU / Magisk)")
                    Text(
                        if (rootGranted) "Разрешён" else "Не активен",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (rootGranted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = { vm.requestRootCheck() }) {
                    Text("Проверить")
                }
            }

            OutlinedButton(
                onClick = {
                    val cacheDir = File(context.cacheDir, "preview_cache")
                    val deleted = runCatching { cacheDir.deleteRecursively() }.getOrDefault(false)
                    vm.showToast(if (deleted) "Кэш предпросмотра очищен" else "Кэш уже пуст")
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Очистить временный кэш предпросмотра")
            }

            HorizontalDivider()
            Text(
                "Закладки",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )

            bookmarks.forEach { bm ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(bm.name)
                        Text(
                            bm.location.path,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { vm.removeBookmark(bm.id) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Удалить закладку")
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            HorizontalDivider()
            Text(
                "О приложении",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "AyuFiles v${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR})",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "Пароли, SSH и ADB ключи шифруются локально через AndroidKeyStore. Телеметрия и реклама отсутствуют.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(16.dp))
        }
    }
}
