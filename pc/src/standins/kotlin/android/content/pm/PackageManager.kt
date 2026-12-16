package android.content.pm

open class PackageInfo {
    @JvmField var versionName: String? = app.absentmotion.desk.DeskInfo.version
    @JvmField var versionCode: Int = 0
    @JvmField var lastUpdateTime: Long = app.absentmotion.desk.DeskInfo.stamp
    @JvmField var firstInstallTime: Long = 0
    @JvmField var packageName: String = "app.absentmotion"
    @JvmField var activities: Array<ActivityInfo>? = null
    val longVersionCode: Long get() = versionCode.toLong()
}

open class ActivityInfo {
    @JvmField var name: String = ""
    @JvmField var packageName: String = "app.absentmotion"
}

open class PackageManager {
    open fun getPackageInfo(name: String, flags: Int): PackageInfo = PackageInfo()
    open fun getPackageInfo(name: String, flags: PackageInfoFlags): PackageInfo = PackageInfo()
    open fun hasSystemFeature(name: String): Boolean = false
    open fun getActivityInfo(component: android.content.ComponentName, flags: Int): ActivityInfo = ActivityInfo()
    open fun getComponentEnabledSetting(component: android.content.ComponentName): Int = COMPONENT_ENABLED_STATE_DEFAULT
    open fun setComponentEnabledSetting(component: android.content.ComponentName, newState: Int, flags: Int) {}
    open fun getLaunchIntentForPackage(pkg: String): android.content.Intent? = null
    open fun getApplicationIcon(pkg: String): android.graphics.drawable.Drawable = android.graphics.drawable.Drawable()
    class PackageInfoFlags private constructor(val value: Long) { companion object { @JvmStatic fun of(v: Long) = PackageInfoFlags(v) } }
    companion object {
        const val PERMISSION_GRANTED = 0
        const val PERMISSION_DENIED = -1
        const val GET_SIGNATURES = 64
        const val GET_SIGNING_CERTIFICATES = 134217728
        const val GET_ACTIVITIES = 1
        const val COMPONENT_ENABLED_STATE_DEFAULT = 0
        const val COMPONENT_ENABLED_STATE_ENABLED = 1
        const val COMPONENT_ENABLED_STATE_DISABLED = 2
        const val DONT_KILL_APP = 1
        val Desktop = PackageManager()
    }
}
