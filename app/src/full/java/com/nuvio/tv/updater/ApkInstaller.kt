package com.nuvio.tv.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.nuvio.tv.BuildConfig
import java.io.File

object ApkInstaller {

    /** Install sessions accept dex metadata from Android 9. */
    val supportsDexMetadata: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(context: Context): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            null
        }
    }

    /**
     * Installs [apkFile] as an update of this app through a PackageInstaller session, adding the APK's own dex
     * metadata so the new version is compiled at install time. A [background] install asks the system to skip the
     * confirmation screen, which Android 12+ allows for an app updating itself; elsewhere the system still asks.
     * The outcome arrives in [UpdateInstallResultReceiver].
     */
    fun install(
        context: Context,
        apkFile: File,
        background: Boolean,
        withDexMetadata: Boolean = true
    ) {
        val dexMetadata = if (withDexMetadata) {
            UpdateDexMetadata.extract(apkFile, Build.VERSION.SDK_INT, File(apkFile.parentFile, "update.dm"))
        } else {
            null
        }
        commitSession(context, apkFile, dexMetadata, background, retryWith = apkFile)
    }

    private fun commitSession(
        context: Context,
        apkFile: File,
        dexMetadata: File?,
        background: Boolean,
        retryWith: File?
    ) {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Sessions default to internal-only, which the system rejects for an app the user moved to adopted
            // storage. Auto keeps the update on the volume the app is already on.
            setInstallLocation(PackageInfo.INSTALL_LOCATION_AUTO)
            if (background && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = packageInstaller.createSession(params)
        try {
            packageInstaller.openSession(sessionId).use { session ->
                session.writeFile("base.apk", apkFile)
                dexMetadata?.let { session.writeFile("base.dm", it) }
                if (!background) UpdateRelaunchReceiver.requestReopen(context)
                session.commit(
                    UpdateInstallResultReceiver.statusReceiver(
                        context = context,
                        sessionId = sessionId,
                        apkFile = retryWith,
                        background = background,
                        withDexMetadata = dexMetadata != null
                    ).intentSender
                )
            }
        } catch (e: Exception) {
            packageInstaller.abandonSession(sessionId)
            throw e
        } finally {
            dexMetadata?.delete()
        }
    }

    /** Whether [compileInstalled] can work here: from Android 9, for an app that is one APK. */
    fun canCompileInstalled(context: Context): Boolean =
        supportsDexMetadata && context.applicationInfo.splitSourceDirs.isNullOrEmpty()

    /**
     * Has Android compile the version that is installed. An app cannot ask for that itself, but an install that
     * comes with dex metadata is compiled, so this installs the app's own APK over itself. Its data stays.
     * Throws when the APK has no dex metadata for this Android version, as nothing would be gained.
     */
    fun compileInstalled(context: Context) {
        val apkFile = File(context.applicationInfo.sourceDir)
        val dexMetadata = checkNotNull(
            UpdateDexMetadata.extract(apkFile, Build.VERSION.SDK_INT, File(context.cacheDir, "optimize.dm"))
        ) { "No dex metadata for API ${Build.VERSION.SDK_INT}" }
        // No APK to try again with: without the metadata a second install would change nothing.
        commitSession(context, apkFile, dexMetadata, background = false, retryWith = null)
    }

    /**
     * Hands the APK to the system installer screen, which stays up while the app is closed for the install and
     * offers to open it again.
     */
    fun launchSystemInstaller(context: Context, apkFile: File) {
        UpdateRelaunchReceiver.cancelReopen(context)
        val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apkFile)

        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
    }

    private fun PackageInstaller.Session.writeFile(name: String, file: File) {
        file.inputStream().use { input ->
            openWrite(name, 0, file.length()).use { output ->
                input.copyTo(output)
                fsync(output)
            }
        }
    }
}
