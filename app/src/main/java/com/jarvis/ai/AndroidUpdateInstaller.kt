package com.jarvis.ai

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Verifies package identity, version and signing certificate before handing an update to Android. */
internal object AndroidUpdateInstaller {
    fun install(activity: Activity, apk: File): String {
        require(apk.isFile && apk.length() > 0) { "APK file is missing or empty." }
        val root = File(activity.cacheDir, "jarvis-ci-apk").canonicalFile
        val candidate = apk.canonicalFile
        require(candidate.parentFile == root) { "APK is outside the verified CI artifact directory." }

        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = activity.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error("APK metadata cannot be read.")
        val installed = activity.packageManager.getPackageInfo(activity.packageName, flags)
        require(archive.packageName == activity.packageName) {
            "Package ID mismatch: expected ${activity.packageName}, got ${archive.packageName}."
        }
        require(archive.longVersionCode > installed.longVersionCode) {
            "APK version ${archive.longVersionCode} is not newer than installed version ${installed.longVersionCode}."
        }
        val expected = installed.signingInfo?.apkContentsSigners.orEmpty().map { sha256(it.toByteArray()) }.toSet()
        val actual = archive.signingInfo?.apkContentsSigners.orEmpty().map { sha256(it.toByteArray()) }.toSet()
        require(expected.isNotEmpty() && expected == actual) {
            "APK signing certificate differs from the installed application. Update rejected."
        }

        if (!activity.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}"))
            activity.startActivity(settings)
            return "INSTALL_PERMISSION_REQUIRED: allow Jarvis to install updates in Android settings, return to Jarvis, then retry."
        }

        val installer = activity.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(activity.packageName)
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        val sessionId = installer.createSession(params)
        activity.getSharedPreferences("jarvis_update", 0).edit().putLong("expected_version", archive.longVersionCode).apply()
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    FileInputStream(apk).use { input -> input.copyTo(output, 64 * 1024) }
                    session.fsync(output)
                }
                val callback = Intent(activity, InstallStatusReceiver::class.java)
                val pending = PendingIntent.getBroadcast(activity, sessionId, callback,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
        return "INSTALL_SESSION_COMMITTED: Android package installer will request user confirmation. This does not yet prove installation succeeded."
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Receives PackageInstaller status and launches Android's explicit confirmation UI when required. */
class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirmation != null) {
                    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmation)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                val expected = context.getSharedPreferences("jarvis_update", 0).getLong("expected_version", -1L)
                val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(-1L)
                val verified = expected > 0 && installed >= expected
                Toast.makeText(context,
                    if (verified) "Джарвис обновлён до версии $installed."
                    else "Android сообщил об установке, но версия не подтверждена (ожидалась $expected, обнаружена $installed).",
                    Toast.LENGTH_LONG).show()
                if (verified) {
                    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(launch) }
                    }
                }
            }
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                Toast.makeText(context, "Не удалось установить обновление: $message", Toast.LENGTH_LONG).show()
            }
        }
    }
}
