package app.plyrs1.patches.jp_co_yamahamotor_yamahamotorcycleconnect_sccu

import app.morphe.patcher.patch.resourcePatch
import app.plyrs1.patches.shared.Constants.COMPATIBILITY_YCONNECT
import org.w3c.dom.Element

@Suppress("unused")
val enableDebuggablePatch = resourcePatch(
    name = "Enable Debuggable",
    description = "Sets android:debuggable=\"true\" on the application element in AndroidManifest.xml.",
    default = true
) {
    compatibleWith(COMPATIBILITY_YCONNECT)

    execute {
        document("AndroidManifest.xml").use { document ->
            val application = document.getElementsByTagName("application").item(0) as? Element
                ?: error("Missing <application> element in AndroidManifest.xml")
            application.setAttribute("android:debuggable", "true")
        }
    }
}
