package com.ayuware.filemanager.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import com.ayuware.filemanager.BuildConfig
import java.io.File

object FileOpenHelper {

    fun hasAllFilesPermission(): Boolean {
        return Environment.isExternalStorageManager()
    }

    fun buildAllFilesPermissionIntent(context: Context): Intent {
        return runCatching {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }.getOrElse {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        }
    }

    fun openFileWithSystem(context: Context, file: File, mimeType: String): Result<Unit> {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(Intent.createChooser(intent, "Открыть с помощью"))
            } catch (_: ActivityNotFoundException) {
                throw IllegalStateException("Не найдено приложение для открытия файла (${file.extension})")
            }
        }
    }

    fun installApk(context: Context, file: File): Result<Unit> {
        if (!BuildConfig.CAN_INSTALL_APK) {
            return Result.failure(
                IllegalStateException("Установка APK отключена в версии для Google Play")
            )
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun shareFile(context: Context, file: File, mimeType: String): Result<Unit> {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Поделиться файлом"))
        }
    }
}
