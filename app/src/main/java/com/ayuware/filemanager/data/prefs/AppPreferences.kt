package com.ayuware.filemanager.data.prefs

import android.content.Context
import com.ayuware.filemanager.model.AppSettings
import com.ayuware.filemanager.model.Bookmark
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.FtpServerConfig
import com.ayuware.filemanager.model.RemoteProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class PersistedState(
    val settings: AppSettings = AppSettings(),
    val profiles: List<RemoteProfile> = emptyList(),
    val bookmarks: List<Bookmark> = emptyList(),
    val ftpServerConfig: FtpServerConfig = FtpServerConfig(),
    val adbPrivateKeyB64: String = "",
    val adbPublicKeyB64: String = ""
)

class AppPreferences(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val file: File
        get() = File(context.filesDir, "ayufiles_state.json")

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _profiles = MutableStateFlow<List<RemoteProfile>>(emptyList())
    val profiles: StateFlow<List<RemoteProfile>> = _profiles.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _ftpServerConfig = MutableStateFlow(FtpServerConfig())
    val ftpServerConfig: StateFlow<FtpServerConfig> = _ftpServerConfig.asStateFlow()

    private var adbPrivKeyB64: String = ""
    private var adbPubKeyB64: String = ""

    init {
        load()
    }

    private fun defaultBookmarks(): List<Bookmark> = listOf(
        Bookmark(name = "Загрузки", location = FileLocation.Local("/storage/emulated/0/Download")),
        Bookmark(name = "Документы", location = FileLocation.Local("/storage/emulated/0/Documents")),
        Bookmark(name = "Изображения", location = FileLocation.Local("/storage/emulated/0/Pictures")),
        Bookmark(name = "DCIM / Камера", location = FileLocation.Local("/storage/emulated/0/DCIM")),
        Bookmark(name = "Android / data", location = FileLocation.Local("/storage/emulated/0/Android/data"))
    )

    @Synchronized
    private fun load() {
        val f = file
        if (!f.exists()) {
            _bookmarks.value = defaultBookmarks()
            saveLocked()
            return
        }
        runCatching {
            val raw = f.readText()
            val state = json.decodeFromString<PersistedState>(raw)
            _settings.value = state.settings
            _profiles.value = state.profiles.map { p ->
                p.copy(
                    password = runCatching { CryptoHelper.decrypt(p.password) }.getOrDefault(""),
                    privateKeyPem = runCatching { CryptoHelper.decrypt(p.privateKeyPem) }.getOrDefault(""),
                    keyPassphrase = runCatching { CryptoHelper.decrypt(p.keyPassphrase) }.getOrDefault("")
                )
            }
            _bookmarks.value = state.bookmarks.ifEmpty { defaultBookmarks() }
            _ftpServerConfig.value = state.ftpServerConfig.copy(
                password = runCatching { CryptoHelper.decrypt(state.ftpServerConfig.password) }.getOrDefault("1234")
            )
            adbPrivKeyB64 = runCatching { CryptoHelper.decrypt(state.adbPrivateKeyB64) }.getOrDefault("")
            adbPubKeyB64 = state.adbPublicKeyB64
        }.onFailure {
            _bookmarks.value = defaultBookmarks()
        }
    }

    @Synchronized
    private fun saveLocked() {
        val encryptedProfiles = _profiles.value.map { p ->
            p.copy(
                password = CryptoHelper.encrypt(p.password),
                privateKeyPem = CryptoHelper.encrypt(p.privateKeyPem),
                keyPassphrase = CryptoHelper.encrypt(p.keyPassphrase)
            )
        }
        val encryptedFtpConfig = _ftpServerConfig.value.copy(
            password = CryptoHelper.encrypt(_ftpServerConfig.value.password)
        )
        val state = PersistedState(
            settings = _settings.value,
            profiles = encryptedProfiles,
            bookmarks = _bookmarks.value,
            ftpServerConfig = encryptedFtpConfig,
            adbPrivateKeyB64 = CryptoHelper.encrypt(adbPrivKeyB64),
            adbPublicKeyB64 = adbPubKeyB64
        )
        file.writeText(json.encodeToString(state))
    }

    @Synchronized
    fun getAdbKeyPairBase64(): Pair<String, String>? {
        if (adbPrivKeyB64.isBlank() || adbPubKeyB64.isBlank()) return null
        return adbPrivKeyB64 to adbPubKeyB64
    }

    @Synchronized
    fun saveAdbKeyPairBase64(privB64: String, pubB64: String) {
        adbPrivKeyB64 = privB64
        adbPubKeyB64 = pubB64
        saveLocked()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        _settings.value = transform(_settings.value)
        saveLocked()
    }

    fun saveProfile(profile: RemoteProfile) {
        val current = _profiles.value.toMutableList()
        val idx = current.indexOfFirst { it.id == profile.id }
        if (idx >= 0) current[idx] = profile else current.add(profile)
        _profiles.value = current
        saveLocked()
    }

    fun deleteProfile(id: String) {
        _profiles.value = _profiles.value.filterNot { it.id == id }
        saveLocked()
    }

    fun getProfile(id: String): RemoteProfile? {
        return _profiles.value.firstOrNull { it.id == id }
    }

    fun addBookmark(bookmark: Bookmark) {
        if (_bookmarks.value.any { it.location == bookmark.location }) return
        _bookmarks.value = _bookmarks.value + bookmark
        saveLocked()
    }

    fun removeBookmark(id: String) {
        _bookmarks.value = _bookmarks.value.filterNot { it.id == id }
        saveLocked()
    }

    fun updateFtpServerConfig(config: FtpServerConfig) {
        _ftpServerConfig.value = config
        saveLocked()
    }
}
