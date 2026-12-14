package com.ayuware.filemanager.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ayuware.filemanager.AyuFilesApp
import com.ayuware.filemanager.data.fs.AdbFileSystem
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
import com.ayuware.filemanager.model.ConflictAction
import com.ayuware.filemanager.model.ConflictDecision
import com.ayuware.filemanager.model.DefaultConflictPolicy
import com.ayuware.filemanager.model.FileCategory
import com.ayuware.filemanager.model.FileConflict
import com.ayuware.filemanager.model.FileItem
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.FolderUsageEntry
import com.ayuware.filemanager.model.FtpServerConfig
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import com.ayuware.filemanager.model.SortConfig
import com.ayuware.filemanager.model.SortField
import com.ayuware.filemanager.model.SyncCandidate
import com.ayuware.filemanager.model.ThemeMode
import com.ayuware.filemanager.model.TransferProgress
import com.ayuware.filemanager.model.WirelessAdbStatus
import com.ayuware.filemanager.service.EmbeddedFtpServer
import com.ayuware.filemanager.service.FtpServerService
import com.ayuware.filemanager.util.FileOpenHelper
import com.ayuware.filemanager.util.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

sealed interface ScreenRoute {
    data object Browser : ScreenRoute
    data object Network : ScreenRoute
    data class SshTerminal(val profileId: String) : ScreenRoute
    data object FtpServer : ScreenRoute
    data class TextEditor(val item: FileItem, val location: FileLocation) : ScreenRoute
    data class ImageViewer(
        val item: FileItem,
        val location: FileLocation,
        val siblings: List<FileItem> = emptyList()
    ) : ScreenRoute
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
    private val _currentScreen = MutableStateFlow<ScreenRoute>(ScreenRoute.Browser)
    val currentScreen: StateFlow<ScreenRoute> = _currentScreen.asStateFlow()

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

    private val _activeConflict = MutableStateFlow<FileConflict?>(null)
    val activeConflict: StateFlow<FileConflict?> = _activeConflict.asStateFlow()
    private var conflictDeferred: CompletableDeferred<ConflictDecision>? = null

    private val _folderUsage = MutableStateFlow<List<FolderUsageEntry>?>(null)
    val folderUsage: StateFlow<List<FolderUsageEntry>?> = _folderUsage.asStateFlow()

    private val _syncPreview = MutableStateFlow<Triple<FileLocation, FileLocation, List<SyncCandidate>>?>(null)
    val syncPreview: StateFlow<Triple<FileLocation, FileLocation, List<SyncCandidate>>?> = _syncPreview.asStateFlow()

