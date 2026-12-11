package com.ayuware.filemanager.ui

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ayuware.filemanager.AyuFilesApp
import com.ayuware.filemanager.data.fs.FtpFileSystem
import com.ayuware.filemanager.data.fs.SftpFileSystem
import com.ayuware.filemanager.data.fs.StorageStats
import com.ayuware.filemanager.data.ssh.SshTerminalSession
import com.ayuware.filemanager.model.AppSettings
import com.ayuware.filemanager.model.Bookmark
import com.ayuware.filemanager.model.BrowserTab
import com.ayuware.filemanager.model.ClipboardItem
import com.ayuware.filemanager.model.ClipboardOperation
import com.ayuware.filemanager.model.ClipboardState
import com.ayuware.filemanager.model.FileCategory
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.FtpServerConfig
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SortConfig
import com.ayuware.filemanager.model.SortField
import com.ayuware.filemanager.model.ThemeMode
import com.ayuware.filemanager.model.TransferProgress
import com.ayuware.filemanager.service.FtpServerService
import com.ayuware.filemanager.util.FileOpenHelper
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

sealed interface ScreenRoute {
    data object Browser : ScreenRoute
    data object Network : ScreenRoute
    data class SshTerminal(val profileId: String) : ScreenRoute
    data object FtpServer : ScreenRoute
    data class TextEditor(val item: FileItem, val location: FileLocation) : ScreenRoute
    data class ImageViewer(val item: FileItem, val location: FileLocation) : ScreenRoute
    data object Settings : ScreenRoute
}

