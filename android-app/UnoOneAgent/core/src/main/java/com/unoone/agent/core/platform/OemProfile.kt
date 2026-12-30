package com.unoone.agent.core.platform

/** Vendor background-policy families. Pure and unit-tested so the guidance and the settings
 *  intents stay in step, and so a phone we have never seen gets a correct, honest instruction. */
object OemProfile {
    enum class Family { XIAOMI, SAMSUNG, HUAWEI, OPLUS, VIVO, TRANSSION, ASUS, MEIZU, GOOGLE_STOCK, GENERIC }

    fun of(manufacturer: String?): Family {
        val m = manufacturer?.lowercase().orEmpty()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> Family.XIAOMI
            m.contains("samsung") -> Family.SAMSUNG
            m.contains("huawei") || m.contains("honor") -> Family.HUAWEI
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") || m.contains("oplus") -> Family.OPLUS
            m.contains("vivo") || m.contains("iqoo") -> Family.VIVO
            m.contains("tecno") || m.contains("infinix") || m.contains("itel") || m.contains("transsion") -> Family.TRANSSION
            m.contains("asus") -> Family.ASUS
            m.contains("meizu") -> Family.MEIZU
            m.contains("google") || m.contains("motorola") || m.contains("nokia") || m.contains("nothing") ||
                m.contains("sony") || m.contains("fairphone") || m.contains("essential") -> Family.GOOGLE_STOCK
            else -> Family.GENERIC
        }
    }

    /** One line the owner can follow, in their phone's own vocabulary. */
    fun guidance(family: Family): String = when (family) {
        Family.XIAOMI -> "Autostart: Settings → Apps → Manage apps → UnoOne → Autostart ON. Battery: App battery saver → No restrictions."
        Family.SAMSUNG -> "Battery: Settings → Battery → Background usage limits → Never sleeping apps → add UnoOne."
        Family.HUAWEI -> "App launch: Settings → Battery → App launch → UnoOne → Manage manually, allow all."
        Family.OPLUS -> "Auto-launch: Settings → Apps → Auto-launch → allow UnoOne. Battery: allow background activity."
        Family.VIVO -> "Battery: Settings → Battery → High background power consumption → allow UnoOne."
        Family.TRANSSION -> "Phone Master → Power saving → allow UnoOne in the background."
        Family.ASUS -> "Auto-start Manager: allow UnoOne to start in the background."
        Family.MEIZU -> "Permissions → Background management → allow UnoOne."
        Family.GOOGLE_STOCK -> "Battery: Settings → Apps → UnoOne → Battery → Unrestricted."
        Family.GENERIC -> "Battery: Settings → Apps → UnoOne → Battery → Unrestricted; allow background activity if your phone offers it."
    }

    /** Settings screens that often exist for the family, most specific first; each is probed. */
    fun autostartComponents(family: Family): List<Pair<String, String>> = when (family) {
        Family.XIAOMI -> listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity")
        Family.HUAWEI -> listOf(
            "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity")
        Family.OPLUS -> listOf(
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.StartupAppListActivity",
            "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
            "com.oneplus.security" to "com.oneplus.security.network.oplaunch.AutoLaunchActivity")
        Family.VIVO -> listOf(
            "com.vivo.abe" to "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
        Family.TRANSSION -> listOf(
            "com.transsion.phonemaster" to "com.itel.app.modelmanagement.activity.MemoryAccelerationActivity",
            "com.transsion.phonemaster" to "com.transsion.phonemaster.ui.MainActivity")
        Family.ASUS -> listOf(
            "com.asus.mobilemanager" to "com.asus.mobilemanager.powersaver.PowerSaverActivity")
        Family.MEIZU -> listOf(
            "com.meizu.safe" to "com.meizu.safe.permission.SmartBGActivity")
        Family.SAMSUNG, Family.GOOGLE_STOCK, Family.GENERIC -> emptyList()
    }
}
