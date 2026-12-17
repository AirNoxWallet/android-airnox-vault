package app.airnox.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Nothing the app writes leaves the device through Android's backup: not to the cloud, not in a device-to-device
 * transfer (which `allowBackup="false"` alone does not stop for a target of 31 and above), not through the older
 * full-backup path. */
class BackupRulesTest {
    private val res = File("src/main/res/xml")
    private val android = "http://schemas.android.com/apk/res/android"

    private fun parse(f: File): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(f).documentElement

    private fun children(e: Element, tag: String): List<Element> =
        (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }

    private fun assertExcludesEverything(section: Element, where: String) {
        assertTrue("$where includes something", children(section, "include").isEmpty())
        val excluded = children(section, "exclude").map { it.getAttribute("domain") to it.getAttribute("path") }
        for (domain in DOMAINS) {
            assertTrue("$where does not exclude all of $domain", (domain to ".") in excluded)
        }
    }

    @Test fun theManifestTurnsBackupOffAndNamesBothRuleFiles() {
        val app = children(parse(File("src/main/AndroidManifest.xml")), "application").single()
        assertEquals("false", app.getAttributeNS(android, "allowBackup"))
        assertEquals("@xml/data_extraction_rules", app.getAttributeNS(android, "dataExtractionRules"))
        assertEquals("@xml/backup_rules", app.getAttributeNS(android, "fullBackupContent"))
    }

    @Test fun cloudBackupAndDeviceTransferExcludeEveryDomain() {
        val rules = parse(File(res, "data_extraction_rules.xml"))
        assertEquals("data-extraction-rules", rules.tagName)
        for (tag in listOf("cloud-backup", "device-transfer")) {
            assertExcludesEverything(children(rules, tag).single(), tag)
        }
    }

    @Test fun theOlderFullBackupExcludesEveryDomain() {
        val rules = parse(File(res, "backup_rules.xml"))
        assertEquals("full-backup-content", rules.tagName)
        assertExcludesEverything(rules, "full-backup-content")
    }

    private companion object {
        val DOMAINS = listOf(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref",
        )
    }
}
