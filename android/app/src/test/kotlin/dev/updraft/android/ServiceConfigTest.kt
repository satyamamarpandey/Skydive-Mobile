package dev.updraft.android

import dev.updraft.android.ManifestSupport.attr
import dev.updraft.android.ManifestSupport.elements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Static checks of the resource files that decide what the OS lets Updraft do (docs/NATIVE-APPS-SPEC.md 4.1, 3.3, 7.2). */
class ServiceConfigTest {
    private val service = ManifestSupport.resXml("accessibility_service_config").documentElement

    @Test
    fun accessibilityServiceRequestsNoEventsInXml() {
        // Dormant by default (N8, A6): event types and package names are set at run time, never in XML.
        assertEquals("", service.attr("accessibilityEventTypes"))
        assertNull("no package filter in XML", service.attr("packageNames"))
        assertEquals("50", service.attr("notificationTimeout"))
    }

    @Test
    fun accessibilityServiceFlagsAreTheOnesOfSpec41() {
        val flags = service.attr("accessibilityFlags")!!.split("|").toSet()
        assertEquals(setOf("flagDefault", "flagReportViewIds", "flagRetrieveInteractiveWindows", "flagInputMethodEditor"), flags)
        for (never in listOf("flagIncludeNotImportantViews", "flagRequestTouchExplorationMode", "flagRequestFilterKeyEvents")) {
            assertFalse("$never is not set in XML", never in flags)
        }
    }

    @Test
    fun accessibilityServiceCapabilitiesAndHonestToolFlag() {
        assertEquals("true", service.attr("canRetrieveWindowContent"))
        assertEquals("true", service.attr("canPerformGestures"))
        assertEquals("true", service.attr("canTakeScreenshot"))
        assertEquals("N7: Updraft is not an accessibility tool", "false", service.attr("isAccessibilityTool"))
        assertEquals("dev.updraft.android.MainActivity", service.attr("settingsActivity"))
        assertEquals("only the capability, for the volume-key kill switch (4.6); the flag is added at run time", "true", service.attr("canRequestFilterKeyEvents"))
        assertNull("no touch exploration, no fingerprint, no magnification", service.attr("canRequestTouchExplorationMode"))
        assertNull(service.attr("canControlMagnification"))
    }

    @Test
    fun networkSecurityConfigIsTlsOnlyWithSystemTrust() {
        val doc = ManifestSupport.resXml("network_security_config")
        assertEquals("false", doc.elements("base-config").single().getAttribute("cleartextTrafficPermitted"))
        assertTrue("no per-domain exception (the LAN path is code, N14)", doc.elements("domain-config").isEmpty())
        assertTrue("no debug overrides", doc.elements("debug-overrides").isEmpty())
        val sources = doc.elements("certificates").map { it.getAttribute("src") }
        assertEquals(listOf("system"), sources)
    }

    @Test
    fun dataExtractionRulesBackUpNothing() {
        val doc = ManifestSupport.resXml("data_extraction_rules")
        val all = setOf("root", "file", "database", "sharedpref", "external")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val s = doc.elements(section).single()
            val excluded = s.getElementsByTagName("exclude")
            assertEquals(all, (0 until excluded.getLength()).map { (excluded.item(it) as org.w3c.dom.Element).getAttribute("domain") }.toSet())
            assertEquals("$section has no include", 0, s.getElementsByTagName("include").getLength())
        }
    }
}
