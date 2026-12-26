package com.bopomofobruce.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

/** 個人字典不可以隨雲端備份或換機轉移離開手機（ADR-0005）。 */
class NoBackupTest {
    private fun root(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun Element.all(tag: String): List<Element> =
        getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }

    @Test
    fun `nothing leaves the phone through backup or device transfer`() {
        val app = root("src/main/AndroidManifest.xml").all("application").single()
        assertEquals("false", app.getAttribute("android:allowBackup"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
        val storage = listOf("root", "file", "database", "sharedpref")
        val everything = (storage + storage.map { "device_$it" } + "external").toSet()
        val rules = root("src/main/res/xml/data_extraction_rules.xml")
        assertEquals(0, rules.all("include").size)
        for (section in listOf("cloud-backup", "device-transfer")) {
            val excluded = rules.all(section).single().all("exclude")
            assertEquals(everything, excluded.map { it.getAttribute("domain") }.toSet(), section)
            assertEquals(setOf("."), excluded.map { it.getAttribute("path") }.toSet(), section)
        }
    }
}
