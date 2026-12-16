package app.absentmotion.ui.home

import app.absentmotion.platform.versionCodeLong
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import app.absentmotion.platform.Context
import java.io.File
import java.security.MessageDigest

internal const val VARIANT_KEY = "app.absentmotion.variant"

internal data class ApkFacts(
    val packageName: String, val versionCode: Long, val versionName: String?, val variant: String?,
    val signers: Set<String>, val history: Set<String> = emptySet(),
)

internal data class InstalledApp(val packageName: String, val versionCode: Long, val versionName: String, val variant: String, val signers: Set<String>, val history: Set<String> = emptySet())

/**
 * Whether [current] (the APK being installed) is allowed to replace the running
 * [installed] app.
 *
 * Qualifies when:
 *  - the APK carries exactly the installed key set (the normal case);
 *  - the APK's rotation history names an installed key, or the installed app's
 *    history names one of the APK's keys — either direction of a signed rotation,
 *    which is what lets a key change install over the running app instead of
 *    demanding a reinstall.
 *
 * The single-signer-only rule this replaced returned false whenever a device
 * reported anything other than exactly one signer, which surfaced as
 * "signed with a different key" even when the keys matched.
 */
internal fun signersMatch(installed: Set<String>, current: Set<String>, history: Set<String>, installedHistory: Set<String> = emptySet()): Boolean {
    if (installed.isEmpty() || current.isEmpty()) return false
    if (current == installed) return true
    // A signed rotation: the APK's history names every installed key and every one
    // of its own, so the change is provably the same publisher moving forward.
    // Anything short of that — a superset, a subset, a stray extra signer — is a
    // different key set and is refused.
    if (installed.all { it in history } && current.all { it in history }) return true
    // The installed app has already rotated to this APK's key set.
    return current.all { it in installedHistory }
}

internal fun judgeApk(apk: ApkFacts?, installed: InstalledApp, version: String): UpdateFailure? {
    apk ?: return UpdateFailure.WrongApp
    if (apk.packageName != installed.packageName) return UpdateFailure.WrongApp
    fun norm(values: Set<String>) = values.mapTo(HashSet()) { it.lowercase(java.util.Locale.ROOT).replace(":", "") }
    val apkSigners = norm(apk.signers)
    val apkHistory = norm(apk.history)
    val signerOk = signersMatch(norm(installed.signers), apkSigners, apkHistory, norm(installed.history)) ||
        // Signed by any key this app has been published with. Only their holder
        // can produce such an APK, and the platform installer still enforces that
        // it matches the installed app, so a device that misreports the installed
        // signers must not block a genuine release update.
        apkSigners.any { it in RELEASE_SIGNERS } || apkHistory.any { it in RELEASE_SIGNERS }
    if (!signerOk) return UpdateFailure.Signature
    // Flavour (variant meta-data) is the user's choice now: every published build
    // is offered, and same package + signer + newer version is sufficient. The
    // platform installer still enforces the signer match.
    if (apk.versionName != version || apk.versionCode <= installed.versionCode || isNewer(version, installed.versionName) != true) return UpdateFailure.NotNewer
    return null
}

internal fun installedApp(context: Context, versionName: String): InstalledApp? = runCatching {
    val info = packageInfo(context.packageManager, context.packageName)
    val (current, history) = signers(info)
    InstalledApp(context.packageName, info.versionCodeLong, versionName, app.absentmotion.BuildConfig.FLAVOR, current, history)
}.getOrNull()

internal fun installedSigning(context: Context): Pair<Set<String>, Set<String>>? = runCatching {
    signers(packageInfo(context.packageManager, context.packageName))
}.getOrNull()

internal fun installerOf(context: Context): String? = runCatching {
    if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    else legacyInstaller(context.packageManager, context.packageName)
}.getOrNull()

@Suppress("DEPRECATION")
private fun legacyInstaller(manager: PackageManager, name: String): String? = manager.getInstallerPackageName(name)

internal fun apkFacts(context: Context, file: File): ApkFacts? = runCatching {
    val info = archiveInfo(context.packageManager, file.path) ?: return null
    val (current, history) = signers(info)
    ApkFacts(info.packageName, info.versionCodeLong, info.versionName, info.applicationInfo?.metaData?.getString(VARIANT_KEY), current, history)
}.getOrNull()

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

@Suppress("DEPRECATION")
private fun archiveInfo(manager: PackageManager, path: String): PackageInfo? =
    if (Build.VERSION.SDK_INT >= 33) {
        manager.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of((PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES or PackageManager.GET_META_DATA).toLong()))
    } else legacyArchiveInfo(manager, path)

@Suppress("DEPRECATION")
private fun legacyArchiveInfo(manager: PackageManager, path: String): PackageInfo? =
    manager.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES or PackageManager.GET_META_DATA)
