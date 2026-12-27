package antoine.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BackupRulesTest {
    private fun rules(name: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$name.xml")).documentElement

    private fun Element.included(): List<String> = getElementsByTagName("include").let { nodes ->
        List(nodes.length) { (nodes.item(it) as Element).run { getAttribute("domain") + "/" + getAttribute("path") } }
    }

    @Test
    fun `a backup or a move to another phone takes the settings only, never the sign-in's cookies`() {
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val app = manifest.getElementsByTagName("application").item(0) as Element
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
        assertEquals("@xml/backup_rules", app.getAttribute("android:fullBackupContent"))

        val settings = listOf("sharedpref/settings.xml")
        assertEquals(settings, rules("backup_rules").included())
        val both = rules("data_extraction_rules")
        for (way in listOf("cloud-backup", "device-transfer")) {
            assertEquals(settings, (both.getElementsByTagName(way).item(0) as Element).included(), way)
        }
    }
}
