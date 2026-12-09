package com.muedsa.plugscape

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.muedsa.plugscape.plugin.runtime.update.AppInstallerHandoff
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 在授权或打开安装器前确认这个 APK 能升级当前应用。最终签名校验由 Android 安装器负责。 */
internal suspend fun Activity.openAppUpdateInstaller(path: String, version: String): AppInstallerHandoff {
    val apk = File(path)
    withContext(Dispatchers.IO) { checkAppUpdateApk(apk, version) }
    return withContext(Dispatchers.Main.immediate) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
                return@withContext AppInstallerHandoff.PERMISSION_REQUIRED
            }
            val uri = FileProvider.getUriForFile(this@openAppUpdateInstaller, "$packageName.app-updates", apk)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
            AppInstallerHandoff.OPENED
        } catch (failure: ActivityNotFoundException) {
            throw IllegalStateException("设备没有提供可用的应用安装入口。", failure)
        } catch (failure: SecurityException) {
            throw IllegalStateException("系统未允许安装应用，请检查设备的安装权限。", failure)
        }
    }
}

@Suppress("DEPRECATION")
private fun Activity.checkAppUpdateApk(apk: File, version: String) {
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        PackageManager.GET_SIGNATURES
    }
    val archive = packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
        ?: error("无法读取下载的 APK 信息。")
    val installed = packageManager.getPackageInfo(packageName, flags)
    check(archive.packageName == packageName) { "发布包的应用标识与当前应用不同。" }
    check(archive.versionName == version) { "APK 版本与 GitHub 发行版不一致。" }
    check(PackageInfoCompat.getLongVersionCode(archive) > PackageInfoCompat.getLongVersionCode(installed)) {
        "发布包的 Android 版本编号未高于当前版本。"
    }
    check(archive.canUpgrade(installed)) { "发布包与当前安装的签名不兼容，无法覆盖升级。" }
}

@Suppress("DEPRECATION")
private fun PackageInfo.canUpgrade(installed: PackageInfo): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        val current = installed.signatures?.toSet().orEmpty()
        return current.isNotEmpty() && current == signatures?.toSet()
    }
    val current = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
    val archive = signingInfo ?: return false
    if (current.isEmpty()) return false
    if (current == archive.apkContentsSigners?.toSet()) return true
    // 单签名包可以轮换密钥。只接受新版已记录当前签名的情况，具体升级能力由系统验证。
    return current.size == 1 && !archive.hasMultipleSigners() && current.single() in archive.signingCertificateHistory.orEmpty()
}
