package app.airnox.vault

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each source manifest asks the platform for — asserted against the FILES, because that is the only place
 * the question can be answered before something ships. */
class ManifestPermissionsTest {

    private fun manifest(sourceSet: String): String {
        // Unit tests run with the module directory as the working directory; walk up as a courtesy to any
        // runner that does not.
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/$sourceSet/AndroidManifest.xml")
            if (candidate.isFile) return candidate.readText()
            val nested = File(dir, "app/src/$sourceSet/AndroidManifest.xml")
            if (nested.isFile) return nested.readText()
            dir = dir.parentFile
        }
        error("no $sourceSet manifest found from ${File(".").absolutePath}")
    }

    private fun mainFile(path: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "src/main/$path"), File(dir, "app/src/main/$path"))) {
                if (candidate.isFile) return candidate.readText()
            }
            dir = dir.parentFile
        }
        error("no src/main/$path found from ${File(".").absolutePath}")
    }

    @Test
    fun `NFC is declared for every build, and HCE is never required hardware`() {
        val main = manifest("main")
        assertTrue("the NFC card needs the NFC permission", declaresPermission(main, "android.permission.NFC"))
        val hce = Regex("""<uses-feature[^>]*android:name="android\.hardware\.nfc\.hce"[^>]*>""").find(main)
        assertTrue("android.hardware.nfc.hce must be declared so it can be marked optional", hce != null)
        assertTrue("a phone without HCE is still a signer over Bluetooth and QR",
            hce!!.value.contains("""android:required="false""""))
    }

    @Test
    fun `only the NFC stack binds the card, which names the product AID and sleeps on the lock screen`() {
        val service = Regex("""<service[^>]*android:name="\.transport\.SapHceService"[^>]*>""").find(manifest("main"))
        assertTrue("the HCE service must be declared", service != null)
        assertTrue("any other app could drive the card", service!!.value.contains(
            """android:permission="android.permission.BIND_NFC_SERVICE""""))
        val aids = mainFile("res/xml/sap_apduservice.xml")
        assertTrue("a locked phone must not be selectable", aids.contains("""android:requireDeviceUnlock="true""""))
        assertEquals(
            "the product AID, F0 AIRNOX 01, and nothing else",
            listOf("F04149524E4F5801"),
            Regex("""<aid-filter[^>]*android:name="([0-9A-F]+)"""").findAll(aids).map { it.groupValues[1] }.toList(),
        )
        assertTrue("routed by AID alone", aids.contains("""android:category="other""""))
    }

    private fun declaresPermission(manifest: String, name: String) =
        Regex("""<uses-permission[^>]*android:name="$name"""").containsMatchIn(manifest)

    @Test
    fun `the camera is declared for every build`() {
        assertTrue(
            "three product screens open a camera; a release build without this cannot scan a host card",
            declaresPermission(manifest("main"), "android.permission.CAMERA"),
        )
    }

    @Test
    fun `no camera is ever required hardware`() {
        // Requesting CAMERA implies android.hardware.camera as REQUIRED unless the manifest says otherwise,
        // and a phone with no camera is still a perfectly good signer over Bluetooth. Declaring only
        // camera.any once left `aapt2 dump badging` reporting a hard requirement.
        val main = manifest("main")
        val features = Regex("""<uses-feature[^>]*android:name="(android\.hardware\.camera[^"]*)"[^>]*>""")
            .findAll(main).toList()
        assertEquals(
            "camera, camera.any and camera.autofocus must each be declared so each can be marked optional",
            setOf("android.hardware.camera", "android.hardware.camera.any", "android.hardware.camera.autofocus"),
            features.map { it.groupValues[1] }.toSet(),
        )
        for (feature in features) {
            assertTrue(
                "${feature.groupValues[1]} must be android:required=\"false\"",
                feature.value.contains("""android:required="false""""),
            )
        }
    }

    @Test
    fun `the attention cues may vibrate`() {
        // A normal permission, granted at install: the short vibration when a request arrives or a sync ends.
        assertTrue("VIBRATE must be declared", declaresPermission(manifest("main"), "android.permission.VIBRATE"))
    }

    @Test
    fun `the host may hide other apps' overlays`() {
        // A normal permission, granted at install; without it the host's window cannot hide them from Android 12.
        assertTrue(
            "HIDE_OVERLAY_WINDOWS must be declared",
            declaresPermission(manifest("main"), "android.permission.HIDE_OVERLAY_WINDOWS"),
        )
    }

    @Test
    fun `the main manifest asks for no network at all`() {
        assertFalse(
            "an offline signer's shipped manifest must not declare INTERNET",
            declaresPermission(manifest("main"), "android.permission.INTERNET"),
        )
    }

    @Test
    fun `a card-routed session may run in the background and announce what it holds`() {
        // A connected-device foreground service while a card-routed session runs, and the Android 13 notification
        // permission for a request that arrives meanwhile.
        val main = manifest("main")
        for (name in listOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
            "android.permission.POST_NOTIFICATIONS",
        )) {
            assertTrue("$name must be declared", declaresPermission(main, name))
        }
        val service = Regex("""<service[^>]*android:name="\.ui\.notify\.LinkService"[^>]*>""").find(main)?.value
        assertTrue("the link service is declared", service != null)
        assertTrue(service!!.contains("""android:foregroundServiceType="connectedDevice""""))
        assertTrue("nothing outside the app may start it", service.contains("""android:exported="false""""))
    }

    @Test
    fun `the auto-lock's deadline reaches only its own receiver, with no permission`() {
        val main = manifest("main")
        val receiver = Regex("""<receiver[^>]*android:name="\.ui\.shell\.AwayLockReceiver"[^>]*>""").find(main)?.value
        assertTrue("the receiver is declared", receiver != null)
        assertTrue("nothing outside the app may send to it", receiver!!.contains("""android:exported="false""""))
        for (name in listOf("android.permission.SCHEDULE_EXACT_ALARM", "android.permission.USE_EXACT_ALARM")) {
            assertFalse("$name is not asked for", declaresPermission(main, name))
        }
    }

    @Test
    fun `no source set's manifest asks for the network either`() {
        // A debug build is still a build a person installs, so no variant may ask for the network. Every
        // manifest under src/ is read, not a list, so a new source set cannot slip past.
        val manifests = sourceManifests()
        assertTrue("no manifest was found", manifests.isNotEmpty())
        for (file in manifests) {
            assertFalse(
                "${file.path} must not declare INTERNET",
                declaresPermission(file.readText(), "android.permission.INTERNET"),
            )
        }
    }

    private fun sourceManifests(): List<File> {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            for (src in listOf(File(dir, "src"), File(dir, "app/src"))) {
                val found = src.listFiles()?.map { File(it, "AndroidManifest.xml") }?.filter { it.isFile }
                if (!found.isNullOrEmpty()) return found
            }
            dir = dir.parentFile
        }
        error("no source sets found from ${File(".").absolutePath}")
    }
}
