package com.ayuware.filemanager.util

import android.webkit.MimeTypeMap
import com.ayuware.filemanager.model.FileCategory
import com.ayuware.filemanager.model.FileItem
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {

    private val dateFormatter = ThreadLocal.withInitial {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
    }

    private val textExtensions = setOf(
        "txt", "log", "md", "markdown", "json", "xml", "yaml", "yml",
        "toml", "ini", "conf", "cfg", "prop", "properties", "env",
        "sh", "bash", "zsh", "rc", "kt", "kts", "java", "py", "js",
        "ts", "tsx", "jsx", "c", "cpp", "h", "hpp", "rs", "go", "rb",
        "php", "html", "htm", "css", "scss", "sql", "csv", "gradle",
        "pro", "gitignore", "makefile", "service", "rules", "bat", "ps1"
    )

    private val imageExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "ico", "svg"
    )

    private val videoExtensions = setOf(
        "mp4", "mkv", "avi", "mov", "webm", "flv", "3gp", "m4v", "ts"
    )

    private val audioExtensions = setOf(
        "mp3", "flac", "wav", "ogg", "m4a", "aac", "opus", "wma", "mid"
    )

    private val archiveExtensions = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst", "jar"
    )

    private val docExtensions = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "rtf"
    )

    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return if (value >= 100.0) {
            String.format(Locale.US, "%.0f %s", value, units[unitIndex])
        } else if (value >= 10.0) {
            String.format(Locale.US, "%.1f %s", value, units[unitIndex])
        } else {
            String.format(Locale.US, "%.2f %s", value, units[unitIndex])
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        return "${formatSize(bytesPerSec)}/с"
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L || seconds > 86_400L) return ""
        val mins = seconds / 60
        val secs = seconds % 60
        return if (mins >= 60) {
            val hrs = mins / 60
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins % 60, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatDate(epochMillis: Long): String {
        if (epochMillis <= 0L) return "—"
        return dateFormatter.get()?.format(Date(epochMillis)) ?: "—"
    }

    fun getExtension(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        if (lower.endsWith(".tar.gz")) return "tgz"
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return ""
        return name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun isExtractableArchive(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".zip") ||
            lower.endsWith(".jar") ||
            lower.endsWith(".tar") ||
            lower.endsWith(".tar.gz") ||
            lower.endsWith(".tgz")
    }

    fun classify(item: FileItem): FileCategory {
        if (item.isDirectory) return FileCategory.FOLDER
        val ext = getExtension(item.name)
        val lowerName = item.name.lowercase(Locale.ROOT)
        return when {
            ext == "apk" -> FileCategory.APK
            ext in imageExtensions -> FileCategory.IMAGE
            ext in videoExtensions -> FileCategory.VIDEO
            ext in audioExtensions -> FileCategory.AUDIO
            ext in archiveExtensions -> FileCategory.ARCHIVE
            ext in docExtensions -> FileCategory.PDF_DOC
            ext in textExtensions || lowerName in setOf(
                "build.prop", "hosts", "fstab", "makefile", "readme", "license"
            ) -> FileCategory.TEXT_CODE
            else -> FileCategory.BINARY
        }
    }

    fun isLikelyText(item: FileItem): Boolean {
        return classify(item) == FileCategory.TEXT_CODE
    }

    fun guessMimeType(name: String): String {
        val ext = getExtension(name)
        if (ext.isEmpty()) return "application/octet-stream"
        if (ext in textExtensions) return "text/plain"
        return when (ext) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp4", "m4v" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "ogg", "opus" -> "audio/ogg"
            "apk" -> "application/vnd.android.package-archive"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    fun joinUnixPath(parent: String, child: String): String {
        val cleanChild = child.trim('/')
        if (cleanChild.isEmpty()) return normalizeUnixPath(parent)
        val cleanParent = normalizeUnixPath(parent)
        return if (cleanParent == "/") "/$cleanChild" else "$cleanParent/$cleanChild"
    }

    fun parentUnixPath(path: String): String {
        val normalized = normalizeUnixPath(path)
        if (normalized == "/") return "/"
        val idx = normalized.lastIndexOf('/')
        return if (idx <= 0) "/" else normalized.substring(0, idx)
    }

    fun fileNameFromPath(path: String): String {
        val normalized = normalizeUnixPath(path)
        if (normalized == "/") return "/"
        val idx = normalized.lastIndexOf('/')
        return if (idx < 0) normalized else normalized.substring(idx + 1)
    }

    fun normalizeUnixPath(path: String): String {
        val replaced = path.replace('\\', '/').trim()
        if (replaced.isEmpty() || replaced == "/") return "/"
        val parts = replaced.split('/').filter { it.isNotEmpty() && it != "." }
        val stack = ArrayDeque<String>()
        for (part in parts) {
            if (part == "..") {
                if (stack.isNotEmpty()) stack.removeLast()
            } else {
                stack.addLast(part)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    fun isPathInsideRoot(rootNormalized: String, candidateNormalized: String): Boolean {
        if (rootNormalized == "/") return candidateNormalized.startsWith("/")
        return candidateNormalized == rootNormalized || candidateNormalized.startsWith("$rootNormalized/")
    }

    fun shellQuote(arg: String): String {
        return "'" + arg.replace("'", "'\"'\"'") + "'"
    }

    fun formatUnixMode(mode: Int): String {
        val perms = StringBuilder(9)
        val bits = intArrayOf(0x100, 0x080, 0x040, 0x020, 0x010, 0x008, 0x004, 0x002, 0x001)
        val chars = charArrayOf('r', 'w', 'x', 'r', 'w', 'x', 'r', 'w', 'x')
        for (i in bits.indices) {
            perms.append(if ((mode and bits[i]) != 0) chars[i] else '-')
        }
        if ((mode and 0x800) != 0) perms.setCharAt(2, if (perms[2] == 'x') 's' else 'S')
        if ((mode and 0x400) != 0) perms.setCharAt(5, if (perms[5] == 'x') 's' else 'S')
        if ((mode and 0x200) != 0) perms.setCharAt(8, if (perms[8] == 'x') 't' else 'T')
        return perms.toString()
    }

    fun modeToOctal(mode: Int): String {
        return String.format(Locale.US, "%03o", mode and 0x1FF)
    }

    fun computeHashes(stream: InputStream): Pair<String, String> {
        val md5 = MessageDigest.getInstance("MD5")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32768)
        var read: Int
        while (stream.read(buffer).also { read = it } != -1) {
            md5.update(buffer, 0, read)
            sha256.update(buffer, 0, read)
        }
        return md5.digest().toHex() to sha256.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
