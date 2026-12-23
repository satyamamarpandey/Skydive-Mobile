package dev.updraft.core.screen

import dev.updraft.core.act.AccessibilityHands
import dev.updraft.core.act.ActRig
import dev.updraft.core.act.Acted
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pop-up window of the app in front (docs/PHONE-COVERAGE-SPEC.md 5.7, phase C6b): the text toolbar over a field with text selected is part of the
 * app's table, and nothing of any other package ever is.
 */
class PopupWindowsTest {
    private val base: JsonObject = Json.parseToJsonElement(File(ScreenFx.dir, "messenger-text-toolbar.json").readText()).jsonObject

    /** The toolbar screen with the pop-up window changed by [change]. */
    private fun variant(id: String = "popup-variant", change: (JsonObject) -> JsonObject): String {
        val wins = base["windows"]!!.jsonArray
        val popup = change(wins[1].jsonObject)
        return JsonObject(base + ("id" to JsonPrimitive(id)) + ("windows" to JsonArray(listOf(wins[0], popup)))).toString()
    }

    private fun with(o: JsonObject, vararg kv: Pair<String, JsonElement>) = JsonObject(o + kv)

    private fun rows(json: String): List<String> {
        val rs = RecordedScreens.parse(json)
        return ScreenFx.reader(rs).read().screen.elements.map { "${it.name}@${it.json["windowId"]}" }
    }

    @Test fun theToolbarOfTheSamePackageIsPartOfTheTableWithItsOwnWindowId() {
        val rs = rows(File(ScreenFx.dir, "messenger-text-toolbar.json").readText())
        assertTrue(rs.toString(), listOf("Cut@5", "Copy@5", "Paste@5", "Select all@5").all { it in rs })
        assertTrue("the app's own rows are still window 1", "Send@1" in rs && "Message@1" in rs)
    }

    @Test fun aWindowOfAnotherPackageIsNeverParsedWhateverItClaims() {
        // another package, nodes that claim to be the chat's, a title that is the chat's: still only geometry
        val foreign = rows(variant { with(it, "pkg" to JsonPrimitive("com.example.thing")) })
        assertTrue(foreign.toString(), foreign.none { it.endsWith("@5") })
        // the window says it is the chat's, but the nodes in it are another package's: the walk skips every one of them
        val lying = rows(variant { w -> with(w, "root" to retag(w["root"]!!.jsonObject, "com.example.thing")) })
        assertTrue(lying.toString(), lying.none { it.endsWith("@5") })
    }

    private fun retag(n: JsonObject, pkg: String): JsonObject = JsonObject(
        n + ("pkg" to JsonPrimitive(pkg)) + (if (n["k"] != null) mapOf("k" to JsonArray(n["k"]!!.jsonArray.map { retag(it.jsonObject, pkg) })) else emptyMap()),
    )

    @Test fun aSecureAWindowBehindAndAWindowOfAnotherTypeAreNotParsed() {
        assertTrue(rows(variant { with(it, "secure" to JsonPrimitive(true)) }).none { it.endsWith("@5") })
        assertTrue("below the app: a dialog behind is not a pop-up on top", rows(variant { with(it, "layer" to JsonPrimitive(0)) }).none { it.endsWith("@5") })
        assertTrue(rows(variant { with(it, "type" to JsonPrimitive("input_method")) }).none { it.endsWith("@5") })
        assertTrue(rows(variant { with(it, "type" to JsonPrimitive("system")) }).none { it.endsWith("@5") })
        assertTrue(rows(variant { with(it, "type" to JsonPrimitive("accessibility_overlay")) }).none { it.endsWith("@5") })
    }

    @Test fun anActiveWindowOfTheSamePackageIsTheAppItselfAndNotAPopup() {
        // when the pop-up is the active window the reader reads it as the app window (as before); the main window is then not added
        val rs = rows(variant { with(it, "active" to JsonPrimitive(true)) })
        assertTrue(rs.toString(), rs.isNotEmpty())
    }

    @Test fun thePopupAddsNoMoreThanThreeWindows() {
        val wins = base["windows"]!!.jsonArray
        val extra = (6..12).map { i -> JsonObject(wins[1].jsonObject + ("id" to JsonPrimitive(i)) + ("layer" to JsonPrimitive(i))) }
        val json = JsonObject(base + ("id" to JsonPrimitive("many")) + ("windows" to JsonArray(listOf(wins[0]) + extra))).toString()
        val ids = rows(json).mapNotNull { it.substringAfter("@").toIntOrNull() }.toSet()
        assertTrue(ids.toString(), ids.filter { it != 1 }.size <= ScreenReader.MAX_SUBWINDOWS)
    }

    @Test fun aTokenForOneWindowDoesNotActInTheOther() {
        // resolve "Copy" in window 5, then the same row appears in window 6 (the toolbar was dismissed and shown again): the old resolution is dead
        val rig = ActRig("messenger-text-toolbar")
        rig.eyes.add("moved", variant("moved") { w -> with(w, "id" to JsonPrimitive(6)) }.replace("\"windowId\": 5", "\"windowId\": 6"))
        val res = runBlocking { rig.run("tap \"Copy\"", between = { rig.eyes.show("moved") }) }
        assertFalse(res.ok)
        assertEquals(AccessibilityHands.CHANGED, res.text)
        assertTrue(rig.nothingActed())
        // and unchanged it acts, on the node of that window
        val ok = ActRig("messenger-text-toolbar")
        assertTrue(runBlocking { ok.run("tap \"Copy\"") }.ok)
        assertEquals(listOf(NodeAction5), ok.log.all.filterIsInstance<Acted.OnNode>().map { it.node.windowId })
    }

    @Test fun aRowOfTheAppBehindThePopupIsMarkedCovered() {
        val rig = ActRig("messenger-text-toolbar")
        // the toolbar sits over the message list; a row of the list under it cannot be pressed
        val covered = ScreenFx.reader(RecordedScreens.parse(variant { w -> with(w, "bounds" to JsonArray(listOf(0, 300, 1080, 1900).map { JsonPrimitive(it) })) })).read().screen.elements
        assertTrue(covered.first { it.name == "Are you coming on Sunday?" }.json["covered"] != null)
        assertNull(rig.elements().firstOrNull { it.name == "Send" }?.json?.get("covered"))
    }

    private companion object { const val NodeAction5 = 5 }
}
