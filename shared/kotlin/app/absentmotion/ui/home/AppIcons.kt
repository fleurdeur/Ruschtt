package app.absentmotion.ui.home

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.library.AppSettings
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class AppIconVariant(val key: String, val alias: String, @DrawableRes val icon: Int, @StringRes val label: Int)

internal val AppIconVariants = listOf(
    AppIconVariant("original", "IconOriginal", R.mipmap.ic_launcher, R.string.app_icon_original),
    AppIconVariant("vanilla", "IconVanilla", R.mipmap.ic_launcher_vanilla, R.string.app_icon_vanilla),
    AppIconVariant("christmas", "IconChristmas", R.mipmap.ic_launcher_christmas, R.string.app_icon_christmas),
    AppIconVariant("alya", "IconAlya", R.mipmap.ic_launcher_alya, R.string.app_icon_alya),
    AppIconVariant("sakura", "IconSakura", R.mipmap.ic_launcher_sakura, R.string.app_icon_sakura),
    AppIconVariant("ocean", "IconOcean", R.mipmap.ic_launcher_ocean, R.string.app_icon_ocean),
)

internal object AppIconSwitcher {
    /**
     * Finds the manifest activity-alias component for [alias]. The aliases are
     * declared relative (`.IconOriginal`) under the manifest package
     * (`app.absentmotion`), while the applicationId is `com.fleurdeur.ruschtt`, so
     * the component class is NOT "<applicationId>.IconOriginal". Probe the
     * known forms, then fall back to discovering the alias from the package's
     * activity list. Returns null when the alias truly is not declared.
     */
    private fun aliasComponent(pm: PackageManager, pkg: String, alias: String): ComponentName? {
        for (cls in listOf("app.absentmotion.$alias", "$pkg.$alias")) {
            val candidate = ComponentName(pkg, cls)
            if (runCatching { pm.getActivityInfo(candidate, 0); true }.getOrDefault(false)) return candidate
        }
        val infos = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities
        }.getOrNull() ?: return null
        val found = infos.firstOrNull { it.name.endsWith(".$alias") } ?: return null
        return ComponentName(pkg, found.name)
    }

    /** Enables exactly one launcher alias, persists the choice, restarts.
     *  The chosen alias is enabled FIRST and the others disabled only after
     *  that succeeds, so there is never a moment with no launcher icon
     *  (the base activity has no LAUNCHER entry of its own). If the chosen
     *  alias cannot be resolved/enabled, nothing changes at all. Every
     *  PackageManager call is guarded: failures degrade silently. */
    fun apply(context: Context, settings: AppSettings, variant: AppIconVariant) {
        val pm = context.packageManager
        val pkg = context.packageName
        val components = AppIconVariants.mapNotNull { candidate ->
            aliasComponent(pm, pkg, candidate.alias)?.let { candidate to it }
        }
        val chosen = components.firstOrNull { it.first.key == variant.key } ?: return
        val enabled = runCatching {
            pm.setComponentEnabledSetting(
                chosen.second,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            true
        }.getOrDefault(false)
        if (!enabled) return
        for ((candidate, component) in components) {
            if (candidate.key == variant.key) continue
            runCatching {
                pm.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
        settings.appIconVariant = variant.key
        val launch = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        } ?: return
        runCatching { context.startActivity(launch) }
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 350)
    }

    /**
     * Self-heal for installs left with no enabled launcher alias (e.g. an
     * older switcher that disabled everything before failing): if no alias
     * is effectively enabled, re-enable the persisted variant (or Original).
     * Cheap probes only; writes happen solely in the broken state.
     */
    fun ensureOneEnabled(context: Context, settings: AppSettings) {
        val pm = context.packageManager
        val pkg = context.packageName
        val components = AppIconVariants.mapNotNull { candidate ->
            aliasComponent(pm, pkg, candidate.alias)?.let { candidate to it }
        }
        if (components.isEmpty()) return
        fun effectivelyEnabled(candidate: AppIconVariant, component: ComponentName): Boolean {
            val state = runCatching { pm.getComponentEnabledSetting(component) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            return when (state) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
                // DEFAULT follows the manifest: only Original ships enabled.
                else -> candidate.key == "original"
            }
        }
        if (components.any { (candidate, component) -> effectivelyEnabled(candidate, component) }) return
        val target = components.firstOrNull { it.first.key == settings.appIconVariant }
            ?: components.firstOrNull { it.first.key == "original" }
            ?: components.firstOrNull()
            ?: return
        runCatching {
            pm.setComponentEnabledSetting(
                target.second,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    /** Custom image: Android launcher icons must be packaged resources, so a
     *  user image becomes a pinned home-screen shortcut with that icon. */
    suspend fun pinCustom(context: Context, uri: android.net.Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 512 && inSampleSize < 16) inSampleSize *= 2
            }
            val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return@runCatching false
            val scaled = if (bitmap.width > 192 || bitmap.height > 192) {
                android.graphics.Bitmap.createScaledBitmap(bitmap, 192, 192, true)
            } else bitmap
            val file = File(context.filesDir, "custom-launcher-icon.png")
            file.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val shortcutManager = context.getSystemService(android.content.pm.ShortcutManager::class.java)
            if (shortcutManager == null || !shortcutManager.isRequestPinShortcutSupported) return@runCatching false
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: return@runCatching false
            val info = android.content.pm.ShortcutInfo.Builder(context, "ruschtt-custom")
                .setShortLabel("Ruschtt")
                .setIcon(android.graphics.drawable.Icon.createWithBitmap(scaled))
                .setIntent(launch)
                .build()
            shortcutManager.requestPinShortcut(info, null)
        }.getOrDefault(false)
    }
}

