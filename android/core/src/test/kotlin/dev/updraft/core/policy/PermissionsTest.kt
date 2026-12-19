package dev.updraft.core.policy

import dev.updraft.core.gate.GateFixtures.allow
import dev.updraft.core.gate.GateFixtures.cmd
import dev.updraft.core.gate.GateFixtures.ctx
import dev.updraft.core.gate.GateFixtures.el
import dev.updraft.core.gate.GateFixtures.gate
import dev.updraft.core.gate.Verdict
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** D1 to D7 of ARCHITECTURE.md 5.2 on the practice registry, and the pure functions of js/permissions.js. */
class PermissionsTest {
    private val reg = PracticeRegistry.default
    private val pol = PracticePolicy(reg)
    private val now = 1_700_000_000_000L

    // ---------- D1: everything off by default ----------

    @Test fun d1_nothingIsOnInAFreshState() {
        val p = pol.default()
        for (id in reg.ids) {
            assertFalse(id, p.appEnabled(id))
            for (c in Cap.entries) assertFalse("$id ${c.id}", p.can(reg, id, c))
        }
        assertFalse(p.canGuide("other"))
        assertFalse(p.canGuide("@camera"))
        assertEquals(0, p.rev)
        assertNull(p.scannedAt)
    }

    @Test fun d1_theLiveCameraAndScreenCaptureStartOffTheMicrophoneAndCameraOn() {
        val d = pol.default().device
        assertTrue(d.microphone)
        assertTrue(d.camera)
        assertFalse(d.liveCamera)
        assertFalse(d.screenCapture)
    }

    // ---------- D2 and D3: enabling and disabling ----------

    @Test fun d2_enablingAnAppGrantsOnlyWhatDefaultOnLists() {
        for (id in reg.ids) {
            val p = pol.setApp(pol.default(), id, true)
            assertTrue(id, p.appEnabled(id))
            for (c in reg.appCaps.getValue(id)) assertEquals("$id ${c.id}", c in reg.defaultOn.getValue(id), p.can(reg, id, c))
        }
    }

    @Test fun d2_noHighRiskCapabilityIsEverOnByDefault() {
        for ((id, caps) in reg.defaultOn) for (c in caps) assertFalse("$id ${c.id}", c in Caps.highRisk)
        assertEquals(setOf(Cap.SEND, Cap.CALL, Cap.DELETE, Cap.PAY, Cap.CAMERA, Cap.MICROPHONE), Caps.highRisk)
    }

    @Test fun d3_disablingAnAppClearsEveryCapability() {
        val on = pol.setCap(pol.setApp(pol.default(), "messages", true), "messages", Cap.SEND, true)
        assertTrue(on.can(reg, "messages", Cap.SEND))
        val off = pol.setApp(on, "messages", false)
        assertFalse(off.appEnabled("messages"))
        for (c in Cap.entries) assertFalse(c.id, off.can(reg, "messages", c))
        val on2 = pol.setApp(off, "messages", true)
        assertFalse("a switch back on does not bring a high-risk grant back", on2.can(reg, "messages", Cap.SEND))
    }

    @Test fun d2_aCapabilityOfAnAppThatIsOffCannotBeSetAndTheStateIsReturnedAsIs() {
        val p = pol.default()
        assertSame(p, pol.setCap(p, "messages", Cap.SEND, true))
    }

    @Test fun d2_aCapabilityTheAppDoesNotOfferCannotBeSet() {
        val p = pol.setApp(pol.default(), "weather", true)
        assertSame(p, pol.setCap(p, "weather", Cap.SEND, true))
    }

    @Test fun anUnknownAppIsIgnored() {
        val p = pol.default()
        assertSame(p, pol.setApp(p, "zzz", true))
    }

    // ---------- D4 to D7: a permission never replaces a confirmation, and nothing grants from inside a run ----------

    @Test fun d4_everyCapabilityOnStillConfirmsAHighRiskStep() {
        val all = pol.allowAll()
        val b = el(1, "Place order", "button", "pay")
        assertTrue(gate.gate(cmd("tap #1", b), ctx("shop", all, target = b)) is Verdict.Confirm)
    }

    @Test fun d5_aMissingCapabilityIsATerminalRefusal() {
        val p = allow("shop" to listOf(Cap.ACT))
        val b = el(1, "Place order", "button", "pay")
        val r = gate.gate(cmd("tap #1", b), ctx("shop", p, target = b)) as Verdict.Refuse
        assertTrue(r.terminal)
    }

