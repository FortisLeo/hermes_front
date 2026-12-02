package com.rishitgoklani.hermes_front_mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Keys and tokens live in DataStore; they must never reach cloud backup or a device transfer. */
class BackupRulesTest {
    private fun res(name: String) = File("src/main/res/xml/$name").readText()
    private val includes = Regex("""<include\s+domain="([a-z]+)"\s+path="([^"]+)"""")

    @Test fun onlyTheSmallPreferencesFileIsBackedUp() {
        for (f in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val found = includes.findAll(res(f)).map { it.groupValues[1] to it.groupValues[2] }.toSet()
            assertEquals(f, setOf("sharedpref" to "deskbot.xml"), found)
        }
    }

    @Test fun dataStoreWithSecretsIsNeverIncluded() {
        for (f in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val x = res(f)
            assertFalse(f, Regex("""<include[^>]*(domain="file"|domain="root"|domain="database"|datastore|live_settings)""").containsMatchIn(x))
        }
    }

    @Test fun backupStaysOnAndBothRuleFilesAreReferenced() {
        val m = File("src/main/AndroidManifest.xml").readText()
        assertTrue(m.contains("@xml/backup_rules")); assertTrue(m.contains("@xml/data_extraction_rules"))
    }

    @Test fun cleartextIsLimitedToLoopback() {
        val c = res("network_security_config.xml")
        val domains = Regex("""<domain[^>]*>([^<]+)</domain>""").findAll(c).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("127.0.0.1", "localhost"), domains)
        assertFalse(c.contains("base-config"))
    }
}
