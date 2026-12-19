package dev.updraft.core.policy

import dev.updraft.core.data.SharedData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeRegistryTest {
    private val reg = PracticeRegistry.default

    @Test fun thereAreSixPracticeAppsInTheOrderOfThePwa() {
        assertEquals(listOf("directory", "messages", "notes", "settings", "shop", "weather"), reg.ids)
        assertEquals("Notes", reg.appName("notes"))
    }

    @Test fun nameOfTheLauncherAndOfAnUnknownId() {
        assertEquals("Home screen", reg.appName("home"))
        assertEquals("zzz", reg.appName("zzz"))
        assertEquals("", reg.appName(null))
        assertEquals("Home screen", reg.label("home"))
    }

    @Test fun resolveAppFindsAnAppByNameIdPrefixAndAlias() {
        for ((input, id) in mapOf(
            "messages" to "messages", "Messages" to "messages", "Settings app" to "settings", "dir" to "directory", "directory" to "directory",
            "contacts" to "directory", "people" to "directory", "phone book" to "directory", "sms" to "messages", "chat" to "messages",
            "texts" to "messages", "store" to "shop", "cart" to "shop", "buy" to "shop", "the notes" to "notes", "weather" to "weather",
        )) {
            assertEquals(input, AppRef.App(id), reg.resolveApp(input))
        }
    }

    @Test fun resolveAppFindsTheLauncherAndNothing() {
        assertEquals(AppRef.Home, reg.resolveApp("home"))
        assertEquals(AppRef.Home, reg.resolveApp("Home Screen"))
        assertNull(reg.resolveApp("Banana"))
        assertNull(reg.resolveApp(""))
        assertNull(reg.resolveApp("x"))
        assertNull(reg.resolveApp("me"))
    }

    @Test fun resolveAppFindsTheNamesOfEveryShippedLanguage() {
        for ((id, names) in reg.localNames) for (n in names) {
            assertEquals("$id: $n", AppRef.App(id), reg.resolveApp(n))
            assertEquals("$id: $n app", AppRef.App(id), reg.resolveApp("$n app"))
        }
    }

    @Test fun theLocalNamesAreExactlyWhatTheCatalogsSay() {
        // The PWA keeps a copy of the `apps.<id>` strings of the catalogs and a test that they agree; here the table is data,
        // so this checks that the exported table did not drift from the exported catalogs.
        val fromCatalogs = HashMap<String, MutableSet<String>>()
        for (tag in dev.updraft.core.i18n.Catalogs.SUPPORTED) {
            val cat = Json.parseToJsonElement(SharedData.text("locales/$tag.json")).jsonObject
            for (id in reg.ids) cat["apps.$id"]?.jsonPrimitive?.content?.let { fromCatalogs.getOrPut(id) { HashSet() }.add(it) }
        }
        for (id in reg.ids) {
            val english = reg.appName(id)
            assertEquals(id, (fromCatalogs.getValue(id) - english), reg.localNames.getValue(id).toSet() - english)
        }
    }

    @Test fun slugIsShortAsciiAndNeverEmpty() {
        assertEquals("my-notes-app", PracticeRegistry.slug("My Notes App"))
        assertEquals("x-y-z", PracticeRegistry.slug("x_y z"))
        assertEquals("wallet-google-pay-apple-pay", PracticeRegistry.slug("Wallet / Google Pay / Apple Pay"))
        assertEquals("app", PracticeRegistry.slug("\u65e5\u672c\u8a9e"))
        assertEquals("app", PracticeRegistry.slug(""))
        assertEquals("app", PracticeRegistry.slug(null))
        assertEquals("cafe", PracticeRegistry.slug("Caf\u00e9"))
        assertEquals(40, PracticeRegistry.slug("a".repeat(60)).length)
        assertFalse(PracticeRegistry.slug("a".repeat(39) + "--b").endsWith("-"))
    }

    @Test fun everyPracticeAppIsNormalAndTheCapabilitiesMatchThePwa() {
        for (id in reg.ids) assertEquals(AppCategory.NORMAL, reg.category(id))
        assertEquals(listOf(Cap.READ, Cap.ACT, Cap.CALL), reg.appCaps["directory"])
        assertEquals(listOf(Cap.ACT), reg.appCaps["weather"])
        assertTrue(reg.offers("messages", Cap.MICROPHONE))
        assertFalse(reg.offers("messages", Cap.DELETE))
        assertFalse(reg.offers("zzz", Cap.ACT))
    }

    @Test fun theCapabilityTableCoversEveryCapabilityWithItsTierAndText() {
        assertEquals(Cap.entries.toSet(), Caps.info.keys)
        assertEquals("Read content", Caps.label(Cap.READ))
        assertEquals("Buy and pay", Caps.label(Cap.PAY))
        assertTrue(Caps.info.getValue(Cap.PAY).confirms)
        assertFalse(Caps.info.getValue(Cap.ACT).confirms)
        assertEquals("everyday", Caps.info.getValue(Cap.SETTINGS).tier)
    }

    @Test fun capIdsRoundTrip() {
        for (c in Cap.entries) assertEquals(c, Cap.of(c.id))
        assertNull(Cap.of("credentials"))
        assertNull(Cap.of(null))
    }

    @Test fun theCatalogOfRealAppsMarksTheSensitiveOnes() {
        val sensitive = reg.realCatalog.filter { it.sensitive }.map { it.id }
        assertTrue("paypal" in sensitive && "my-bank" in sensitive)
        assertFalse(reg.realCatalog.first { it.id == "whatsapp" }.sensitive)
    }
}