    @Test fun d6_theStateIsImmutableSoNoCodeCanGrantInPlace() {
        val p = pol.setApp(pol.default(), "notes", true)
        val before = p.toJson()
        pol.setCap(p, "notes", Cap.DELETE, true)
        pol.revokeAll(p)
        assertEquals(before, p.toJson())
    }

    @Test fun d7_everyMutatorBumpsTheRevisionSoALiveGateTokenCanBeInvalidated() {
        val p = pol.setApp(pol.default(), "notes", true)
        assertEquals(p.rev + 1, pol.setCap(p, "notes", Cap.DELETE, true).rev)
        assertEquals(p.rev + 1, pol.setApp(p, "shop", true).rev)
        assertEquals(p.rev + 1, pol.revokeAll(p).rev)
        assertEquals(p.rev + 1, pol.setDevice(p, "camera", false).rev)
        assertEquals(p.rev + 1, pol.setAllowUnlisted(p, true).rev)
        assertEquals(p.rev + 1, pol.reconcile(p, reg.ids, now).rev)
    }

    // ---------- scanning, recommended, revoke ----------

    @Test fun aScanListsNewAppsOffAndMarksThemNewAfterTheFirstScan() {
        val first = pol.reconcile(pol.default(), listOf("notes", "shop"), now)
        assertEquals(setOf("notes", "shop"), first.apps.keys)
        assertFalse(first.apps.getValue("notes").enabled)
        assertFalse("nothing is new on the first scan", first.apps.getValue("notes").isNew)
        val second = pol.reconcile(first, listOf("notes", "shop", "weather"), now + 1000)
        assertTrue(second.apps.getValue("weather").isNew)
        assertFalse(second.apps.getValue("notes").isNew)
        assertEquals("2023-11-14T22:13:21.000Z", second.scannedAt)
    }

    @Test fun anAppThatVanishedFromTheScanLeavesTheList() {
        val p = pol.reconcile(pol.setApp(pol.default(), "notes", true), listOf("shop"), now)
        assertEquals(setOf("shop"), p.apps.keys)
    }

    @Test fun allowRecommendedTurnsEveryPracticeAppOnWithItsDefaults() {
        val p = pol.applyRecommended(pol.default(), now)
        assertEquals(reg.ids, pol.enabledIds(p))
        assertTrue(p.can(reg, "notes", Cap.READ))
        assertFalse(p.can(reg, "notes", Cap.DELETE))
        assertTrue(p.can(reg, "settings", Cap.SETTINGS))
    }

    @Test fun revokeAllTurnsEverythingOffButKeepsTheList() {
        var p = pol.applyRecommended(pol.default(), now)
        p = pol.addRealApp(p, "WhatsApp", "whatsapp", now)
        p = pol.setAllowUnlisted(p, true)
        val q = pol.revokeAll(p)
        assertEquals(emptyList<String>(), pol.enabledIds(q))
        assertEquals(reg.ids.toSet(), q.apps.keys)
        assertTrue(q.apps.values.all { g -> g.caps.values.none { it } })
        assertFalse(q.real.getValue("whatsapp").enabled)
        assertFalse(q.allowUnlisted)
        assertEquals(DeviceSwitches(false, false, false, false), q.device)
    }

    // ---------- real (screenshot) apps ----------

    @Test fun aSecondAppWithTheSameNameGetsANumberedKey() {
        var p = pol.addRealApp(pol.default(), "My Notes App", null, now)
        p = pol.addRealApp(p, "My Notes App", null, now)
        p = pol.addRealApp(p, "My Notes App", null, now)
        assertEquals(setOf("my-notes-app", "my-notes-app-2", "my-notes-app-3"), p.real.keys)
    }

    @Test fun aCatalogAppIsAddedOnceAndASensitiveOneNeverSpeaks() {
        var p = pol.addRealApp(pol.default(), "x", "paypal", now)
        assertSame(p, pol.addRealApp(p, "y", "paypal", now))
        assertFalse(p.real.getValue("paypal").speak)
        p = pol.setRealApp(p, "paypal", false)
        p = pol.setRealApp(p, "paypal", true)
        assertFalse("switching back on does not turn speaking on for a sensitive app", p.real.getValue("paypal").speak)
    }

    @Test fun theRealAppListIsCappedAtSixty() {
        var p = pol.default()
        repeat(70) { p = pol.addRealApp(p, "App number $it", null, now) }
        assertEquals(60, p.real.size)
        assertEquals(60, pol.normalize(p.toJson()).real.size)
    }

