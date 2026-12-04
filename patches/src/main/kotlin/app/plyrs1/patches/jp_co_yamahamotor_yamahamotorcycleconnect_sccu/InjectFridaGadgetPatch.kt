package app.plyrs1.patches.jp_co_yamahamotor_yamahamotorcycleconnect_sccu

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.intOption
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import app.plyrs1.patches.shared.Constants.COMPATIBILITY_YCONNECT
import org.tukaani.xz.XZInputStream
import org.w3c.dom.Element
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val DEFAULT_FRIDA_VERSION = "17.30.2"

private val fridaGadgetBytecodePatch = bytecodePatch(
    description = "Loads libfrida-gadget.so at the start of SccuApplication.onCreate()."
) {
    compatibleWith(COMPATIBILITY_YCONNECT)

    execute {
        SccuApplicationOnCreateFingerprint.method.addInstructions(
            0,
            """
                const-string v0, "frida-gadget"
                invoke-static {v0}, Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V
            """
        )
    }
}

@Suppress("unused")
val injectFridaGadgetPatch = resourcePatch(
    name = "Inject Frida Gadget",
    description = "Embeds libfrida-gadget.so (arm64-v8a) and its config into the APK and loads it in SccuApplication.onCreate().",
    default = true
) {
    compatibleWith(COMPATIBILITY_YCONNECT)
    dependsOn(fridaGadgetBytecodePatch)

    val fridaVersion by stringOption(
        key = "fridaVersion",
        default = DEFAULT_FRIDA_VERSION,
        title = "Frida Version",
        description = "Frida release version to download if gadgetPath is not set."
    )

    val gadgetPath by stringOption(
        key = "gadgetPath",
        default = "",
        title = "Local Frida Gadget Path",
        description = "Optional path to a local arm64-v8a libfrida-gadget.so file (skips download)."
    )

    val listenAddress by stringOption(
        key = "listenAddress",
        default = "127.0.0.1",
        title = "Listen Address",
        description = "IP address for Frida Gadget listener."
    )

    val listenPort by intOption(
        key = "listenPort",
        default = 27042,
        title = "Listen Port",
        description = "TCP port for Frida Gadget listener."
    )

    val pauseOnLaunch by booleanOption(
        key = "pauseOnLaunch",
        default = false,
        title = "Pause on Launch",
        description = "If true, sets on_load=\"wait\" so Frida must attach before app startup continues."
    )

    execute {
        val gadgetSource = resolveFridaGadget(
            localPath = gadgetPath?.trim().orEmpty(),
            version = fridaVersion?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_FRIDA_VERSION
        )

        val targetLib = get("lib/arm64-v8a/libfrida-gadget.so", copy = false)
        targetLib.parentFile?.mkdirs()
        gadgetSource.copyTo(targetLib, overwrite = true)

        val onLoadMode = if (pauseOnLaunch == true) "wait" else "resume"
        val host = listenAddress?.trim().takeUnless { it.isNullOrEmpty() } ?: "127.0.0.1"
        val port = listenPort ?: 27042

        val configJson = """
            {
              "interaction": {
                "type": "listen",
                "address": "$host",
                "port": $port,
                "on_port_conflict": "fail",
                "on_load": "$onLoadMode"
              }
            }
        """.trimIndent()

        val targetConfig = get("lib/arm64-v8a/libfrida-gadget.config.so", copy = false)
        targetConfig.parentFile?.mkdirs()
        targetConfig.writeText(configJson)

        // Ensure Android PackageManager extracts both libfrida-gadget.so and
        // libfrida-gadget.config.so to nativeLibraryDir on disk.
        document("AndroidManifest.xml").use { document ->
            val application = document.getElementsByTagName("application").item(0) as? Element
                ?: throw PatchException("Missing <application> element in AndroidManifest.xml")
            application.setAttribute("android:extractNativeLibs", "true")
        }
    }
}

private fun resolveFridaGadget(localPath: String, version: String): File {
    if (localPath.isNotEmpty()) {
        val file = File(localPath)
        if (!file.isFile) {
            throw PatchException("Provided gadgetPath does not exist: $localPath")
        }
        return file
    }

    val cacheDir = File(System.getProperty("java.io.tmpdir"), "morphe-frida-gadget")
    cacheDir.mkdirs()
    val cachedFile = File(cacheDir, "frida-gadget-$version-android-arm64.so")
    if (cachedFile.isFile && cachedFile.length() > 0L) {
        return cachedFile
    }

    val url = "https://github.com/frida/frida/releases/download/$version/frida-gadget-$version-android-arm64.so.xz"
    val tempFile = File(cacheDir, "frida-gadget-$version-android-arm64.so.tmp")
    try {
        openFollowRedirects(url).use { rawStream ->
            XZInputStream(rawStream).use { xzStream ->
                tempFile.outputStream().use { out ->
                    xzStream.copyTo(out)
                }
            }
        }
        if (!tempFile.renameTo(cachedFile)) {
            tempFile.copyTo(cachedFile, overwrite = true)
            tempFile.delete()
        }
        return cachedFile
    } catch (e: Exception) {
        tempFile.delete()
        throw PatchException(
            "Failed to download/extract Frida Gadget $version from $url (or set gadgetPath option): ${e.message}",
            e
        )
    }
}

private fun openFollowRedirects(urlString: String, maxRedirects: Int = 5) = run {
    var currentUrl = urlString
    var redirects = 0
    var connection: HttpURLConnection
    while (true) {
        connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "morphe-patches-frida-gadget")
        }
        val status = connection.responseCode
        if (status in 300..399) {
            val location = connection.getHeaderField("Location")
                ?: throw PatchException("HTTP $status redirect without Location header for $currentUrl")
            connection.disconnect()
            if (redirects++ >= maxRedirects) {
                throw PatchException("Too many redirects downloading $urlString")
            }
            currentUrl = URL(URL(currentUrl), location).toString()
        } else if (status in 200..299) {
            break
        } else {
            connection.disconnect()
            throw PatchException("HTTP $status downloading $currentUrl")
        }
    }
    connection.inputStream
}
