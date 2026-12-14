package com.ayuware.filemanager.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ayuware.filemanager.BuildConfig
import com.ayuware.filemanager.model.ClipboardOperation
import com.ayuware.filemanager.model.FileCategory
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SourceType
import com.ayuware.filemanager.ui.MainViewModel
import com.ayuware.filemanager.ui.ScreenRoute
import com.ayuware.filemanager.ui.TabContentState
import com.ayuware.filemanager.ui.components.BatchRenameDialog
import com.ayuware.filemanager.ui.components.CreateSymlinkDialog
import com.ayuware.filemanager.ui.components.DeleteConfirmDialog
import com.ayuware.filemanager.ui.components.FileConflictDialog
import com.ayuware.filemanager.ui.components.FolderUsageDialog
import com.ayuware.filemanager.ui.components.NewTabDialog
import com.ayuware.filemanager.ui.components.PermissionsDialog
import com.ayuware.filemanager.ui.components.PropertiesDialog
import com.ayuware.filemanager.ui.components.SortDialog
import com.ayuware.filemanager.ui.components.SyncPreviewDialog
import com.ayuware.filemanager.ui.components.SyncTargetPickerDialog
import com.ayuware.filemanager.ui.components.TextInputDialog
import com.ayuware.filemanager.ui.components.TransferProgressDialog
import com.ayuware.filemanager.ui.components.TransferToTabDialog
import com.ayuware.filemanager.ui.theme.AyuColors
import com.ayuware.filemanager.util.FileOpenHelper
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    val tabs by vm.tabs.collectAsState()
    val activeTabIndex by vm.activeTabIndex.collectAsState()
    val tabContents by vm.tabContents.collectAsState()
    val selectedPaths by vm.selectedPaths.collectAsState()
    val clipboard by vm.clipboard.collectAsState()
    val transferProgress by vm.transferProgress.collectAsState()
    val activeConflict by vm.activeConflict.collectAsState()
    val folderUsage by vm.folderUsage.collectAsState()
    val syncPreview by vm.syncPreview.collectAsState()
    val settings by vm.settings.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val rootGranted by vm.rootGranted.collectAsState()
    val hasAllFilesAccess by vm.hasAllFilesAccess.collectAsState()
    val ftpRuntime by vm.ftpServerRuntime.collectAsState()
    val isGridMode by vm.isGridMode.collectAsState()

    val activeTab = tabs.getOrElse(activeTabIndex) { tabs.first() }
    val contentState = tabContents[activeTab.id] ?: TabContentState()
    val visibleItems = remember(contentState.items, settings.sortConfig, activeTab.searchQuery) {
        vm.getSortedFilteredItems(activeTab, contentState.items, settings.sortConfig)
    }

    var showCreateMenu by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showCreateFileDialog by remember { mutableStateOf(false) }
    var showCreateSymlinkDialog by remember { mutableStateOf(false) }
    var showSortDialog by remember { mutableStateOf(false) }
    var showGoToPathDialog by remember { mutableStateOf(false) }
    var showNewTabDialog by remember { mutableStateOf(false) }
    var showMoreTopMenu by remember { mutableStateOf(false) }
    var showSyncPicker by remember { mutableStateOf(false) }

    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var batchRenameTargets by remember { mutableStateOf<List<FileItem>?>(null) }
    var transferTabTargets by remember { mutableStateOf<List<FileItem>?>(null) }
    var deleteTargets by remember { mutableStateOf<List<FileItem>?>(null) }
    var compressTargets by remember { mutableStateOf<List<FileItem>?>(null) }
    var permTarget by remember { mutableStateOf<FileItem?>(null) }
    var propsTarget by remember { mutableStateOf<FileItem?>(null) }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.uploadExternalUrisHere(uris)
        }
    }

    val activeRemoteProfile = (activeTab.location as? FileLocation.Remote)?.let { rem ->
        profiles.firstOrNull { it.id == rem.profileId }
    }
    val canChmodInActiveTab = activeTab.location !is FileLocation.Local

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("AyuFiles", style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (rootGranted) "Root активен" else "Стандартный доступ",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (rootGranted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { vm.requestRootCheck() }) {
                            Icon(
                                Icons.Outlined.Security,
                                contentDescription = "Проверить Root",
                                tint = if (rootGranted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    DrawerSectionTitle("Хранилище")

                    NavigationDrawerItem(
                        label = { Text("Внутренняя память") },
                        selected = activeTab.location is FileLocation.Local && activeTab.location.path == "/storage/emulated/0",
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.openLocationInActiveTab(FileLocation.Local("/storage/emulated/0"), "Память")
                        },
                        icon = { Icon(Icons.Outlined.PhoneAndroid, null) },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )

                    NavigationDrawerItem(
                        label = { Text("Корень системы (Root /)") },
                        selected = activeTab.location is FileLocation.Root,
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.openLocationInActiveTab(FileLocation.Root("/"), "Root /")
                        },
                        icon = { Icon(Icons.Outlined.Security, null, tint = AyuColors.RootAccent) },
                        badge = {
                            if (rootGranted) {
                                Text("SU", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    DrawerSectionTitle("Сеть и стриминг")

                    NavigationDrawerItem(
                        label = { Text("FTP / SFTP / SSH / ADB") },
                        selected = false,
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.navigateScreen(ScreenRoute.Network)
                        },
                        icon = { Icon(Icons.Outlined.Cloud, null) },
                        badge = {
                            if (profiles.isNotEmpty()) {
                                Text("${profiles.size}", style = MaterialTheme.typography.labelSmall)
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )

                    profiles.forEach { profile ->
                        NavigationDrawerItem(
                            label = {
                                Text(
                                    profile.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            selected = activeTab.location is FileLocation.Remote && activeTab.location.profileId == profile.id,
                            onClick = {
                                scope.launch { drawerState.close() }
                                if (profile.protocol == RemoteProtocol.SSH) {
                                    vm.openSshTerminal(profile)
                                } else {
                                    vm.openRemoteFiles(profile)
                                }
                            },
                            icon = {
                                Icon(
                                    when (profile.protocol) {
                                        RemoteProtocol.SSH -> Icons.Outlined.Terminal
                                        RemoteProtocol.ADB_WIFI -> Icons.Outlined.Usb
                                        else -> Icons.Outlined.Cloud
                                    },
                                    null,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            badge = {
                                Text(
                                    when (profile.protocol) {
                                        RemoteProtocol.SSH -> "SSH"
                                        RemoteProtocol.ADB_WIFI -> "ADB"
                                        else -> profile.protocol.name.take(4)
                                    },
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }

                    NavigationDrawerItem(
                        label = { Text("Стриминг (Wi-Fi / ADB / HTTP)") },
                        selected = false,
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.navigateScreen(ScreenRoute.FtpServer)
                        },
                        icon = { Icon(Icons.Outlined.WifiTethering, null) },
                        badge = {
                            if (ftpRuntime.isRunning) {
                                Badge(containerColor = MaterialTheme.colorScheme.tertiary) {
                                    Text(if (ftpRuntime.useRoot) "ROOT" else "ON")
                                }
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    DrawerSectionTitle("Закладки")

                    bookmarks.forEach { bm ->
                        NavigationDrawerItem(
                            label = { Text(bm.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            selected = false,
                            onClick = {
                                scope.launch { drawerState.close() }
                                vm.openLocationInActiveTab(bm.location)
                            },
                            icon = { Icon(Icons.Outlined.BookmarkBorder, null) },
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    NavigationDrawerItem(
                        label = { Text("Настройки") },
                        selected = false,
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.navigateScreen(ScreenRoute.Settings)
                        },
                        icon = { Icon(Icons.Outlined.Settings, null) },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                if (selectedPaths.isNotEmpty()) {
                    SelectionTopBar(
                        selectedCount = selectedPaths.size,
                        selectedItems = vm.getSelectedItems(),
                        isChmodCapable = canChmodInActiveTab,
                        isRemoteOrRoot = activeTab.location !is FileLocation.Local,
                        onClear = { vm.clearSelection() },
                        onSelectAll = { vm.selectAllInActiveTab() },
                        onInvertSelection = { vm.invertSelectionInActiveTab() },
                        onCopy = { vm.copyToClipboard(vm.getSelectedItems(), ClipboardOperation.COPY) },
                        onCut = { vm.copyToClipboard(vm.getSelectedItems(), ClipboardOperation.MOVE) },
                        onDelete = {
                            val items = vm.getSelectedItems()
                            if (settings.confirmDelete) deleteTargets = items else vm.deleteItems(items)
                        },
                        onRename = { renameTarget = vm.getSelectedItems().firstOrNull() },
                        onBatchRename = { batchRenameTargets = vm.getSelectedItems() },
                        onSendToTab = { transferTabTargets = vm.getSelectedItems() },
                        onDownloadLocal = { vm.downloadToLocalDownloads(vm.getSelectedItems()) },
                        onCompress = { compressTargets = vm.getSelectedItems() },
                        onPermissions = { permTarget = vm.getSelectedItems().firstOrNull() },
                        onProperties = { propsTarget = vm.getSelectedItems().firstOrNull() }
                    )
                } else {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Меню")
                            }
                        },
                        title = {
                            if (activeTab.isSearchActive) {
                                OutlinedTextField(
                                    value = activeTab.searchQuery,
                                    onValueChange = { vm.setSearchQuery(it) },
                                    placeholder = { Text("Фильтр в папке...") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                Column {
                                    Text(
                                        activeTab.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val subtitle = buildString {
                                        val dirs = visibleItems.count { it.isDirectory }
                                        val files = visibleItems.size - dirs
                                        append("Папок: $dirs • Файлов: $files")
                                        contentState.storageStats?.takeIf { it.totalBytes > 0L }?.let { st ->
                                            append(" • свободно ${FormatUtils.formatSize(st.freeBytes)}")
                                        }
                                    }
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        },
                        actions = {
                            if (activeTab.isSearchActive) {
                                IconButton(onClick = { vm.setSearchActive(false) }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Закрыть поиск")
                                }
                            } else {
                                IconButton(onClick = { vm.setSearchActive(true) }) {
                                    Icon(Icons.Outlined.Search, contentDescription = "Поиск")
                                }
                                Box {
                                    IconButton(onClick = { showCreateMenu = true }) {
                                        Icon(Icons.Outlined.Add, contentDescription = "Создать")
                                    }
                                    DropdownMenu(
                                        expanded = showCreateMenu,
                                        onDismissRequest = { showCreateMenu = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Новая папка") },
                                            leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null) },
                                            onClick = {
                                                showCreateMenu = false
                                                showCreateFolderDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Новый файл") },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.NoteAdd, null) },
                                            onClick = {
                                                showCreateMenu = false
                                                showCreateFileDialog = true
                                            }
                                        )
                                        if (activeTab.location is FileLocation.Root ||
                                            activeTab.location is FileLocation.Local ||
                                            activeRemoteProfile?.protocol == RemoteProtocol.SFTP ||
                                            activeRemoteProfile?.protocol == RemoteProtocol.ADB_WIFI
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Символическая ссылка") },
                                                leadingIcon = { Icon(Icons.Outlined.Link, null) },
                                                onClick = {
                                                    showCreateMenu = false
                                                    showCreateSymlinkDialog = true
                                                }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Загрузить файлы сюда...") },
                                            leadingIcon = { Icon(Icons.Outlined.UploadFile, null) },
                                            onClick = {
                                                showCreateMenu = false
                                                importPicker.launch(arrayOf("*/*"))
                                            }
                                        )
                                    }
                                }
                                Box {
                                    IconButton(onClick = { showMoreTopMenu = true }) {
                                        Icon(Icons.Outlined.MoreVert, contentDescription = "Ещё")
                                    }
                                    DropdownMenu(
                                        expanded = showMoreTopMenu,
                                        onDismissRequest = { showMoreTopMenu = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Сортировка и скрытые") },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, null) },
                                            onClick = {
                                                showMoreTopMenu = false
                                                showSortDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(if (isGridMode) "Вид: Список" else "Вид: Сетка") },
                                            leadingIcon = {
                                                Icon(
                                                    if (isGridMode) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                                                    null
                                                )
                                            },
                                            onClick = {
                                                showMoreTopMenu = false
                                                vm.toggleGridMode()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Перейти к пути") },
                                            leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                            onClick = {
                                                showMoreTopMenu = false
                                                showGoToPathDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Анализ места в папке") },
                                            leadingIcon = { Icon(Icons.Outlined.PieChart, null) },
                                            onClick = {
                                                showMoreTopMenu = false
                                                vm.analyzeActiveFolder()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Синхронизировать с...") },
                                            leadingIcon = { Icon(Icons.Outlined.Sync, null) },
                                            onClick = {
                                                showMoreTopMenu = false
                                                showSyncPicker = true
                                            }
                                        )
                                        if (activeTab.location is FileLocation.Local || activeTab.location is FileLocation.Root) {
                                            DropdownMenuItem(
                                                text = { Text("Стримить папку (Wi-Fi / ADB)") },
                                                leadingIcon = { Icon(Icons.Outlined.WifiTethering, null) },
                                                onClick = {
                                                    showMoreTopMenu = false
                                                    vm.streamDirectoryOverWifiAdb(activeTab.location)
                                                }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Добавить в закладки") },
                                            leadingIcon = { Icon(Icons.Outlined.BookmarkBorder, null) },
                                            onClick = {
                                                showMoreTopMenu = false
                                                vm.addCurrentToBookmarks()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Обновить") },
                                            leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                            onClick = {
                                                showMoreTopMenu = false
                                                vm.refreshActiveTab()
                                            }
                                        )
                                        if (activeRemoteProfile != null &&
                                            (activeRemoteProfile.protocol == RemoteProtocol.SFTP ||
                                                activeRemoteProfile.protocol == RemoteProtocol.SSH)
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Открыть SSH-терминал") },
                                                leadingIcon = { Icon(Icons.Outlined.Terminal, null) },
                                                onClick = {
                                                    showMoreTopMenu = false
                                                    vm.openSshTerminal(activeRemoteProfile)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
            },
            bottomBar = {
                clipboard?.let { clip ->
                    ClipboardBottomBar(
                        count = clip.items.size,
                        operation = clip.operation,
                        onPaste = { vm.pasteClipboardHere() },
                        onClear = { vm.clearClipboard() }
                    )
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                TabStrip(
                    tabs = tabs,
                    profiles = profiles,
                    activeIndex = activeTabIndex,
                    onSelect = { vm.selectTab(it) },
                    onClose = { vm.closeTab(it) },
                    onAddTab = { showNewTabDialog = true }
                )

                BreadcrumbBar(
                    location = activeTab.location,
                    onNavigate = { vm.navigateInto(it) },
                    onEditPath = { showGoToPathDialog = true }
                )

                if (contentState.isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (activeTab.location is FileLocation.Local && !hasAllFilesAccess) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Выдайте доступ ко всем файлам для записи и просмотра всех папок.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = {
                                context.startActivity(FileOpenHelper.buildAllFilesPermissionIntent(context))
                            }) {
                                Text("Разрешить")
                            }
                        }
                    }
                }

                when {
                    contentState.error != null -> {
                        ErrorStateView(
                            message = contentState.error,
                            isRoot = activeTab.location is FileLocation.Root,
                            onRetry = {
                                if (activeTab.location is FileLocation.Root) {
                                    vm.requestRootCheck()
                                } else {
                                    vm.refreshActiveTab()
                                }
                            }
                        )
                    }
                    !contentState.isLoading && visibleItems.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (activeTab.searchQuery.isNotBlank()) "Ничего не найдено" else "Папка пуста",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    isGridMode -> {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 104.dp),
                            contentPadding = PaddingValues(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(visibleItems, key = { it.path }) { item ->
                                FileGridCell(
                                    item = item,
                                    selected = item.path in selectedPaths,
                                    onClick = {
                                        if (selectedPaths.isNotEmpty()) vm.toggleSelection(item.path)
                                        else vm.openFileItem(item)
                                    },
                                    onLongClick = { vm.toggleSelection(item.path) }
                                )
                            }
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 16.dp)
                        ) {
                            items(visibleItems, key = { it.path }) { item ->
                                FileListRow(
                                    item = item,
                                    selected = item.path in selectedPaths,
                                    selectionMode = selectedPaths.isNotEmpty(),
                                    canChmod = canChmodInActiveTab,
                                    isRemoteOrRoot = activeTab.location !is FileLocation.Local,
                                    onClick = {
                                        if (selectedPaths.isNotEmpty()) vm.toggleSelection(item.path)
                                        else vm.openFileItem(item)
                                    },
                                    onLongClick = { vm.toggleSelection(item.path) },
                                    onToggleSelect = { vm.toggleSelection(item.path) },
                                    onCopy = { vm.copyToClipboard(listOf(item), ClipboardOperation.COPY) },
                                    onCut = { vm.copyToClipboard(listOf(item), ClipboardOperation.MOVE) },
                                    onSendToTab = { transferTabTargets = listOf(item) },
                                    onDownloadLocal = { vm.downloadToLocalDownloads(listOf(item)) },
                                    onDelete = {
                                        if (settings.confirmDelete) deleteTargets = listOf(item)
                                        else vm.deleteItems(listOf(item))
                                    },
                                    onRename = { renameTarget = item },
                                    onOpenAsText = { vm.openAsText(item) },
                                    onCompress = { compressTargets = listOf(item) },
                                    onExtract = { vm.extractArchive(item) },
                                    onPermissions = { permTarget = item },
                                    onBookmark = { vm.addItemToBookmarks(item) },
                                    onShare = { vm.shareFileItem(item) },
                                    onProperties = { propsTarget = item }
                                )
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                    thickness = 0.5.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateFolderDialog) {
        TextInputDialog(
            title = "Новая папка",
            label = "Имя папки",
            confirmText = "Создать",
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = {
                showCreateFolderDialog = false
                vm.createFolder(it)
            }
        )
    }

    if (showCreateFileDialog) {
        TextInputDialog(
            title = "Новый файл",
            label = "Имя файла",
            confirmText = "Создать",
            onDismiss = { showCreateFileDialog = false },
            onConfirm = {
                showCreateFileDialog = false
                vm.createFile(it)
            }
        )
    }

    if (showCreateSymlinkDialog) {
        CreateSymlinkDialog(
            onDismiss = { showCreateSymlinkDialog = false },
            onConfirm = { linkName, targetPath ->
                showCreateSymlinkDialog = false
                vm.createSymlink(linkName, targetPath)
            }
        )
    }

    renameTarget?.let { target ->
        TextInputDialog(
            title = "Переименовать",
            label = "Новое имя",
            initialValue = target.name,
            confirmText = "Сохранить",
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                renameTarget = null
                vm.renameItem(target, newName)
            }
        )
    }

    batchRenameTargets?.let { targets ->
        BatchRenameDialog(
            items = targets,
            onDismiss = { batchRenameTargets = null },
            onApply = { prefix, suffix, find, replace, addIdx ->
                batchRenameTargets = null
                vm.batchRenameItems(targets, prefix, suffix, find, replace, addIdx)
            }
        )
    }

    transferTabTargets?.let { targets ->
        TransferToTabDialog(
            tabs = tabs,
            activeTabId = activeTab.id,
            itemCount = targets.size,
            onTransfer = { dstLoc, isMove ->
                transferTabTargets = null
                vm.transferToLocation(
                    targets,
                    if (isMove) ClipboardOperation.MOVE else ClipboardOperation.COPY,
                    dstLoc
                )
            },
            onDismiss = { transferTabTargets = null }
        )
    }

    deleteTargets?.let { targets ->
        DeleteConfirmDialog(
            items = targets,
            onDismiss = { deleteTargets = null },
            onConfirm = {
                deleteTargets = null
                vm.deleteItems(targets)
            }
        )
    }

    compressTargets?.let { targets ->
        val defaultZip = if (targets.size == 1) "${targets.first().name}.zip" else "archive.zip"
        TextInputDialog(
            title = "Создать ZIP-архив",
            label = "Имя архива",
            initialValue = defaultZip,
            confirmText = "Сжать",
            onDismiss = { compressTargets = null },
            onConfirm = { zipName ->
                compressTargets = null
                vm.compressItems(targets, zipName)
            }
        )
    }

    if (showGoToPathDialog) {
        TextInputDialog(
            title = "Перейти по пути",
            label = "Путь",
            initialValue = activeTab.location.path,
            confirmText = "Открыть",
            onDismiss = { showGoToPathDialog = false },
            onConfirm = { path ->
                showGoToPathDialog = false
                vm.navigateInto(path)
            }
        )
    }

    if (showSortDialog) {
        SortDialog(
            current = settings.sortConfig,
            onDismiss = { showSortDialog = false },
            onApply = { cfg ->
                showSortDialog = false
                vm.updateSortConfig { cfg }
            }
        )
    }

    permTarget?.let { target ->
        val supportsOwner = activeTab.location is FileLocation.Root ||
            activeRemoteProfile?.protocol == RemoteProtocol.SFTP ||
            activeRemoteProfile?.protocol == RemoteProtocol.ADB_WIFI
        PermissionsDialog(
            item = target,
            supportsOwnerAndRecursive = supportsOwner,
            onDismiss = { permTarget = null },
            onApply = { octal, owner, group, rec ->
                permTarget = null
                vm.changePermissions(target, octal, owner, group, rec)
            }
        )
    }

    propsTarget?.let { target ->
        PropertiesDialog(
            item = target,
            location = activeTab.location,
            onComputeHashes = { item, loc -> vm.computeFileHashes(item, loc) },
            onDismiss = { propsTarget = null }
        )
    }

    if (showNewTabDialog) {
        NewTabDialog(
            profiles = profiles,
            onSelectLocation = { loc, title ->
                showNewTabDialog = false
                vm.openNewTab(loc, title)
            },
            onOpenNetworkManager = {
                showNewTabDialog = false
                vm.navigateScreen(ScreenRoute.Network)
            },
            onDismiss = { showNewTabDialog = false }
        )
    }

    if (showSyncPicker) {
        SyncTargetPickerDialog(
            tabs = tabs,
            activeTabId = activeTab.id,
            bookmarks = bookmarks,
            onSelectTarget = { targetLoc ->
                showSyncPicker = false
                vm.scanSyncWithLocation(targetLoc)
            },
            onDismiss = { showSyncPicker = false }
        )
    }

    folderUsage?.let { entries ->
        FolderUsageDialog(
            entries = entries,
            onNavigateInto = { item ->
                vm.dismissFolderUsage()
                if (item.isDirectory) vm.navigateInto(item.path)
            },
            onDismiss = { vm.dismissFolderUsage() }
        )
    }

    syncPreview?.let { (srcLoc, dstLoc, candidates) ->
        SyncPreviewDialog(
            sourceLocation = srcLoc,
            targetLocation = dstLoc,
            candidates = candidates,
            onStartSync = { selected -> vm.executeSyncPreview(selected) },
            onDismiss = { vm.dismissSyncPreview() }
        )
    }

    transferProgress?.let { prog ->
        TransferProgressDialog(
            progress = prog,
            onCancel = { vm.cancelActiveOperation() }
        )
    }

    activeConflict?.let { conflict ->
        FileConflictDialog(
            conflict = conflict,
            onDecision = { dec -> vm.submitConflictDecision(dec) }
        )
    }
}

@Composable
private fun DrawerSectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(
    selectedCount: Int,
    selectedItems: List<FileItem>,
    isChmodCapable: Boolean,
    isRemoteOrRoot: Boolean,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit,
    onBatchRename: () -> Unit,
    onSendToTab: () -> Unit,
    onDownloadLocal: () -> Unit,
    onCompress: () -> Unit,
    onPermissions: () -> Unit,
    onProperties: () -> Unit
) {
    var moreOpen by remember { mutableStateOf(false) }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        navigationIcon = {
            IconButton(onClick = onClear) {
                Icon(Icons.Outlined.Close, contentDescription = "Сбросить выделение")
            }
        },
        title = { Text("Выбрано: $selectedCount") },
        actions = {
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Outlined.SelectAll, contentDescription = "Выбрать все")
            }
            IconButton(onClick = onCopy) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать")
            }
            IconButton(onClick = onCut) {
                Icon(Icons.Outlined.ContentCut, contentDescription = "Вырезать")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "Удалить")
            }
            Box {
                IconButton(onClick = { moreOpen = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "Ещё")
                }
                DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Инвертировать выделение") },
                        onClick = {
                            moreOpen = false
                            onInvertSelection()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Отправить во вкладку...") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null) },
                        onClick = {
                            moreOpen = false
                            onSendToTab()
                        }
                    )
                    if (isRemoteOrRoot) {
                        DropdownMenuItem(
                            text = { Text("Скачать в Загрузки") },
                            leadingIcon = { Icon(Icons.Outlined.Download, null) },
                            onClick = {
                                moreOpen = false
                                onDownloadLocal()
                            }
                        )
                    }
                    if (selectedItems.size == 1) {
                        DropdownMenuItem(
                            text = { Text("Переименовать") },
                            onClick = {
                                moreOpen = false
                                onRename()
                            }
                        )
                    }
                    if (selectedItems.size > 1) {
                        DropdownMenuItem(
                            text = { Text("Групповое переименование") },
                            onClick = {
                                moreOpen = false
                                onBatchRename()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Сжать в ZIP") },
                        onClick = {
                            moreOpen = false
                            onCompress()
                        }
                    )
                    if (selectedItems.size == 1 && isChmodCapable) {
                        DropdownMenuItem(
                            text = { Text("Права доступа (chmod)") },
                            onClick = {
                                moreOpen = false
                                onPermissions()
                            }
                        )
                    }
                    if (selectedItems.size == 1) {
                        DropdownMenuItem(
                            text = { Text("Свойства") },
                            onClick = {
                                moreOpen = false
                                onProperties()
                            }
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun TabStrip(
    tabs: List<com.ayuware.filemanager.model.BrowserTab>,
    profiles: List<RemoteProfile>,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onAddTab: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabs.forEachIndexed { idx, tab ->
                val isActive = idx == activeIndex
                val bg = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
                val fg = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                val icon = when (val loc = tab.location) {
                    is FileLocation.Local -> Icons.Outlined.PhoneAndroid
                    is FileLocation.Root -> Icons.Outlined.Security
                    is FileLocation.Remote -> {
                        val prof = profiles.firstOrNull { it.id == loc.profileId }
                        if (prof?.protocol == RemoteProtocol.ADB_WIFI) Icons.Outlined.Usb else Icons.Outlined.Cloud
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(bg)
                        .clickable { onSelect(idx) }
                        .padding(start = 10.dp, end = if (tabs.size > 1) 4.dp else 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(icon, null, tint = fg, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        tab.title,
                        color = fg,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                    if (tabs.size > 1) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = "Закрыть вкладку",
                            tint = fg,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { onClose(idx) }
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable { onAddTab() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Новая вкладка", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun BreadcrumbBar(
    location: FileLocation,
    onNavigate: (String) -> Unit,
    onEditPath: () -> Unit
) {
    val norm = FormatUtils.normalizeUnixPath(location.path)
    val segments = remember(norm) {
        if (norm == "/") listOf("/" to "/")
        else {
            val parts = norm.split('/').filter { it.isNotEmpty() }
            buildList {
                add("/" to "/")
                var cur = ""
                for (p in parts) {
                    cur += "/$p"
                    add(p to cur)
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    segments.forEachIndexed { idx, (label, path) ->
                        if (idx > 0) {
                            Icon(
                                Icons.Outlined.ChevronRight,
                                null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val isLast = idx == segments.lastIndex
                        Text(
                            text = if (idx == 0 && location is FileLocation.Root) "root /" else label,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isLast) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onNavigate(path) }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
                IconButton(onClick = onEditPath, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.Edit,
                        contentDescription = "Ввести путь",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    item: FileItem,
    selected: Boolean,
    selectionMode: Boolean,
    canChmod: Boolean,
    isRemoteOrRoot: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onSendToTab: () -> Unit,
    onDownloadLocal: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit,
    onOpenAsText: () -> Unit,
    onCompress: () -> Unit,
    onExtract: () -> Unit,
    onPermissions: () -> Unit,
    onBookmark: () -> Unit,
    onShare: () -> Unit,
    onProperties: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.Transparent
    val category = remember(item) { FormatUtils.classify(item) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { onToggleSelect() },
            contentAlignment = Alignment.Center
        ) {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onToggleSelect() })
            } else {
                FileItemThumbnail(item, category)
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.isSymlink) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "→",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            val metaLine = buildString {
                if (item.isDirectory) {
                    append(if (item.isSymlink) "Ссылка" else "Папка")
                } else {
                    append(FormatUtils.formatSize(item.size))
                }
                if (item.lastModified > 0L) {
                    append(" • ")
                    append(FormatUtils.formatDate(item.lastModified))
                }
                if (item.sourceType != SourceType.LOCAL && !item.permissions.isNullOrBlank()) {
                    append(" • ")
                    append(item.permissions)
                    if (!item.owner.isNullOrBlank()) {
                        append(" ${item.owner}:${item.group ?: ""}")
                    }
                }
            }

            Text(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = "Действия",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                if (!item.isDirectory) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (category == FileCategory.APK && BuildConfig.CAN_INSTALL_APK) {
                                    "Установить APK"
                                } else {
                                    "Открыть"
                                }
                            )
                        },
                        onClick = { menuExpanded = false; onClick() }
                    )
                    DropdownMenuItem(
                        text = { Text("Открыть как текст") },
                        onClick = { menuExpanded = false; onOpenAsText() }
                    )
                } else {
                    DropdownMenuItem(
                        text = { Text("В закладки") },
                        onClick = { menuExpanded = false; onBookmark() }
                    )
                }
                if (isRemoteOrRoot) {
                    DropdownMenuItem(
                        text = { Text("Скачать в Загрузки") },
                        onClick = { menuExpanded = false; onDownloadLocal() }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Копировать") },
                    onClick = { menuExpanded = false; onCopy() }
                )
                DropdownMenuItem(
                    text = { Text("Вырезать") },
                    onClick = { menuExpanded = false; onCut() }
                )
                DropdownMenuItem(
                    text = { Text("Отправить во вкладку...") },
                    onClick = { menuExpanded = false; onSendToTab() }
                )
                DropdownMenuItem(
                    text = { Text("Переименовать") },
                    onClick = { menuExpanded = false; onRename() }
                )
                DropdownMenuItem(
                    text = { Text("Сжать в ZIP") },
                    onClick = { menuExpanded = false; onCompress() }
                )
                if (!item.isDirectory && FormatUtils.isExtractableArchive(item.name)) {
                    DropdownMenuItem(
                        text = { Text("Распаковать архив") },
                        onClick = { menuExpanded = false; onExtract() }
                    )
                }
                if (canChmod) {
                    DropdownMenuItem(
                        text = { Text("Права доступа (chmod)") },
                        onClick = { menuExpanded = false; onPermissions() }
                    )
                }
                if (!item.isDirectory) {
                    DropdownMenuItem(
                        text = { Text("Поделиться") },
                        onClick = { menuExpanded = false; onShare() }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Свойства") },
                    onClick = { menuExpanded = false; onProperties() }
                )
                DropdownMenuItem(
                    text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                    onClick = { menuExpanded = false; onDelete() }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridCell(
    item: FileItem,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val category = remember(item) { FormatUtils.classify(item) }
    val bg = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            FileItemThumbnail(item, category)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            item.name,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun FileItemThumbnail(item: FileItem, category: FileCategory) {
    if (category == FileCategory.IMAGE && item.sourceType == SourceType.LOCAL) {
        AsyncImage(
            model = File(item.path),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
        )
        return
    }
    val (icon, tint) = when (category) {
        FileCategory.FOLDER -> Icons.Outlined.Folder to AyuColors.Folder
        FileCategory.IMAGE -> Icons.Outlined.Image to AyuColors.MediaAccent
        FileCategory.VIDEO -> Icons.Outlined.VideoFile to AyuColors.MediaAccent
        FileCategory.AUDIO -> Icons.Outlined.AudioFile to AyuColors.FtpAccent
        FileCategory.ARCHIVE -> Icons.Outlined.FolderZip to AyuColors.ArchiveAccent
        FileCategory.APK -> Icons.Outlined.Android to AyuColors.ApkAccent
        FileCategory.TEXT_CODE -> Icons.Outlined.Code to AyuColors.CodeAccent
        FileCategory.PDF_DOC -> Icons.Outlined.Description to AyuColors.FtpAccent
        FileCategory.BINARY -> Icons.AutoMirrored.Outlined.InsertDriveFile to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun ClipboardBottomBar(
    count: Int,
    operation: ClipboardOperation,
    onPaste: () -> Unit,
    onClear: () -> Unit
) {
    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (operation == ClipboardOperation.COPY) {
                    "Копировать: $count"
                } else {
                    "Переместить: $count"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onPaste) {
                    Icon(Icons.Outlined.ContentPaste, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Вставить сюда")
                }
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = onClear) {
                    Icon(Icons.Outlined.Close, contentDescription = "Очистить буфер")
                }
            }
        }
    }
}

@Composable
private fun ErrorStateView(
    message: String,
    isRoot: Boolean,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            message,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(14.dp))
        OutlinedButton(onClick = onRetry) {
            Text(if (isRoot) "Запросить Root и повторить" else "Повторить")
        }
    }
}