    @Test fun aNameIsCleanedOfControlAndDirectionCharactersAndCutAtForty() {
        val p = pol.addRealApp(pol.default(), "  A\u0000\u202eB\u200b  C ".padEnd(80, 'x'), null, now)
        assertEquals(("AB C " + "x".repeat(60)).take(40), p.real.values.single().name)
    }

    @Test fun aNameThatIsEmptyAfterCleaningAddsNothing() {
        val p = pol.default()
        assertSame(p, pol.addRealApp(p, "\u200b\u0001  ", null, now))
        assertSame(p, pol.addRealApp(p, null, null, now))
    }

    @Test fun theKeyConstructorIsNeverUsedAsIs() {
        val p = pol.addRealApp(pol.default(), "Constructor", null, now)
        assertEquals(setOf("constructor-2"), p.real.keys)
    }

    @Test fun removeRealAppAndSpeakRules() {
        var p = pol.addRealApp(pol.default(), "WhatsApp", "whatsapp", now)
        assertSame(p, pol.setRealCap(p, "whatsapp", "read", true))
        p = pol.setRealApp(p, "whatsapp", false)
        assertSame(p, pol.setRealCap(p, "whatsapp", "speak", true))
        p = pol.removeRealApp(p, "whatsapp")
        assertTrue(p.real.isEmpty())
        assertSame(p, pol.removeRealApp(p, "whatsapp"))
    }

    @Test fun theDeviceSwitchesIgnoreUnknownNames() {
        val p = pol.default()
        assertSame(p, pol.setDevice(p, "gps", true))
        assertTrue(pol.setDevice(p, "screenCapture", true).device.screenCapture)
    }

    // ---------- normalisation ----------