/** Launcher icons are adaptive-icon XML on API 26+ for the Original variant;
 *  painterResource() only accepts vectors/rasters, so rasterize the drawable. */
@Composable
private fun RasterizedIcon(@DrawableRes resId: Int, modifier: Modifier) {
    val context = LocalContext.current
    val bitmap = remember(resId, context) {
        runCatching {
            val drawable = androidx.core.content.ContextCompat.getDrawable(context, resId)
                ?: context.packageManager.getApplicationIcon(context.packageName)
            val size = 192
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(android.graphics.Canvas(bmp))
            bmp.asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(bitmap, null, modifier)
    } else {
        Box(modifier.background(Am.PanelInset))
    }
}

@Composable
internal fun AppIconsSection(settings: AppSettings) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(settings.appIconVariant) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = AppIconSwitcher.pinCustom(context, uri)
                app.absentmotion.platform.Toast.makeText(
                    context,
                    context.getString(if (ok) R.string.app_icon_custom_added else R.string.app_icon_custom_note),
                    app.absentmotion.platform.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp)) {
        Text(
            stringResource(R.string.settings_app_icons),
            color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 15.dp, top = 8.dp, bottom = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 15.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            for (variant in AppIconVariants) {
                val active = selected == variant.key
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp)) {
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(14.dp))
                            .border(if (active) 2.dp else 0.dp, if (active) Am.Accent else Color.Transparent, RoundedCornerShape(14.dp))
                            .clickable {
                                selected = variant.key
                                AppIconSwitcher.apply(context, settings, variant)
                            },
                        Alignment.Center,
                    ) {
                        RasterizedIcon(variant.icon, Modifier.size(52.dp))
                    }
                    Text(
                        stringResource(variant.label),
                        color = if (active) Am.Accent else Am.HomeMid,
                        fontSize = 10.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp)) {
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Am.PanelInset)
                        .clickable { picker.launch("image/*") },
                    Alignment.Center,
                ) {
                    Text("+", color = Am.Accent, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    stringResource(R.string.app_icon_custom),
                    color = Am.HomeMid, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        Text(
            stringResource(R.string.app_icon_custom_note),
            color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp,
            modifier = Modifier.padding(start = 15.dp, end = 15.dp, top = 8.dp, bottom = 4.dp),
        )
    }
}
