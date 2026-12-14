package com.ayuware.filemanager.data.fs

import com.ayuware.filemanager.data.prefs.AppPreferences
import com.ayuware.filemanager.model.FileLocation
import com.ayuware.filemanager.model.RemoteProfile
import com.ayuware.filemanager.model.RemoteProtocol
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class FileSystemRegistry(private val prefs: AppPreferences) {
    val local = LocalFileSystem()
    val root = RootFileSystem()

    private val remoteCache = ConcurrentHashMap<String, Pair<RemoteProfile, FileSystemBackend>>()

    fun getBackend(location: FileLocation): FileSystemBackend {
        return when (location) {
            is FileLocation.Local -> local
            is FileLocation.Root -> root
            is FileLocation.Remote -> {
                val profile = prefs.getProfile(location.profileId)
                    ?: throw IOException("Профиль сервера не найден")
                getRemoteBackend(profile)
            }
        }
    }

    fun getRemoteBackend(profile: RemoteProfile): FileSystemBackend {
        val cached = remoteCache[profile.id]
        if (cached != null && cached.first == profile) {
            return cached.second
        }
        invalidateRemote(profile.id)
        val backend: FileSystemBackend = when (profile.protocol) {
            RemoteProtocol.SFTP, RemoteProtocol.SSH -> SftpFileSystem(profile)
            RemoteProtocol.FTP, RemoteProtocol.FTPS_EXPLICIT, RemoteProtocol.FTPS_IMPLICIT ->
                FtpFileSystem(profile)
            RemoteProtocol.ADB_WIFI -> AdbFileSystem(profile, prefs)
        }
        remoteCache[profile.id] = profile to backend
        return backend
    }

    fun invalidateRemote(profileId: String) {
        val removed = remoteCache.remove(profileId)?.second
        when (removed) {
            is SftpFileSystem -> removed.close()
            is FtpFileSystem -> removed.close()
            is AdbFileSystem -> removed.close()
        }
    }
}
