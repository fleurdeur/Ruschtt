package app.absentmotion.ui.home

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import app.absentmotion.platform.Context
import java.security.MessageDigest

// There is deliberately no pre-install judging of a downloaded APK any more:
// the platform installer is the final arbiter. These helpers only answer
// "can this install update itself in-app" (signers of the running app).

internal fun installedSigning(context: Context): Pair<Set<String>, Set<String>>? = runCatching {
    signers(packageInfo(context.packageManager, context.packageName))
}.getOrNull()

internal fun installerOf(context: Context): String? = runCatching {
    if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    else legacyInstaller(context.packageManager, context.packageName)
}.getOrNull()

@Suppress("DEPRECATION")
private fun legacyInstaller(manager: PackageManager, name: String): String? = manager.getInstallerPackageName(name)

private fun signers(info: PackageInfo): Pair<Set<String>, Set<String>> {
    val signing = if (Build.VERSION.SDK_INT >= 28) info.signingInfo else null
    if (Build.VERSION.SDK_INT >= 28 && signing != null) {
        val current = signing.apkContentsSigners.orEmpty().map(::fingerprint).toSet()
        val history = if (signing.hasMultipleSigners()) emptySet() else signing.signingCertificateHistory.orEmpty().map(::fingerprint).toSet()
        if (current.isNotEmpty()) return current to history
    }
    return legacySignatures(info).map(::fingerprint).toSet() to emptySet()
}

@Suppress("DEPRECATION")
private fun legacySignatures(info: PackageInfo): List<Signature> = info.signatures.orEmpty().filterNotNull()

private fun fingerprint(signature: Signature): String = hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())).lowercase(java.util.Locale.ROOT).replace(":", "")

@Suppress("DEPRECATION")
private fun packageInfo(manager: PackageManager, name: String): PackageInfo =
    if (Build.VERSION.SDK_INT >= 33) manager.getPackageInfo(name, PackageManager.PackageInfoFlags.of((PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES).toLong()))
    else legacyPackageInfo(manager, name)

@Suppress("DEPRECATION")
private fun legacyPackageInfo(manager: PackageManager, name: String): PackageInfo =
    manager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)
