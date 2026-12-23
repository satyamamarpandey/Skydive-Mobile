package dev.updraft.core.device

import dev.updraft.core.agent.signature
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.GUIDE_VERBS
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.NATIVE_VERBS
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.VERBS
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.parseLine
import dev.updraft.core.devicepolicy.DeviceFixtures
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.policy.DeviceControls
import dev.updraft.core.policy.Permissions
import dev.updraft.core.workflow.RanStep
import dev.updraft.core.workflow.StepLine
import dev.updraft.core.workflow.WorkflowRecorder
import dev.updraft.core.workflow.WorkflowResult
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `device` verb and the groups that switch it on (docs/PHONE-COVERAGE-SPEC.md 5.1, 5.2, 5.3; phase C2a). */
class DeviceVerbTest {
    private val native = ParseOptions(native = true)
    private fun parse(line: String) = parseLine(line, native)
    private fun call(line: String): DeviceCall = (parse(line) as Command).args.device!!

    // ---- the verb ----

    @Test fun everyCatalogueLineParsesAndWritesItselfBack() {
        val lines = listOf(
            "device volume up", "device volume up 3", "device volume down", "device volume down 15", "device volume set 0", "device volume set 40", "device volume set 100",
            "device volume mute", "device volume unmute", "device ring up", "device ring down 2", "device ring set 60", "device alarmvolume up", "device alarmvolume set 30",
            "device media play", "device media pause", "device media toggle", "device media next", "device media previous", "device media stop",
            "device torch on", "device torch off",
        )
        for (l in lines) {
            val c = parse(l) as Command
            assertEquals(Verb.DEVICE, c.verb)
            assertEquals(l, c.args.device!!.line)
            assertEquals(l, c.args.device, DeviceCall.parse(l.split(' ').drop(1)).let { (it as DeviceCall.Companion.Parsed.Ok).call })
        }
    }

    @Test fun anUnknownActionOrWordIsAParseErrorAndNothingIsGuessed() {
        for (l in listOf(
            "device", "device volume", "device volume loud", "device volume up 0", "device volume up 16", "device volume up -1", "device volume up 1.5", "device volume up x",
            "device volume set", "device volume set 101", "device volume set -5", "device volume set 40 percent", "device volume mute 2", "device ring mute", "device alarmvolume unmute",
            "device media", "device media rewind", "device media next now", "device torch", "device torch maybe", "device torch on off", "device lock now", "device call answer now", "device call", "device call dial",
            "device open \"com.example\"", "device volume up \"3\"", "device shell", "device settings main", "device handoff dialer 5550100",
        )) assertTrue("\"$l\" must be a parse error: ${parse(l)}", parse(l) is ParseError)
    }

    @Test fun aDeviceLineIsProseWithoutTheNativeFlag() {
        assertNull(parseLine("device volume up"))
        assertNull(parseLine("device volume up", ParseOptions(native = false)))
        assertNull(parseLine("device nonsense words", ParseOptions(native = false)))
        assertTrue(Verb.DEVICE !in VERBS)
        assertTrue(Verb.DEVICE in NATIVE_VERBS)
    }

    @Test fun theVerbActsSoGuideRefusesItAndItHasNoAlias() {
        assertTrue(Verb.DEVICE in MUTATING)
        assertTrue(Verb.DEVICE !in GUIDE_VERBS)
        assertNull(parseLine("devices volume up", native))
        assertNull(parseLine("phone volume up", native))
    }

    @Test fun theCatalogueHasNoRoomForFreeText() {
        // no member of the catalogue carries a string: every field is an enum, a number or a flag (C-1)
        for (k in listOf(DeviceCall.Volume::class, DeviceCall.Media::class, DeviceCall.Torch::class)) {
            for (f in k.java.declaredFields) assertFalse("${k.simpleName}.${f.name} is a String", f.type == String::class.java)
        }
    }

    @Test fun quotedTextIsAnErrorNotIgnored() {
        assertTrue(parse("device torch on \"now\"") is ParseError)
    }

    // ---- the plan of a volume change ----

    @Test fun ringAndAlarmNeverReachZero() {
        for (st in listOf(AudioStream.RING, AudioStream.ALARM)) {
            for (cur in 0..7) for (steps in 1..15) {
                val p = VolumePlan.of(st, VolumeChange.Down(steps), cur, 7)
                if (p is VolumePlan.SetIndex) assertTrue("$st down $steps from $cur -> $p", p.index >= 1)
                assertTrue(p !is VolumePlan.Adjust)
            }
            for (pct in 0..100) assertTrue((VolumePlan.of(st, VolumeChange.Set(pct), 3, 7) as VolumePlan.SetIndex).index >= 1)
            assertTrue(VolumePlan.of(st, VolumeChange.Down(1), 1, 7) is VolumePlan.Nothing)
            assertEquals(VolumePlan.SetIndex(7), VolumePlan.of(st, VolumeChange.Up(15), 3, 7))
        }
    }

