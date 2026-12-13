package com.instatv.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/** Keep the APK private until the system installer needs read access. */
class UpdateInstaller(private val activity: Activity) {
    private val context = activity.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var ready: File? = null
    private var awaitingPermission = false
    var downloading = false
        private set

    fun download(asset: ReleaseAsset, done: (Boolean) -> Unit) {
        if (downloading) return
        downloading = true
        ready = null
        Thread({
            val verified = runCatching {
                val directory = File(context.cacheDir, "updates")
                val file = asset.download(directory)
                check(compatible(file, asset.tag))
                directory.listFiles()?.filter { it != file && it.extension == "apk" }?.forEach { it.delete() }
                file
            }.getOrNull()
            main.post {
                downloading = false
                if (activity.isDestroyed || activity.isFinishing) return@post
                ready = verified
                done(verified != null)
            }
        }, "release-download").start()
    }

    @Suppress("DEPRECATION")
    private fun compatible(file: File, tag: String): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val update = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
        if (update.packageName != context.packageName || update.versionName != tag.removePrefix("v")) return false
        fun android.content.pm.PackageInfo.signer() = if (Build.VERSION.SDK_INT >= 28)
            signingInfo?.apkContentsSigners?.singleOrNull() else signatures?.singleOrNull()
        val signer = installed.signer() ?: return false
        return signer == update.signer() && androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(update) >
            androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(installed)
    }

    fun prompt(): String? {
        val file = ready?.takeIf { it.isFile } ?: return "Update file missing. Check for updates again."
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName))
            if (runCatching { activity.startActivity(settings) }.isSuccess) {
                awaitingPermission = true
                return "Allow installs from InstaTV, then press Back."
            }
            // Some Fire OS versions use a global setting and handle it inside the installer.
        }
        return try {
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".updates", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            null
        } catch (_: RuntimeException) {
            "Couldn’t open the installer. Enable installs from InstaTV in TV settings."
        }
    }

    fun resume(): String? {
        if (!awaitingPermission) return null
        awaitingPermission = false
        return if (Build.VERSION.SDK_INT >= 26 && activity.packageManager.canRequestPackageInstalls()) prompt()
            else "Installation cancelled. Retry from Settings."
    }
}