data class TabContentState(
    val items: List<FileItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    val storageStats: StorageStats? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as AyuFilesApp).container
    private val prefs = container.prefs
    private val registry = container.fsRegistry
    private val transferEngine = container.transferEngine

    val settings: StateFlow<AppSettings> = prefs.settings
    val profiles: StateFlow<List<RemoteProfile>> = prefs.profiles
    val bookmarks: StateFlow<List<Bookmark>> = prefs.bookmarks
    val ftpServerConfig: StateFlow<FtpServerConfig> = prefs.ftpServerConfig
    val ftpServerRuntime = container.ftpServer.state

    private val _screenStack = MutableStateFlow<List<ScreenRoute>>(listOf(ScreenRoute.Browser))
    val currentScreen: StateFlow<ScreenRoute> = MutableStateFlow<ScreenRoute>(ScreenRoute.Browser).also { out ->
        viewModelScope.launch {
            _screenStack.collect { stack -> out.value = stack.lastOrNull() ?: ScreenRoute.Browser }
        }
    }

    private val initialTab = BrowserTab(
        title = "Память",
        location = FileLocation.Local("/storage/emulated/0")
    )

    private val _tabs = MutableStateFlow(listOf(initialTab))
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()

    private val _activeTabIndex = MutableStateFlow(0)
    val activeTabIndex: StateFlow<Int> = _activeTabIndex.asStateFlow()

    private val _tabContents = MutableStateFlow<Map<String, TabContentState>>(emptyMap())
    val tabContents: StateFlow<Map<String, TabContentState>> = _tabContents.asStateFlow()

    private val _selectedPaths = MutableStateFlow<Set<String>>(emptySet())
    val selectedPaths: StateFlow<Set<String>> = _selectedPaths.asStateFlow()

    private val _clipboard = MutableStateFlow<ClipboardState?>(null)
    val clipboard: StateFlow<ClipboardState?> = _clipboard.asStateFlow()

    private val _transferProgress = MutableStateFlow<TransferProgress?>(null)
    val transferProgress: StateFlow<TransferProgress?> = _transferProgress.asStateFlow()

    private val _rootGranted = MutableStateFlow(false)
    val rootGranted: StateFlow<Boolean> = _rootGranted.asStateFlow()

    private val _hasAllFilesAccess = MutableStateFlow(FileOpenHelper.hasAllFilesPermission())
    val hasAllFilesAccess: StateFlow<Boolean> = _hasAllFilesAccess.asStateFlow()

    private val _isGridMode = MutableStateFlow(false)
    val isGridMode: StateFlow<Boolean> = _isGridMode.asStateFlow()

    private val _sshSessions = mutableMapOf<String, SshTerminalSession>()
    private var activeOperationJob: Job? = null
    private val loadJobs = mutableMapOf<String, Job>()

    init {
        refreshPermissionsAndRoot()
        loadTab(initialTab)
    }

    fun refreshPermissionsAndRoot() {
        _hasAllFilesAccess.value = FileOpenHelper.hasAllFilesPermission()
        viewModelScope.launch(Dispatchers.IO) {
            _rootGranted.value = registry.root.isRootGranted()
        }
    }

    fun requestRootCheck() {
        viewModelScope.launch {
            val res = registry.root.ensureRoot()
            _rootGranted.value = res.isSuccess
            if (res.isSuccess) {
                showToast("Root-доступ подтверждён")
                refreshActiveTab()
            } else {
                showToast(res.exceptionOrNull()?.message ?: "Root не предоставлен")
            }
        }
    }

    fun activeTab(): BrowserTab {
        val list = _tabs.value
        val idx = _activeTabIndex.value.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        return list[idx]
    }

    fun navigateScreen(route: ScreenRoute) {
        if (_screenStack.value.lastOrNull() == route) return
        _screenStack.value = _screenStack.value + route
    }

    fun navigateBackScreen(): Boolean {
        val stack = _screenStack.value
        if (stack.size > 1) {
            _screenStack.value = stack.dropLast(1)
            return true
        }
        return false
    }

    fun resetToBrowser() {
        _screenStack.value = listOf(ScreenRoute.Browser)
    }

    fun selectTab(index: Int) {
        if (index in _tabs.value.indices) {
            _activeTabIndex.value = index
            _selectedPaths.value = emptySet()
            val tab = _tabs.value[index]
            if (!_tabContents.value.containsKey(tab.id)) {
                loadTab(tab)
            }
        }
    }

    fun openNewTab(location: FileLocation, title: String? = null) {
        val resolvedTitle = title ?: titleForLocation(location)
        val newTab = BrowserTab(title = resolvedTitle, location = location)
        val updated = _tabs.value + newTab
        _tabs.value = updated
        _activeTabIndex.value = updated.lastIndex
        _selectedPaths.value = emptySet()
        resetToBrowser()
        loadTab(newTab)
    }

    fun closeTab(index: Int) {
        val list = _tabs.value
        if (list.size <= 1 || index !in list.indices) return
        val removed = list[index]
        loadJobs.remove(removed.id)?.cancel()
        _tabContents.value = _tabContents.value - removed.id
        val updated = list.toMutableList().apply { removeAt(index) }
        _tabs.value = updated
        val currentIdx = _activeTabIndex.value
        _activeTabIndex.value = when {
            currentIdx >= updated.size -> updated.lastIndex
            currentIdx > index -> currentIdx - 1
            else -> currentIdx
        }
        _selectedPaths.value = emptySet()
    }

    fun openLocationInActiveTab(location: FileLocation, customTitle: String? = null) {
        val current = activeTab()
        val updatedTab = current.copy(
            title = customTitle ?: titleForLocation(location),
            location = location,
            backStack = emptyList(),
            searchQuery = "",
            isSearchActive = false
        )
        replaceTab(updatedTab)
        resetToBrowser()
        loadTab(updatedTab)
    }

    fun navigateInto(path: String) {
        val current = activeTab()
        val normalized = FormatUtils.normalizeUnixPath(path)
        if (normalized == FormatUtils.normalizeUnixPath(current.location.path)) return
        val newLoc = when (val loc = current.location) {
            is FileLocation.Local -> FileLocation.Local(normalized)
            is FileLocation.Root -> FileLocation.Root(normalized)
            is FileLocation.Remote -> loc.copy(path = normalized)
        }
        val updated = current.copy(
            location = newLoc,
            backStack = current.backStack + current.location.path,
            searchQuery = "",
            isSearchActive = false
        )
        replaceTab(updated)
        _selectedPaths.value = emptySet()
        loadTab(updated)
    }

    fun navigateUpOrBack(): Boolean {
        if (_selectedPaths.value.isNotEmpty()) {
            _selectedPaths.value = emptySet()
            return true
        }
        val current = activeTab()
        if (current.isSearchActive) {
            setSearchActive(false)
            return true
        }
        val curPath = FormatUtils.normalizeUnixPath(current.location.path)
        if (curPath != "/") {
            val parent = FormatUtils.parentUnixPath(curPath)
            val newLoc = when (val loc = current.location) {
                is FileLocation.Local -> FileLocation.Local(parent)
                is FileLocation.Root -> FileLocation.Root(parent)
                is FileLocation.Remote -> loc.copy(path = parent)
            }
            val updated = current.copy(
                location = newLoc,
                backStack = if (current.backStack.isNotEmpty()) current.backStack.dropLast(1) else emptyList()
            )
            replaceTab(updated)
            loadTab(updated)
            return true
        }
        return false
    }

    fun refreshActiveTab() {
        loadTab(activeTab())
    }

    private fun replaceTab(tab: BrowserTab) {
        _tabs.value = _tabs.value.map { if (it.id == tab.id) tab else it }
    }

    fun setSearchActive(active: Boolean) {
        val current = activeTab()
        replaceTab(
            current.copy(
                isSearchActive = active,
                searchQuery = if (active) current.searchQuery else ""
            )
        )
    }

    fun setSearchQuery(query: String) {
        val current = activeTab()
        replaceTab(current.copy(searchQuery = query))
    }

    fun toggleGridMode() {
        _isGridMode.value = !_isGridMode.value
    }

    private fun loadTab(tab: BrowserTab) {
        loadJobs[tab.id]?.cancel()
        val prev = _tabContents.value[tab.id] ?: TabContentState()
        _tabContents.value = _tabContents.value + (tab.id to prev.copy(isLoading = true, error = null))

        loadJobs[tab.id] = viewModelScope.launch {
            try {
                if (tab.location is FileLocation.Root) {
                    val rootCheck = registry.root.ensureRoot()
                    _rootGranted.value = rootCheck.isSuccess
                }
                val backend = registry.getBackend(tab.location)
                val result = backend.list(tab.location.path)
                val stats = backend.getStorageStats(tab.location.path)
                result.onSuccess { list ->
                    _tabContents.value = _tabContents.value + (
                        tab.id to TabContentState(
                            items = list,
                            isLoading = false,
                            error = null,
                            storageStats = stats
                        )
                    )
                }.onFailure { err ->
                    _tabContents.value = _tabContents.value + (
                        tab.id to TabContentState(
                            items = emptyList(),
                            isLoading = false,
                            error = err.message ?: "Ошибка чтения каталога",
                            storageStats = stats
                        )
                    )
                }
            } catch (e: Exception) {
                _tabContents.value = _tabContents.value + (
                    tab.id to TabContentState(
                        items = emptyList(),
                        isLoading = false,
                        error = e.message ?: "Ошибка подключения"
                    )
                )
            }
        }
    }

    fun getSortedFilteredItems(tab: BrowserTab, items: List<FileItem>, sort: SortConfig): List<FileItem> {
        val filtered = items.filter { item ->
            (sort.showHidden || !item.isHidden) &&
                (tab.searchQuery.isBlank() || item.name.contains(tab.searchQuery, ignoreCase = true))
        }
        val baseComparator = when (sort.field) {
            SortField.NAME -> compareBy<FileItem> { it.name.lowercase(Locale.getDefault()) }
            SortField.SIZE -> compareBy<FileItem> { it.size }.thenBy { it.name.lowercase(Locale.getDefault()) }
            SortField.DATE -> compareBy<FileItem> { it.lastModified }.thenBy { it.name.lowercase(Locale.getDefault()) }
            SortField.TYPE -> compareBy<FileItem> { FormatUtils.getExtension(it.name) }.thenBy { it.name.lowercase(Locale.getDefault()) }
        }
        val directed = if (sort.ascending) baseComparator else baseComparator.reversed()
        return if (sort.foldersFirst) {
            filtered.sortedWith(compareBy<FileItem> { !it.isDirectory }.then(directed))
        } else {
            filtered.sortedWith(directed)
        }
    }

    fun toggleSelection(path: String) {
        val cur = _selectedPaths.value
        _selectedPaths.value = if (path in cur) cur - path else cur + path
    }

    fun selectAllInActiveTab() {
        val tab = activeTab()
        val raw = _tabContents.value[tab.id]?.items.orEmpty()
        val visible = getSortedFilteredItems(tab, raw, settings.value.sortConfig)
        _selectedPaths.value = visible.map { it.path }.toSet()
    }

    fun clearSelection() {
        _selectedPaths.value = emptySet()
    }

    fun getSelectedItems(): List<FileItem> {
        val tab = activeTab()
        val selected = _selectedPaths.value
        return _tabContents.value[tab.id]?.items.orEmpty().filter { it.path in selected }
    }

    fun openFileItem(item: FileItem) {
        if (item.isDirectory) {
            navigateInto(item.path)
            return
        }
        val loc = activeTab().location
        val category = FormatUtils.classify(item)
        when (category) {
            FileCategory.TEXT_CODE -> navigateScreen(ScreenRoute.TextEditor(item, loc))
            FileCategory.IMAGE -> navigateScreen(ScreenRoute.ImageViewer(item, loc))
            else -> openExternalFile(item, loc, isApk = category == FileCategory.APK)
        }
    }

    fun openAsText(item: FileItem) {
        navigateScreen(ScreenRoute.TextEditor(item, activeTab().location))
    }

    private fun openExternalFile(item: FileItem, loc: FileLocation, isApk: Boolean) {
        val context = getApplication<Application>()
        if (loc is FileLocation.Local) {
            val file = File(item.path)
            val res = if (isApk) {
                FileOpenHelper.installApk(context, file)
            } else {
                FileOpenHelper.openFileWithSystem(context, file, FormatUtils.guessMimeType(item.name))
            }
            res.onFailure { showToast(it.message ?: "Не удалось открыть файл") }
            return
        }

        // For Root/SFTP/FTP files: copy to app cache first with progress
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            try {
                val cachedFile = cacheFileToTemp(item, loc, "Открытие файла")
                val res = if (isApk) {
                    FileOpenHelper.installApk(context, cachedFile)
                } else {
                    FileOpenHelper.openFileWithSystem(context, cachedFile, FormatUtils.guessMimeType(item.name))
                }
                res.onFailure { showToast(it.message ?: "Не удалось открыть файл") }
            } catch (e: Exception) {
                showToast(e.message ?: "Ошибка загрузки файла")
            } finally {
                _transferProgress.value = null
            }
        }
    }

    fun shareFileItem(item: FileItem) {
        val context = getApplication<Application>()
        val loc = activeTab().location
        if (loc is FileLocation.Local) {
            FileOpenHelper.shareFile(context, File(item.path), FormatUtils.guessMimeType(item.name))
                .onFailure { showToast(it.message ?: "Ошибка отправки") }
            return
        }
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            try {
                val cached = cacheFileToTemp(item, loc, "Подготовка файла")
                FileOpenHelper.shareFile(context, cached, FormatUtils.guessMimeType(item.name))
                    .onFailure { showToast(it.message ?: "Ошибка отправки") }
            } catch (e: Exception) {
                showToast(e.message ?: "Ошибка")
            } finally {
                _transferProgress.value = null
            }
        }
    }

    private suspend fun cacheFileToTemp(item: FileItem, loc: FileLocation, title: String): File =
        withContext(Dispatchers.IO) {
            val context = getApplication<Application>()
            val cacheDir = File(context.cacheDir, "preview_cache").apply { mkdirs() }
            val outFile = File(cacheDir, item.name)
            val backend = registry.getBackend(loc)
            val total = item.size
            var done = 0L
            _transferProgress.value = TransferProgress(
                title = title,
                currentFile = item.name,
                bytesTotal = total,
                itemsTotal = 1,
                isIndeterminate = total <= 0L
            )
            backend.openInputStream(item.path).getOrThrow().use { input ->
                outFile.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        _transferProgress.value = TransferProgress(
                            title = title,
                            currentFile = item.name,
                            bytesDone = done,
                            bytesTotal = total,
                            itemsTotal = 1,
                            isIndeterminate = total <= 0L
                        )
                    }
                }
            }
            outFile
        }

    fun copyToClipboard(items: List<FileItem>, operation: ClipboardOperation) {
        if (items.isEmpty()) return
        val loc = activeTab().location
        _clipboard.value = ClipboardState(
            operation = operation,
            items = items.map { ClipboardItem(it, loc) }
        )
        _selectedPaths.value = emptySet()
        val label = if (operation == ClipboardOperation.COPY) "Скопировано" else "Вырезано"
        showToast("$label объектов: ${items.size}")
    }

    fun clearClipboard() {
        _clipboard.value = null
    }

    fun pasteClipboardHere() {
        val clip = _clipboard.value ?: return
        val targetLoc = activeTab().location
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            _transferProgress.value = TransferProgress(
                title = if (clip.operation == ClipboardOperation.COPY) "Копирование" else "Перемещение",
                isIndeterminate = true
            )
            val res = transferEngine.transfer(clip.items, clip.operation, targetLoc) { prog ->
                _transferProgress.value = prog
            }
            _transferProgress.value = null
            res.onSuccess {
                if (clip.operation == ClipboardOperation.MOVE) {
                    _clipboard.value = null
                }
                showToast("Готово")
                refreshActiveTab()
            }.onFailure { err ->
                showToast(err.message ?: "Ошибка операции")
            }
        }
    }

    fun cancelActiveOperation() {
        activeOperationJob?.cancel()
        _transferProgress.value = null
        showToast("Операция отменена")
    }

    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val loc = activeTab().location
        viewModelScope.launch {
            val res = registry.getBackend(loc).createDirectory(loc.path, trimmed)
            res.onSuccess {
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Не удалось создать папку")
            }
        }
    }

    fun createFile(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val loc = activeTab().location
        viewModelScope.launch {
            val res = registry.getBackend(loc).createFile(loc.path, trimmed)
            res.onSuccess {
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Не удалось создать файл")
            }
        }
    }

    fun renameItem(item: FileItem, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == item.name) return
        val loc = activeTab().location
        viewModelScope.launch {
            val res = registry.getBackend(loc).rename(item, trimmed)
            res.onSuccess {
                _selectedPaths.value = emptySet()
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Ошибка переименования")
            }
        }
    }

    fun deleteItems(items: List<FileItem>) {
        if (items.isEmpty()) return
        val loc = activeTab().location
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            _transferProgress.value = TransferProgress(
                title = "Удаление",
                currentFile = items.first().name,
                itemsTotal = items.size,
                isIndeterminate = true
            )
            val res = registry.getBackend(loc).delete(items) { currentName ->
                _transferProgress.value = TransferProgress(
                    title = "Удаление",
                    currentFile = currentName,
                    itemsTotal = items.size,
                    isIndeterminate = true
                )
            }
            _transferProgress.value = null
            res.onSuccess {
                _selectedPaths.value = emptySet()
                showToast("Удалено")
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Ошибка удаления")
            }
        }
    }

    fun compressItems(items: List<FileItem>, zipName: String) {
        if (items.isEmpty()) return
        val loc = activeTab().location
        val finalName = if (zipName.endsWith(".zip", ignoreCase = true)) zipName else "$zipName.zip"
        val archivePath = FormatUtils.joinUnixPath(loc.path, finalName)
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            val res = transferEngine.compressToZip(items, loc, archivePath) { prog ->
                _transferProgress.value = prog
            }
            _transferProgress.value = null
            res.onSuccess {
                _selectedPaths.value = emptySet()
                showToast("Архив создан: $finalName")
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Ошибка архивации")
            }
        }
    }

    fun extractArchive(item: FileItem) {
        val loc = activeTab().location
        val folderName = item.name.substringBeforeLast('.', item.name + "_extracted")
        val targetDir = FormatUtils.joinUnixPath(loc.path, folderName)
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            val res = transferEngine.extractZip(item, loc, targetDir) { prog ->
                _transferProgress.value = prog
            }
            _transferProgress.value = null
            res.onSuccess {
                showToast("Распаковано в $folderName")
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Ошибка распаковки")
            }
        }
    }

    fun changePermissions(
        item: FileItem,
        octalMode: String,
        owner: String?,
        group: String?,
        recursive: Boolean
    ) {
        val loc = activeTab().location
        viewModelScope.launch {
            val res = registry.getBackend(loc).setPermissions(
                path = item.path,
                octalMode = octalMode,
                owner = owner?.ifBlank { null },
                group = group?.ifBlank { null },
                recursive = recursive
            )
            res.onSuccess {
                showToast("Права обновлены")
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Не удалось изменить права")
            }
        }
    }

    suspend fun loadTextFile(item: FileItem, location: FileLocation): Result<String> {
        return registry.getBackend(location).readBytes(item.path, maxBytes = 4L * 1024L * 1024L)
            .map { bytes -> String(bytes, Charsets.UTF_8) }
    }

    suspend fun saveTextFile(item: FileItem, location: FileLocation, text: String): Result<Unit> {
        val res = registry.getBackend(location).writeBytes(item.path, text.toByteArray(Charsets.UTF_8))
        if (res.isSuccess) refreshActiveTab()
        return res
    }

    suspend fun loadImageBytes(item: FileItem, location: FileLocation): Result<ByteArray> {
        return registry.getBackend(location).readBytes(item.path, maxBytes = 25L * 1024L * 1024L)
    }

    suspend fun computeFileHashes(item: FileItem, location: FileLocation): Result<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = registry.getBackend(location).openInputStream(item.path).getOrThrow()
                stream.use { FormatUtils.computeHashes(it) }
            }
        }

    fun updateSortConfig(transform: (SortConfig) -> SortConfig) {
        prefs.updateSettings { it.copy(sortConfig = transform(it.sortConfig)) }
    }

    fun updateThemeMode(mode: ThemeMode) {
        prefs.updateSettings { it.copy(themeMode = mode) }
    }

    fun updateDynamicColor(enabled: Boolean) {
        prefs.updateSettings { it.copy(useDynamicColor = enabled) }
    }

    fun updateConfirmDelete(enabled: Boolean) {
        prefs.updateSettings { it.copy(confirmDelete = enabled) }
    }

    fun addCurrentToBookmarks() {
        val loc = activeTab().location
        val name = FormatUtils.fileNameFromPath(loc.path).ifBlank { "/" }
        prefs.addBookmark(Bookmark(name = name, location = loc))
        showToast("Добавлено в закладки: $name")
    }

    fun addItemToBookmarks(item: FileItem) {
        if (!item.isDirectory) return
        val baseLoc = activeTab().location
        val newLoc = when (baseLoc) {
            is FileLocation.Local -> FileLocation.Local(item.path)
            is FileLocation.Root -> FileLocation.Root(item.path)
            is FileLocation.Remote -> baseLoc.copy(path = item.path)
        }
        prefs.addBookmark(Bookmark(name = item.name, location = newLoc))
        showToast("Закладка сохранена: ${item.name}")
    }

    fun removeBookmark(id: String) {
        prefs.removeBookmark(id)
    }

    // Remote profiles & SSH
    fun saveRemoteProfile(profile: RemoteProfile) {
        registry.invalidateRemote(profile.id)
        prefs.saveProfile(profile)
    }

    fun deleteRemoteProfile(id: String) {
        registry.invalidateRemote(id)
        _sshSessions.remove(id)?.close()
        prefs.deleteProfile(id)
    }

    suspend fun testRemoteProfile(profile: RemoteProfile): Result<String> {
        return when (profile.protocol) {
            RemoteProtocol.SFTP, RemoteProtocol.SSH -> SftpFileSystem(profile).let {
                try {
                    it.testConnection()
                } finally {
                    it.close()
                }
            }
            RemoteProtocol.FTP, RemoteProtocol.FTPS_EXPLICIT, RemoteProtocol.FTPS_IMPLICIT ->
                FtpFileSystem(profile).let {
                    try {
                        it.testConnection()
                    } finally {
                        it.close()
                    }
                }
        }
    }

    fun openRemoteFiles(profile: RemoteProfile) {
        val startPath = profile.initialPath.ifBlank { "/" }
        val loc = FileLocation.Remote(profile.id, startPath)
        val existingIdx = _tabs.value.indexOfFirst {
            it.location is FileLocation.Remote && it.location.profileId == profile.id
        }
        if (existingIdx >= 0) {
            selectTab(existingIdx)
            resetToBrowser()
        } else {
            openNewTab(loc, profile.name)
        }
    }

    fun openSshTerminal(profile: RemoteProfile) {
        navigateScreen(ScreenRoute.SshTerminal(profile.id))
    }

    fun getOrCreateSshSession(profileId: String): SshTerminalSession? {
        val profile = prefs.getProfile(profileId) ?: return null
        return _sshSessions.getOrPut(profileId) {
            SshTerminalSession(profile)
        }
    }

    fun closeSshSession(profileId: String) {
        _sshSessions.remove(profileId)?.close()
    }

    // Embedded FTP Server
    fun updateFtpServerConfig(config: FtpServerConfig) {
        prefs.updateFtpServerConfig(config)
    }

    fun startFtpServer(context: Context) {
        FtpServerService.start(context)
    }

    fun stopFtpServer(context: Context) {
        FtpServerService.stop(context)
    }

    fun titleForLocation(location: FileLocation): String {
        return when (location) {
            is FileLocation.Local -> if (location.path == "/storage/emulated/0") "Память" else FormatUtils.fileNameFromPath(location.path)
            is FileLocation.Root -> "Root ${location.path}"
            is FileLocation.Remote -> prefs.getProfile(location.profileId)?.name ?: "Сеть"
        }
    }

    fun showToast(msg: String) {
        Toast.makeText(getApplication(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onCleared() {
        _sshSessions.values.forEach { it.close() }
        _sshSessions.clear()
        super.onCleared()
    }
}
