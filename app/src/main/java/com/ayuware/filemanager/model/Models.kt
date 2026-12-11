package com.ayuware.filemanager.model

import kotlinx.serialization.Serializable
import java.util.UUID

enum class SourceType {
    LOCAL,
    ROOT,
    FTP,
    FTPS,
    SFTP
}

data class FileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean = false,
    val symlinkTarget: String? = null,
    val size: Long = 0L,
    val lastModified: Long = 0L,
    val permissions: String? = null,
    val octalPermissions: String? = null,
    val owner: String? = null,
    val group: String? = null,
    val sourceType: SourceType = SourceType.LOCAL,
    val isHidden: Boolean = name.startsWith(".")
)

@Serializable
enum class RemoteProtocol(val label: String, val defaultPort: Int) {
    SFTP("SFTP", 22),
    SSH("SSH Терминал", 22),
    FTP("FTP", 21),
    FTPS_EXPLICIT("FTPS (Explicit TLS)", 21),
    FTPS_IMPLICIT("FTPS (Implicit TLS)", 990)
}

@Serializable
enum class AuthType(val label: String) {
    PASSWORD("Пароль"),
    PRIVATE_KEY("SSH-ключ"),
    ANONYMOUS("Анонимно")
}

@Serializable
data class RemoteProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: RemoteProtocol = RemoteProtocol.SFTP,
    val host: String,
    val port: Int = 22,
    val username: String = "",
    val authType: AuthType = AuthType.PASSWORD,
    val password: String = "",
    val privateKeyPem: String = "",
    val keyPassphrase: String = "",
    val initialPath: String = "/",
    val passiveMode: Boolean = true,
    val charset: String = "UTF-8"
)

@Serializable
sealed interface FileLocation {
    val path: String

    @Serializable
    data class Local(override val path: String) : FileLocation

    @Serializable
    data class Root(override val path: String) : FileLocation

    @Serializable
    data class Remote(val profileId: String, override val path: String) : FileLocation
}

data class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val location: FileLocation,
    val backStack: List<String> = emptyList(),
    val searchQuery: String = "",
    val isSearchActive: Boolean = false
)

@Serializable
enum class SortField(val label: String) {
    NAME("По имени"),
    SIZE("По размеру"),
    DATE("По дате"),
    TYPE("По типу")
}

@Serializable
data class SortConfig(
    val field: SortField = SortField.NAME,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true,
    val showHidden: Boolean = true
)

enum class ClipboardOperation {
    COPY,
    MOVE
}

data class ClipboardItem(
    val item: FileItem,
    val sourceLocation: FileLocation
)

data class ClipboardState(
    val operation: ClipboardOperation,
    val items: List<ClipboardItem>
)

data class TransferProgress(
    val title: String,
    val currentFile: String = "",
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val itemsDone: Int = 0,
    val itemsTotal: Int = 0,
    val isIndeterminate: Boolean = false
)

@Serializable
data class Bookmark(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val location: FileLocation
)

@Serializable
enum class ThemeMode(val label: String) {
    SYSTEM("Системная"),
    DARK("Тёмная"),
    LIGHT("Светлая")
}

@Serializable
data class FtpServerConfig(
    val port: Int = 2121,
    val rootPath: String = "/storage/emulated/0",
    val allowAnonymous: Boolean = false,
    val username: String = "ayu",
    val password: String = "1234",
    val readOnly: Boolean = false
)

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val useDynamicColor: Boolean = false,
    val sortConfig: SortConfig = SortConfig(),
    val confirmDelete: Boolean = true
)

enum class FileCategory {
    FOLDER,
    IMAGE,
    VIDEO,
    AUDIO,
    ARCHIVE,
    APK,
    TEXT_CODE,
    PDF_DOC,
    BINARY
}