    private val _wirelessAdbStatus = MutableStateFlow(
        WirelessAdbStatus(localIp = EmbeddedFtpServer.getBestLocalIpAddress())
    )
    val wirelessAdbStatus: StateFlow<WirelessAdbStatus> = _wirelessAdbStatus.asStateFlow()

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
        viewModelScope.launch {
            _screenStack.collect { stack ->
                _currentScreen.value = stack.lastOrNull() ?: ScreenRoute.Browser
            }
        }
        refreshPermissionsAndRoot()
        loadTab(initialTab)
    }

    fun refreshPermissionsAndRoot() {
        _hasAllFilesAccess.value = FileOpenHelper.hasAllFilesPermission()
        viewModelScope.launch(Dispatchers.IO) {
            val granted = registry.root.isRootGranted()
            _rootGranted.value = granted
            val ip = EmbeddedFtpServer.getBestLocalIpAddress()
            if (granted) {
                _wirelessAdbStatus.value = registry.root.getWirelessAdbStatus(ip)
            } else {
                _wirelessAdbStatus.value = WirelessAdbStatus(localIp = ip)
            }
        }
    }

    fun refreshWirelessAdbStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val ip = EmbeddedFtpServer.getBestLocalIpAddress()
            _wirelessAdbStatus.value = registry.root.getWirelessAdbStatus(ip)
        }
    }

    fun setWirelessAdbEnabled(enabled: Boolean, port: Int = 5555) {
        viewModelScope.launch {
            val ip = EmbeddedFtpServer.getBestLocalIpAddress()
            val res = registry.root.setWirelessAdbEnabled(enabled, port, ip)
            res.onSuccess { status ->
                _rootGranted.value = true
                _wirelessAdbStatus.value = status
                val msg = if (status.isEnabled) {
                    "Wi-Fi ADB включён: ${status.localIp}:${status.port}"
                } else {
                    "Wi-Fi ADB отключён"
                }
                showToast(msg)
            }.onFailure { err ->
                showToast(err.message ?: "Не удалось переключить Wi-Fi ADB (нужен Root)")
            }
        }
    }

    fun streamDirectoryOverWifiAdb(location: FileLocation) {
        val isRoot = location is FileLocation.Root
        val currentCfg = prefs.ftpServerConfig.value
        prefs.updateFtpServerConfig(
            currentCfg.copy(
                rootPath = FormatUtils.normalizeUnixPath(location.path),
                useRoot = isRoot
            )
        )
        navigateScreen(ScreenRoute.FtpServer)
    }

    fun requestRootCheck() {
        viewModelScope.launch {
            val res = registry.root.ensureRoot()
            _rootGranted.value = res.isSuccess
            if (res.isSuccess) {
                showToast("Root-доступ подтверждён")
                refreshWirelessAdbStatus()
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
        _selectedPaths.value = emptySet()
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
            title = titleForLocation(newLoc),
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
                title = titleForLocation(newLoc),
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

    fun refreshTabsAtLocation(targetLoc: FileLocation) {
        _tabs.value.filter { it.location == targetLoc }.forEach { loadTab(it) }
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
            } catch (e: CancellationException) {
                throw e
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
        val filtered = items
            .distinctBy { it.path }
            .filter { item ->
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

    fun invertSelectionInActiveTab() {
        val tab = activeTab()
        val raw = _tabContents.value[tab.id]?.items.orEmpty()
        val visiblePaths = getSortedFilteredItems(tab, raw, settings.value.sortConfig).map { it.path }.toSet()
        _selectedPaths.value = visiblePaths - _selectedPaths.value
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
        val tab = activeTab()
        val loc = tab.location
        val category = FormatUtils.classify(item)
        when (category) {
            FileCategory.TEXT_CODE -> navigateScreen(ScreenRoute.TextEditor(item, loc))
            FileCategory.IMAGE -> {
                val raw = _tabContents.value[tab.id]?.items.orEmpty()
                val visibleImages = getSortedFilteredItems(tab, raw, settings.value.sortConfig)
                    .filter { !it.isDirectory && FormatUtils.classify(it) == FileCategory.IMAGE }
                navigateScreen(ScreenRoute.ImageViewer(item, loc, visibleImages))
            }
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
            } catch (_: CancellationException) {
                // Cancelled by user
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
            } catch (_: CancellationException) {
                // Cancelled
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
            // Prune temp files older than 6 hours so cache doesn't grow unbounded
            val cutoff = System.currentTimeMillis() - 6L * 3600L * 1000L
            cacheDir.listFiles()?.forEach { old ->
                if (old.lastModified() < cutoff) runCatching { old.delete() }
            }
            val safeName = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val outFile = File(cacheDir, safeName)
            val backend = registry.getBackend(loc)
            val total = item.size
            var done = 0L
            val startNs = System.nanoTime()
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
                    var lastUpdate = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate >= 100L) {
                            lastUpdate = now
                            val elapsed = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.15)
                            val speed = (done / elapsed).toLong()
                            val eta = if (speed > 0L && total > done) (total - done) / speed else -1L
                            _transferProgress.value = TransferProgress(
                                title = title,
                                currentFile = item.name,
                                bytesDone = done,
                                bytesTotal = total,
                                itemsTotal = 1,
                                isIndeterminate = total <= 0L,
                                speedBytesPerSec = speed,
                                etaSeconds = eta
                            )
                        }
                    }
                }
            }
            outFile
        }

    private suspend fun promptUserForConflict(conflict: FileConflict): ConflictDecision {
        val deferred = CompletableDeferred<ConflictDecision>()
        withContext(Dispatchers.Main.immediate) {
            conflictDeferred = deferred
            _activeConflict.value = conflict
        }
        return try {
            deferred.await()
        } finally {
            withContext(Dispatchers.Main.immediate) {
                if (conflictDeferred === deferred) {
                    conflictDeferred = null
                    _activeConflict.value = null
                }
            }
        }
    }

    fun submitConflictDecision(decision: ConflictDecision) {
        val def = conflictDeferred
        conflictDeferred = null
        _activeConflict.value = null
        def?.complete(decision)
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
        executeClipboardTransfer(
            clipItems = clip.items,
            operation = clip.operation,
            targetLoc = targetLoc,
            clearClipboardOnMove = true
        )
    }

    fun transferToLocation(
        items: List<FileItem>,
        operation: ClipboardOperation,
        targetLoc: FileLocation
    ) {
        if (items.isEmpty()) return
        val srcLoc = activeTab().location
        val clipItems = items.map { ClipboardItem(it, srcLoc) }
        _selectedPaths.value = emptySet()
        executeClipboardTransfer(
            clipItems = clipItems,
            operation = operation,
            targetLoc = targetLoc,
            clearClipboardOnMove = false
        )
    }

    fun downloadToLocalDownloads(items: List<FileItem>) {
        if (items.isEmpty()) return
        val downloadsDir = File("/storage/emulated/0/Download").apply { mkdirs() }
        transferToLocation(
            items = items,
            operation = ClipboardOperation.COPY,
            targetLoc = FileLocation.Local(downloadsDir.absolutePath)
        )
    }

    private fun executeClipboardTransfer(
        clipItems: List<ClipboardItem>,
        operation: ClipboardOperation,
        targetLoc: FileLocation,
        clearClipboardOnMove: Boolean
    ) {
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            _transferProgress.value = TransferProgress(
                title = if (operation == ClipboardOperation.COPY) "Подготовка копирования..." else "Подготовка перемещения...",
                isIndeterminate = true
            )
            val res = transferEngine.transfer(
                items = clipItems,
                operation = operation,
                targetLocation = targetLoc,
                defaultPolicy = settings.value.defaultConflictPolicy,
                onConflict = { conflict -> promptUserForConflict(conflict) },
                onProgress = { prog -> _transferProgress.value = prog }
            )
            _transferProgress.value = null
            res.onSuccess {
                if (clearClipboardOnMove && operation == ClipboardOperation.MOVE) {
                    _clipboard.value = null
                }
                showToast("Перенос завершён")
                refreshActiveTab()
                refreshTabsAtLocation(targetLoc)
            }.onFailure { err ->
                if (err !is CancellationException) {
                    showToast(err.message ?: "Ошибка операции")
                } else {
                    showToast("Операция отменена")
                }
                refreshActiveTab()
                refreshTabsAtLocation(targetLoc)
            }
        }
    }

    fun uploadExternalUrisHere(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val context = getApplication<Application>()
        val targetLoc = activeTab().location
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            try {
                val backend = registry.getBackend(targetLoc)
                val targetDir = FormatUtils.normalizeUnixPath(targetLoc.path)
                val existingMap = withContext(Dispatchers.IO) {
                    backend.list(targetDir).getOrElse { emptyList() }.associateBy { it.name }.toMutableMap()
                }
                var sticky: ConflictAction? = when (settings.value.defaultConflictPolicy) {
                    DefaultConflictPolicy.ASK -> null
                    DefaultConflictPolicy.OVERWRITE -> ConflictAction.OVERWRITE
                    DefaultConflictPolicy.SKIP -> ConflictAction.SKIP
                    DefaultConflictPolicy.KEEP_BOTH -> ConflictAction.KEEP_BOTH
                }

                data class UriEntry(val uri: Uri, val name: String, val size: Long)
                val resolved = uris.mapIndexed { idx, u ->
                    var displayName = "upload_${idx + 1}"
                    var size = -1L
                    runCatching {
                        context.contentResolver.query(u, null, null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                                    displayName = cursor.getString(nameIdx)
                                }
                                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                    size = cursor.getLong(sizeIdx)
                                }
                            }
                        }
                    }
                    UriEntry(u, FormatUtils.fileNameFromPath(displayName), size.coerceAtLeast(0L))
                }

                val totalBytes = resolved.sumOf { it.size }
                var doneBytes = 0L
                val startNs = System.nanoTime()

                for ((index, entry) in resolved.withIndex()) {
                    ensureActive()
                    var destName = entry.name
                    val existing = existingMap[destName]
                    if (existing != null) {
                        val sourceDummy = FileItem(
                            name = entry.name,
                            path = entry.uri.toString(),
                            isDirectory = false,
                            size = entry.size,
                            lastModified = System.currentTimeMillis()
                        )
                        val action = sticky ?: run {
                            val dec = promptUserForConflict(
                                FileConflict(
                                    sourceItem = sourceDummy,
                                    existingItem = existing,
                                    destPath = FormatUtils.joinUnixPath(targetDir, destName),
                                    targetSourceType = backend.sourceType,
                                    canResume = false
                                )
                            )
                            if (dec.applyToAll) sticky = dec.action
                            dec.action
                        }
                        when (action) {
                            ConflictAction.SKIP -> continue
                            ConflictAction.CANCEL -> throw CancellationException("Отменено")
                            ConflictAction.KEEP_BOTH -> {
                                val dot = destName.lastIndexOf('.')
                                val (base, ext) = if (dot > 0) destName.substring(0, dot) to destName.substring(dot) else destName to ""
                                var i = 1
                                while (existingMap.containsKey("$base (копия${if (i > 1) " $i" else ""})$ext")) i++
                                destName = "$base (копия${if (i > 1) " $i" else ""})$ext"
                            }
                            ConflictAction.OVERWRITE, ConflictAction.RESUME -> {
                                if (existing.isDirectory) {
                                    backend.delete(listOf(existing)).getOrThrow()
                                }
                            }
                        }
                    }

                    val destPath = FormatUtils.joinUnixPath(targetDir, destName)
                    withContext(Dispatchers.IO) {
                        val inStream = context.contentResolver.openInputStream(entry.uri)
                            ?: throw IOException("Не удалось прочитать выбранный файл ${entry.name}")
                        inStream.use { input ->
                            backend.openOutputStream(destPath, entry.size).getOrThrow().use { output ->
                                val buf = ByteArray(65536)
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    doneBytes += n
                                    val elapsed = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.15)
                                    val speed = (doneBytes / elapsed).toLong()
                                    val eta = if (speed > 0L && totalBytes > doneBytes) (totalBytes - doneBytes) / speed else -1L
                                    _transferProgress.value = TransferProgress(
                                        title = "Загрузка файлов",
                                        currentFile = destName,
                                        bytesDone = doneBytes,
                                        bytesTotal = totalBytes,
                                        itemsDone = index,
                                        itemsTotal = resolved.size,
                                        isIndeterminate = totalBytes <= 0L,
                                        speedBytesPerSec = speed,
                                        etaSeconds = eta
                                    )
                                }
                                output.flush()
                            }
                        }
                    }
                    existingMap[destName] = FileItem(
                        name = destName,
                        path = destPath,
                        isDirectory = false,
                        size = entry.size,
                        sourceType = backend.sourceType
                    )
                }
                showToast("Файлы загружены")
                refreshActiveTab()
            } catch (_: CancellationException) {
                showToast("Загрузка отменена")
                refreshActiveTab()
            } catch (e: Exception) {
                showToast(e.message ?: "Ошибка загрузки")
                refreshActiveTab()
            } finally {
                _transferProgress.value = null
            }
        }
    }

    fun cancelActiveOperation() {
        conflictDeferred?.complete(ConflictDecision(ConflictAction.CANCEL))
        conflictDeferred = null
        _activeConflict.value = null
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

    fun createSymlink(linkName: String, targetPath: String) {
        val cleanName = linkName.trim()
        val cleanTarget = targetPath.trim()
        if (cleanName.isEmpty() || cleanTarget.isEmpty()) return
        val loc = activeTab().location
        val linkFull = FormatUtils.joinUnixPath(loc.path, cleanName)
        viewModelScope.launch {
            val res = registry.getBackend(loc).createSymlink(linkFull, cleanTarget)
            res.onSuccess {
                showToast("Симлинк создан: $cleanName → $cleanTarget")
                refreshActiveTab()
            }.onFailure {
                showToast(it.message ?: "Не удалось создать симлинк")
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

    fun batchRenameItems(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        findText: String,
        replaceText: String,
        addIndex: Boolean
    ) {
        if (items.isEmpty()) return
        val loc = activeTab().location
        viewModelScope.launch {
            val backend = registry.getBackend(loc)
            var okCount = 0
            val padWidth = items.size.toString().length.coerceAtLeast(2)
            items.forEachIndexed { index, item ->
                val dot = if (!item.isDirectory) item.name.lastIndexOf('.') else -1
                val (base, ext) = if (dot > 0) {
                    item.name.substring(0, dot) to item.name.substring(dot)
                } else {
                    item.name to ""
                }
                val replacedBase = if (findText.isNotEmpty()) {
                    base.replace(findText, replaceText)
                } else base
                val numPart = if (addIndex) "_${(index + 1).toString().padStart(padWidth, '0')}" else ""
                val newName = "$prefix$replacedBase$suffix$numPart$ext".trim()
                if (newName.isNotEmpty() && newName != item.name) {
                    if (backend.rename(item, newName).isSuccess) okCount++
                }
            }
            _selectedPaths.value = emptySet()
            showToast("Переименовано: $okCount из ${items.size}")
            refreshActiveTab()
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
                if (it !is CancellationException) {
                    showToast(it.message ?: "Ошибка архивации")
                }
            }
        }
    }

    fun extractArchive(item: FileItem) {
        val loc = activeTab().location
        val lower = item.name.lowercase(Locale.ROOT)
        val folderName = when {
            lower.endsWith(".tar.gz") -> item.name.dropLast(7)
            else -> item.name.substringBeforeLast('.', item.name + "_extracted")
        }.ifBlank { item.name + "_extracted" }
        val targetDir = FormatUtils.joinUnixPath(loc.path, folderName)
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            val res = transferEngine.extractArchive(item, loc, targetDir) { prog ->
                _transferProgress.value = prog
            }
            _transferProgress.value = null
            res.onSuccess {
                showToast("Распаковано в $folderName")
                refreshActiveTab()
            }.onFailure {
                if (it !is CancellationException) {
                    showToast(it.message ?: "Ошибка распаковки")
                }
            }
        }
    }

    fun analyzeActiveFolder() {
        val loc = activeTab().location
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            _transferProgress.value = TransferProgress(
                title = "Анализ занятого места",
                currentFile = loc.path,
                isIndeterminate = true
            )
            val res = transferEngine.analyzeDirectoryUsage(loc) { name ->
                _transferProgress.value = TransferProgress(
                    title = "Анализ занятого места",
                    currentFile = name,
                    isIndeterminate = true
                )
            }
            _transferProgress.value = null
            res.onSuccess { entries ->
                _folderUsage.value = entries
            }.onFailure {
                if (it !is CancellationException) {
                    showToast(it.message ?: "Ошибка анализа папки")
                }
            }
        }
    }

    fun dismissFolderUsage() {
        _folderUsage.value = null
    }

    fun scanSyncWithLocation(targetLocation: FileLocation) {
        val srcLoc = activeTab().location
        if (srcLoc == targetLocation) {
            showToast("Выберите другую папку или вкладку для синхронизации")
            return
        }
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            _transferProgress.value = TransferProgress(
                title = "Сравнение каталогов...",
                currentFile = srcLoc.path,
                isIndeterminate = true
            )
            val res = transferEngine.scanFolderSync(srcLoc, targetLocation) { rel ->
                _transferProgress.value = TransferProgress(
                    title = "Сравнение каталогов...",
                    currentFile = rel,
                    isIndeterminate = true
                )
            }
            _transferProgress.value = null
            res.onSuccess { list ->
                if (list.isEmpty()) {
                    showToast("Папки полностью синхронизированы (отличий нет)")
                } else {
                    _syncPreview.value = Triple(srcLoc, targetLocation, list)
                }
            }.onFailure {
                if (it !is CancellationException) {
                    showToast(it.message ?: "Ошибка сравнения папок")
                }
            }
        }
    }

    fun dismissSyncPreview() {
        _syncPreview.value = null
    }

    fun executeSyncPreview(selectedCandidates: List<SyncCandidate>) {
        val preview = _syncPreview.value ?: return
        _syncPreview.value = null
        val (srcLoc, dstLoc, _) = preview
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            val res = transferEngine.executeFolderSync(
                candidates = selectedCandidates,
                sourceLocation = srcLoc,
                targetLocation = dstLoc,
                onProgress = { prog -> _transferProgress.value = prog }
            )
            _transferProgress.value = null
            res.onSuccess { count ->
                showToast("Синхронизировано файлов: $count")
                refreshTabsAtLocation(dstLoc)
                refreshActiveTab()
            }.onFailure {
                if (it !is CancellationException) {
                    showToast(it.message ?: "Ошибка синхронизации")
                }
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
                val backend = registry.getBackend(location)
                if (backend is SftpFileSystem) {
                    val fast = backend.computeRemoteHashesFast(item.path)
                    if (fast != null) return@runCatching fast
                }
                val stream = backend.openInputStream(item.path).getOrThrow()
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

    fun updateDefaultConflictPolicy(policy: DefaultConflictPolicy) {
        prefs.updateSettings { it.copy(defaultConflictPolicy = policy) }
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

    // Remote profiles & SSH / ADB
    fun saveRemoteProfile(profile: RemoteProfile) {
        registry.invalidateRemote(profile.id)
        _sshSessions.remove(profile.id)?.close()
        prefs.saveProfile(profile)
        // Refresh any open tab bound to this profile
        _tabs.value.filter {
            it.location is FileLocation.Remote && it.location.profileId == profile.id
        }.forEach { tab ->
            val updated = tab.copy(title = profile.name)
            replaceTab(updated)
            loadTab(updated)
        }
    }

    fun duplicateRemoteProfile(profile: RemoteProfile) {
        val copy = profile.copy(
            id = java.util.UUID.randomUUID().toString(),
            name = "${profile.name} (копия)"
        )
        prefs.saveProfile(copy)
        showToast("Профиль дублирован")
    }

    fun deleteRemoteProfile(id: String) {
        registry.invalidateRemote(id)
        _sshSessions.remove(id)?.close()
        prefs.deleteProfile(id)

        // Close or redirect tabs referencing the deleted profile
        val currentTabs = _tabs.value
        val remaining = currentTabs.filterNot {
            it.location is FileLocation.Remote && it.location.profileId == id
        }
        val closedIds = currentTabs.filter {
            it.location is FileLocation.Remote && it.location.profileId == id
        }.map { it.id }
        closedIds.forEach { tabId ->
            loadJobs.remove(tabId)?.cancel()
            _tabContents.value = _tabContents.value - tabId
        }
        if (remaining.isEmpty()) {
            val fallback = BrowserTab(
                title = "Память",
                location = FileLocation.Local("/storage/emulated/0")
            )
            _tabs.value = listOf(fallback)
            _activeTabIndex.value = 0
            loadTab(fallback)
        } else if (remaining.size != currentTabs.size) {
            _tabs.value = remaining
            _activeTabIndex.value = _activeTabIndex.value.coerceIn(0, remaining.lastIndex)
        }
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
            RemoteProtocol.ADB_WIFI -> AdbFileSystem(profile, prefs).let {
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

    // Embedded Wi-Fi / ADB FTP & HTTP Stream Server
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
            is FileLocation.Local -> if (location.path == "/storage/emulated/0") {
                "Память"
            } else {
                FormatUtils.fileNameFromPath(location.path)
            }
            is FileLocation.Root -> "Root ${location.path}"
            is FileLocation.Remote -> {
                val profName = prefs.getProfile(location.profileId)?.name ?: "Сеть"
                val leaf = FormatUtils.fileNameFromPath(location.path)
                if (leaf == "/" || leaf.isBlank()) profName else "$profName:$leaf"
            }
        }
    }

    fun showToast(msg: String) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            Toast.makeText(getApplication(), msg, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCleared() {
        _sshSessions.values.forEach { it.close() }
        _sshSessions.clear()
        super.onCleared()
    }
}