    @Test fun theMediaStreamMayBeSetToZeroAndUsesTheDocumentedAdjustCall() {
        assertEquals(VolumePlan.SetIndex(0), VolumePlan.of(AudioStream.MUSIC, VolumeChange.Set(0), 9, 15))
        assertEquals(VolumePlan.SetIndex(8), VolumePlan.of(AudioStream.MUSIC, VolumeChange.Set(50), 9, 15))
        assertEquals(VolumePlan.Adjust(VolumePlan.Adjust.Dir.RAISE, 3), VolumePlan.of(AudioStream.MUSIC, VolumeChange.Up(3), 9, 15))
        assertEquals(VolumePlan.Adjust(VolumePlan.Adjust.Dir.LOWER, 2), VolumePlan.of(AudioStream.MUSIC, VolumeChange.Down(2), 9, 15))
        assertEquals(VolumePlan.Adjust(VolumePlan.Adjust.Dir.MUTE, 1), VolumePlan.of(AudioStream.MUSIC, VolumeChange.Mute, 9, 15))
        assertEquals(VolumePlan.Adjust(VolumePlan.Adjust.Dir.UNMUTE, 1), VolumePlan.of(AudioStream.MUSIC, VolumeChange.Unmute, 9, 15))
        assertTrue(VolumePlan.of(AudioStream.MUSIC, VolumeChange.Up(1), 9, 0) is VolumePlan.Nothing)
    }

    // ---- the groups ----

    @Test fun everyGroupIsOffByDefaultAndAfterRevokeAll() {
        val p = DeviceFixtures.scanned()
        for (cap in DeviceCap.entries) assertFalse(cap.id, p.controls.has(cap))
        val pol = DeviceFixtures.policy()
        var q = p
        for (cap in DeviceCap.entries) q = pol.setControl(q, cap, true)
        for (cap in DeviceCap.entries) assertTrue(cap.id, q.controls.has(cap))
        val r = pol.revokeAll(q)
        for (cap in DeviceCap.entries) assertFalse("${cap.id} after Revoke all", r.controls.has(cap))
        assertTrue(r.rev > q.rev)
    }

    @Test fun aChangedSwitchChangesTheRevisionAndAnUnchangedOneDoesNot() {
        val pol = DeviceFixtures.policy()
        val p = DeviceFixtures.scanned()
        val on = pol.setControl(p, DeviceCap.SOUND, true)
        assertEquals(p.rev + 1, on.rev)
        assertSame(on, pol.setControl(on, DeviceCap.SOUND, true))
        val off = pol.setControl(on, DeviceCap.SOUND, false)
        assertEquals(on.rev + 1, off.rev)
        assertFalse(off.controls.has(DeviceCap.SOUND))
        assertTrue(on.controls.has(DeviceCap.SOUND) && !on.controls.has(DeviceCap.LIGHT))
    }

    @Test fun theSavedFileKeepsTheSwitchesAndIsStrictAboutThem() {
        val pol = DeviceFixtures.policy()
        val on = pol.setControl(DeviceFixtures.scanned(), DeviceCap.LIGHT, true)
        val back = pol.normalize(on.toJson())
        assertTrue(back.controls.has(DeviceCap.LIGHT))
        assertFalse(back.controls.has(DeviceCap.SOUND))
        // only a boolean true for a known group switches it on
        for (bad in listOf("""{"controls":{"light":"true"}}""", """{"controls":{"light":1}}""", """{"controls":{"light":null}}""", """{"controls":{"unknown":true}}""", """{"controls":[true]}""", """{"controls":"light"}""", """{"controls":{"LIGHT":true}}""")) {
            val p = Permissions.fromJson(kotlinx.serialization.json.Json.parseToJsonElement(bad))!!
            assertFalse(bad, p.controls.any)
        }
    }

    @Test fun thePermissionJsonIsExactlyTheOldOneWhileNothingIsOn() {
        val p = DeviceFixtures.scanned()
        assertFalse("controls" in p.toJson())
        val on = DeviceFixtures.policy().setControl(p, DeviceCap.SOUND, true)
        assertEquals(JsonObject(mapOf("sound" to kotlinx.serialization.json.JsonPrimitive(true))), on.toJson()["controls"])
        assertEquals(DeviceControls(), Permissions().controls)
    }

    @Test fun allowRecommendedSwitchesNoDeviceGroupOn() {
        val pol = DeviceFixtures.policy()
        val p = pol.applyRecommended(Permissions(), 1_000L)
        assertFalse(p.controls.any)
    }

    // ---- workflows ----

    @Test fun aWorkflowStepCannotBeADeviceLineOrAnyOfTheVerbsThatActOnThePhone() {
        for (l in listOf("device volume up", "device torch on", "Device Media Pause")) {
            val r = StepLine.parse(l)
            assertTrue("$l: $r", r is WorkflowResult.Failed)
        }
    }

    @Test fun savingWhatIJustDidRefusesARunThatHadADeviceAction() {
        val c = parse("device volume up") as Command
        val r = WorkflowRecorder.steps(listOf(RanStep("home", c, "")), "volume up", emptyList())
        assertTrue(r.toString(), r is WorkflowResult.Failed)
        val press = parse("press home") as Command
        assertTrue(WorkflowRecorder.steps(listOf(RanStep("home", press, "")), "home", emptyList()) is WorkflowResult.Ok)
        assertTrue(WorkflowRecorder.steps(listOf(RanStep("home", press, ""), RanStep("home", c, "")), "home then volume up", emptyList()) is WorkflowResult.Failed)
        assertNotNull(signature(null))
    }
}