    private fun obj(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(build)

    @Test fun garbageNormalisesToTheDefaultState() {
        for (raw in listOf(null, JsonNull, JsonPrimitive(5), JsonPrimitive("x"), JsonArray(emptyList()), obj { })) {
            assertEquals(pol.default(), pol.normalize(raw))
        }
    }

    @Test fun onlyKnownAppsAndOfferedCapabilitiesSurviveAndNothingIsOnForADisabledApp() {
        val raw = obj {
            put("practice", obj {
                put("notes", obj { put("enabled", true); put("caps", obj { put("read", true); put("pay", true); put("zzz", true) }) })
                put("evil", obj { put("enabled", true) })
                put("shop", obj { put("enabled", false); put("caps", obj { put("act", true) }) })
                put("messages", obj { put("enabled", "yes") })
            })
        }
        val p = pol.normalize(raw)
        assertEquals(setOf("notes", "shop", "messages"), p.apps.keys)
        assertEquals(mapOf("read" to true, "act" to false, "delete" to false), p.apps.getValue("notes").caps)
        assertFalse(p.apps.getValue("shop").caps.getValue("act"))
        assertFalse(p.apps.getValue("messages").enabled)
    }

    @Test fun forbiddenAndMalformedRealKeysAreDropped() {
        val ok = obj { put("name", "Fine"); put("enabled", true) }
        val raw = obj {
            put("real", obj {
                put("__proto__", ok); put("constructor", ok); put("prototype", ok); put("<x>", ok); put("UPPER", ok); put("ok-app", ok)
                put("nameless", obj { put("enabled", true) })
            })
        }
        assertEquals(setOf("ok-app"), pol.normalize(raw).real.keys)
    }

    @Test fun theLiveCameraAndScreenCaptureNeedAnExactTrue() {
        val p = pol.normalize(obj { put("device", obj { put("liveCamera", "true"); put("screenCapture", 1); put("microphone", false); put("camera", 0) }) })
        assertFalse(p.device.liveCamera)
        assertFalse(p.device.screenCapture)
        assertFalse(p.device.microphone)
        assertTrue("only an exact false turns the camera off", p.device.camera)
    }

    @Test fun theRevisionMustBeAWholeNonNegativeNumber() {
        assertEquals(7, pol.normalize(obj { put("rev", 7) }).rev)
        assertEquals(0, pol.normalize(obj { put("rev", -1) }).rev)
        assertEquals(0, pol.normalize(obj { put("rev", 1.5) }).rev)
        assertEquals(0, pol.normalize(obj { put("rev", "x") }).rev)
    }

    @Test fun theJsonRoundTripIsStable() {
        var p = pol.applyRecommended(pol.default(), now)
        p = pol.addRealApp(p, "WhatsApp", "whatsapp", now)
        assertEquals(p, pol.normalize(p.toJson()))
        assertEquals(p, Permissions.fromJson(p.toJson()))
    }

    @Test fun theGateReadsAStoredObjectAsItIsAndNonObjectsAreNoPolicy() {
        assertNull(Permissions.fromJson(JsonPrimitive("x")))
        assertNull(Permissions.fromJson(JsonNull))
        assertNull(Permissions.fromJson(null))
        assertEquals(Permissions(), Permissions.fromJson(JsonArray(emptyList())))
    }

    @Test fun jsKeyOrderListsIntegerLikeKeysFirst() {
        val m = linkedMapOf("b" to 1, "10" to 2, "a" to 3, "2" to 4, "007" to 5)
        assertEquals(listOf("2", "10", "b", "a", "007"), m.inJsKeyOrder())
    }

    // ---------- what the model sees ----------

    private fun screen(app: String): JsonObject = obj {
        put("kind", "phone"); put("appId", app); put("app", "x")
        put("elements", JsonArray(listOf(
            obj { put("id", 1); put("name", "Messages"); put("role", "app"); put("opens", "messages") },
            obj { put("id", 2); put("name", "Shop"); put("role", "app"); put("opens", "shop") },
            obj { put("id", 3); put("name", "Ava: secret"); put("role", "text"); put("sens", true); put("value", "v") },
            obj { put("id", 4); put("name", "Send"); put("role", "button") },
        )))
    }

    private fun names(v: kotlinx.serialization.json.JsonElement?): List<String> =
        ((v as JsonObject)["elements"] as JsonArray).map { ((it as JsonObject)["name"] as JsonPrimitive).content }

    @Test fun anAppThatIsOffShowsNoElementsAndIsMarkedBlocked() {
        val v = pol.viewScreen(screen("messages"), pol.default()) as JsonObject
        assertEquals(JsonPrimitive(true), v["blocked"])
        assertEquals(JsonPrimitive("Messages"), v["app"])
        assertTrue(names(v).isEmpty())
    }

    @Test fun withoutReadSensitiveRowsAreHiddenAndTheirValuesDropped() {
        val p = allow("messages" to listOf(Cap.ACT))
        val v = pol.viewScreen(screen("messages"), p) as JsonObject
        assertEquals(JsonPrimitive(true), v["redacted"])
        assertEquals(listOf("Messages", "Shop", "[hidden]", "Send"), names(v))
        val hidden = ((v["elements"] as JsonArray)[2] as JsonObject)
        assertFalse("value" in hidden)
        assertEquals(JsonPrimitive(true), hidden["hidden"])
    }

    @Test fun withReadTheViewIsTheScreen() {
        val p = allow("messages" to listOf(Cap.READ, Cap.ACT))
        assertEquals(listOf("Messages", "Shop", "Ava: secret", "Send"), names(pol.viewScreen(screen("messages"), p)))
    }

    @Test fun theLauncherShowsOnlyTheIconsOfAppsThatAreOn() {
        val p = allow("shop" to listOf(Cap.ACT))
        assertEquals(listOf("Shop", "Ava: secret", "Send"), names(pol.viewScreen(screen("home"), p)))
    }

    @Test fun aPhotoScreenAndNoScreenPassThrough() {
        val photo = obj { put("kind", "photo") }
        assertSame(photo, pol.viewScreen(photo, pol.default()))
        assertNull(pol.viewScreen(null, pol.default()))
    }

    @Test fun theAccessSummaryNamesWhatIsOnAndWhatIsNot() {
        val s = pol.accessSummary(allow("notes" to listOf(Cap.READ, Cap.ACT)))
        val lines = s.split("\n")
        assertEquals("Apps you may use: Notes (read content, tap, type and scroll).", lines[0])
        assertEquals("Not permitted, do not open or use: Directory, Messages, Settings, Shop, Weather.", lines[1])
        assertTrue(lines[2].startsWith("If the task needs an app or an action that is not permitted"))
        assertEquals("Apps you may use: none.", pol.accessSummary(pol.default()).lines()[0])
    }

    @Test fun anAppWithNoCapabilitiesIsListedWithNoActions() {
        assertTrue(pol.accessSummary(allow("weather" to emptyList())).contains("Weather (no actions)"))
    }
}
