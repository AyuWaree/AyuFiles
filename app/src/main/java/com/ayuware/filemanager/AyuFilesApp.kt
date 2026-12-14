package com.ayuware.filemanager

import android.app.Application
import com.ayuware.filemanager.data.fs.FileSystemRegistry
import com.ayuware.filemanager.data.fs.FileTransferEngine
import com.ayuware.filemanager.data.prefs.AppPreferences
import com.ayuware.filemanager.service.EmbeddedFtpServer
import com.topjohnwu.superuser.Shell

class AppContainer(app: Application) {
    val prefs = AppPreferences(app)
    val fsRegistry = FileSystemRegistry(prefs)
    val transferEngine = FileTransferEngine(fsRegistry)
    val ftpServer = EmbeddedFtpServer(fsRegistry)
}

class AyuFilesApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        Shell.enableVerboseLogging = BuildConfig.DEBUG
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setFlags(Shell.FLAG_MOUNT_MASTER)
                .setTimeout(10)
        )
        container = AppContainer(this)
    }
}
