package app.absentmotion.platform

import android.os.Build

/** The chip family a device belongs to, so defaults can follow the hardware. */
internal enum class SocVendor { Qualcomm, MediaTek, Kirin, Exynos, Google, Unisoc, Other }

internal data class SocProfile(
    val vendor: SocVendor,
    /** Marketing series, e.g. "Helio G", "Dimensity", "Snapdragon", "Kirin", "Exynos". */
    val series: String,
    /** Graphics family, e.g. "Adreno", "Mali", "Xclipse". */
    val gpu: String,
    /** The family is weak enough for the lighter preview defaults; null means no opinion. */
    val weak: Boolean? = null,
)

/**
 * What the hardware is, from Build fields (SOC_* on Android 12+).
 *
 * This is a hint source only: runtime proofs (GpuCheck, VulkanProbe, the encoder
 * report, AI GPU probes) stay authoritative, and the user's own choice
 * (settings.openGl) overrides everything here.
 */
internal object DeviceProfile {
    val current: SocProfile by lazy { detect() }

    private fun detect(): SocProfile {
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ""
        val all = "${Build.HARDWARE} ${Build.MANUFACTURER} ${Build.MODEL} $soc".lowercase()
        fun has(vararg words: String) = words.any { it in all }
        return when {
            // Checked before Samsung/others: many of their phones ship Qualcomm.
            has("qcom", "qualcomm", "snapdragon") -> SocProfile(SocVendor.Qualcomm, "Snapdragon", "Adreno")
            has("mediatek", "mt6", "mt8", "mt9", "dimensity") ->
                SocProfile(SocVendor.MediaTek, if (has("dimensity")) "Dimensity" else if (has("helio")) "Helio" else "MediaTek", "Mali",
                    weak = if (has("helio g")) true else null)
            has("kirin", "hisilicon", "hi6", "hi3") -> SocProfile(SocVendor.Kirin, "Kirin", "Mali")
            has("exynos", "samsung", "s5e") -> SocProfile(SocVendor.Exynos, "Exynos", if (has("xclipse", "amd")) "Xclipse" else "Mali")
            has("tensor", "google") -> SocProfile(SocVendor.Google, "Tensor", "Mali")
            has("unisoc", "spreadtrum", "sc98") -> SocProfile(SocVendor.Unisoc, "Unisoc", "Mali")
            else -> SocProfile(SocVendor.Other, "Unknown", "Unknown")
        }
    }
}
