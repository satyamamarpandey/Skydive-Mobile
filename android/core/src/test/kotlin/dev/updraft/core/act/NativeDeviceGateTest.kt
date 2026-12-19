package dev.updraft.core.act

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Reason
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.HOME
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.settings.AskLevel
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The platform stage of docs/NATIVE-APPS-SPEC.md 6.2, 6.3, 6.5 and driver.md 4.1. */
class NativeDeviceGateTest {
    private val reg = ScreenFx.world.registry
    private val chat = "com.example.chat"
    private val named = row(5, "button", "Attach", "idName" to "attach")
    private val nameless = row(6, "button", "")
    private val idOnly = row(7, "button", "", "idName" to "fab")
    private val field = row(8, "textfield", "Message", "idName" to "entry")

    private fun row(id: Int, role: String, name: String, vararg extra: Pair<String, Any>): Element =
        Element.of(id, name, role, 10, 10 + id * 100, 100, 80, extra.associate { it.first to (if (it.second is Boolean) JsonPrimitive(it.second as Boolean) else JsonPrimitive(it.second.toString())) })

    private fun cmd(line: String, vararg rows: Element): Command {
        val p = LineParser(ParseOptions(rows.toList(), Bounds(1080.0, 2400.0), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    private class Env(var ask: AskLevel = AskLevel.WHEN_IT_MATTERS, var read: Set<String> = emptySet(), var credential: Boolean = false)

    private fun gate(e: Env = Env(), modelMayAct: Boolean = true) = NativeDeviceGate({ e.ask }, { e.read }, { e.credential }, modelMayAct)

    private fun ctx(
        origin: Origin = Origin.MODEL, front: FrontApp = FrontApp.Known(chat), target: Element? = null, focused: Element? = null, task: String = "do it",
        fidelity: Fidelity = Fidelity.TREE,
    ) = DeviceContext(fidelity, front, reg, task, origin, target, focused)

    private fun judge(line: String, rows: List<Element>, target: Element?, e: Env = Env(), c: DeviceContext = ctx(target = target), base: Verdict = Verdict.Run(), modelMayAct: Boolean = true): Verdict =
        gate(e, modelMayAct).judge(cmd(line, *rows.toTypedArray()), base, c)

    private fun codes(v: Verdict): List<String> = (v as Verdict.Confirm).meta.reasons.map { it.code }

    // ---------- E22 narrowed: the nameless control ----------

    @Test fun aNamedControlChosenByTheModelRuns() = assertTrue(judge("tap #5", listOf(named), named) is Verdict.Run)

    @Test fun aControlWithOnlyAnIdIsNotNameless() = assertTrue(judge("tap #7", listOf(idOnly), idOnly) is Verdict.Run)

    @Test fun aNamelessControlChosenByTheModelAsksAtEveryLevel() {
        for (level in AskLevel.entries) assertEquals(listOf(DeviceReasons.NAMELESS), codes(judge("tap #6", listOf(nameless), nameless, Env(level)).let { v -> if (level == AskLevel.EVERY_ACTION) Verdict.Confirm("", GateMeta("", null, (v as Verdict.Confirm).meta.reasons.filter { it.code == DeviceReasons.NAMELESS })) else v }))
    }

    @Test fun theSameControlChosenByNumberByThePersonRunsWhenItMatters() = assertTrue(judge("tap #6", listOf(nameless), nameless, c = ctx(Origin.USER, target = nameless)) is Verdict.Run)

    @Test fun theSameControlChosenByNumberByThePersonAsksAtEveryAction() {
        val v = judge("tap #6", listOf(nameless), nameless, Env(AskLevel.EVERY_ACTION), ctx(Origin.USER, target = nameless))
        assertTrue(codes(v).contains(DeviceReasons.NAMELESS))
    }

    @Test fun aTapAtAPointWithNoRowUnderItAsksWhenTheModelChoseIt() {
        val v = judge("tap 100 100", emptyList(), null)
        assertEquals(listOf(DeviceReasons.NAMELESS), codes(v))
    }

    @Test fun aNamelessFocusAndLongPressAskToo() {
        assertTrue(judge("long #6", listOf(nameless), nameless) is Verdict.Confirm)
        assertTrue(judge("focus #6", listOf(nameless), nameless) is Verdict.Confirm)
        assertTrue(judge("double #6", listOf(nameless), nameless) is Verdict.Confirm)
    }

    @Test fun anyOtherActingCommandInANormalAppRunsWhenItMatters() {
        assertTrue(judge("press back", emptyList(), null) is Verdict.Run)
        assertTrue(judge("scroll down", emptyList(), null) is Verdict.Run)
        assertTrue(judge("type #8 \"hello\"", listOf(field), field, c = ctx(target = field, focused = field, task = "type hello")) is Verdict.Run)
        assertTrue(judge("open \"Mail\"", emptyList(), null, c = ctx(front = FrontApp.Known(HOME))) is Verdict.Run)
    }

    @Test fun everyActionAsksForEveryActingCommandInANormalApp() {
        val e = Env(AskLevel.EVERY_ACTION)
        for (line in listOf("press back", "scroll down", "tap #5", "type #8 \"x\"", "open \"Mail\"")) {
            val v = judge(line, listOf(named, field), if (line.startsWith("tap")) named else if (line.startsWith("type")) field else null, e, ctx(target = if (line.startsWith("tap")) named else if (line.startsWith("type")) field else null, focused = field, task = "type x"))
            assertTrue(line, v is Verdict.Confirm && codes(v).contains(DeviceReasons.ASK_EVERY))
        }
    }

    @Test fun showAndObserveVerbsAreNeverTouched() {
        val e = Env(AskLevel.EVERY_ACTION)
        for (line in listOf("say \"hi\"", "point #5", "wait 100", "waitfor \"x\" 100", "expect \"x\"", "look", "done")) {
            assertTrue(line, judge(line, listOf(named), named, e, base = Verdict.Run()) is Verdict.Run)
        }
    }

    // ---------- sensitive apps, credential screens, protected surfaces ----------

    @Test fun everyActingCommandInASensitiveAppAsksEvenWhenThePersonChoseIt() {
        for (origin in Origin.entries) {
            val v = judge("tap #5", listOf(named), named, c = ctx(origin, FrontApp.Known("com.bigbank.mobile"), named))
            assertTrue(codes(v).contains(DeviceReasons.SENSITIVE_APP))
        }
        assertTrue(codes(judge("press back", emptyList(), null, c = ctx(front = FrontApp.Known("com.android.settings")))).contains(DeviceReasons.SENSITIVE_APP))
    }

    @Test fun openingASensitiveAppAsks() {
        val v = judge("open \"Big Bank\"", emptyList(), null, c = ctx(front = FrontApp.Known(HOME)))
        assertTrue(codes(v).contains(DeviceReasons.SENSITIVE_APP))
    }

    @Test fun aLauncherIconThatOpensASensitiveAppAsks() {
        val icon = row(1, "button", "Big Bank", "opens" to "com.bigbank.mobile", "app" to HOME)
        assertTrue(codes(judge("tap #1", listOf(icon), icon, c = ctx(front = FrontApp.Known(HOME), target = icon))).contains(DeviceReasons.SENSITIVE_APP))
    }

    @Test fun aCredentialScreenMakesEveryOtherActingCommandAsk() {
        val e = Env(credential = true)
        val v = judge("tap #5", listOf(named), named, e)
        assertTrue(codes(v).contains(DeviceReasons.CREDENTIAL_SCREEN))
        assertTrue(codes(judge("scroll down", emptyList(), null, e)).contains(DeviceReasons.CREDENTIAL_SCREEN))
    }

    @Test fun typingOnACredentialScreenIsRefusedForTheRun() {
        val v = judge("type #8 \"x\"", listOf(field), field, Env(credential = true), ctx(target = field, focused = field))
        assertEquals(DeviceReasons.REFUSE_SECURE, (v as Verdict.Refuse).code)
        assertTrue(v.terminal)
    }

    @Test fun typingIntoASecureFieldIsRefusedEvenOnAScreenThatIsNotCredential() {
        val pw = row(9, "textfield", "Code", "secure" to true)
        val v = judge("type #9 \"1234\"", listOf(pw), pw, c = ctx(target = pw, focused = pw))
        assertEquals(DeviceReasons.REFUSE_SECURE, (v as Verdict.Refuse).code)
        val v2 = judge("type \"1234\"", emptyList(), null, c = ctx(focused = pw))
        assertEquals(DeviceReasons.REFUSE_SECURE, (v2 as Verdict.Refuse).code)
    }

    @Test fun aProtectedFrontAppIsRefusedAndTerminal() {
        for (pkg in listOf("com.android.packageinstaller", "com.google.android.permissioncontroller", "dev.updraft.android")) {
            val v = judge("tap #5", listOf(named), named, c = ctx(front = FrontApp.Known(pkg), target = named))
            assertEquals(pkg, DeviceReasons.REFUSE_PROTECTED, (v as Verdict.Refuse).code)
            assertTrue(v.terminal)
        }
    }

    @Test fun pressHomeIsTheOneWayOutOfAProtectedScreen() {
        val v = judge("press home", emptyList(), null, c = ctx(front = FrontApp.Known("com.android.packageinstaller")))
        assertTrue(v is Verdict.Run)
    }

    @Test fun anIconThatOpensAProtectedPackageIsRefused() {
        val icon = row(1, "button", "Installer", "opens" to "com.android.packageinstaller")
        val v = judge("tap #1", listOf(icon), icon, c = ctx(front = FrontApp.Known(HOME), target = icon))
        assertEquals(DeviceReasons.REFUSE_PROTECTED, (v as Verdict.Refuse).code)
    }

    @Test fun anUnknownFrontAppWithNoRegistryFailsClosed() {
        val c = DeviceContext(Fidelity.TREE, FrontApp.Known(chat), null, "x", Origin.MODEL, null, null)
        val v = gate().judge(cmd("press back"), Verdict.Run(), c)
        assertEquals("perm:policy", (v as Verdict.Refuse).code)
    }

    // ---------- fidelity and certainty ----------

    @Test fun belowTreeEveryActingCommandAsks() {
        for (f in listOf(Fidelity.OCR, Fidelity.PIXELS)) {
            val v = judge("press back", emptyList(), null, c = ctx(fidelity = f))
            assertTrue(codes(v).contains(DeviceReasons.LOW_FIDELITY))
        }
    }

    @Test fun aFrontAppThatIsOnlyBelievedAsks() {
        val v = judge("tap #5", listOf(named), named, c = ctx(front = FrontApp.Believed(chat), target = named))
        assertTrue(codes(v).contains(DeviceReasons.UNCERTAIN_APP))
    }

    // ---------- cross-app text (6.5) ----------

    @Test fun textTheModelWroteAfterReadingAnotherAppAsksTouchOnly() {
        val v = judge("type #8 \"the meeting is at noon\"", listOf(field), field, Env(read = setOf(chat)), ctx(front = FrontApp.Known("com.example.browser"), target = field, focused = field, task = "search"))
        assertTrue(codes(v).contains(DeviceReasons.CROSS_APP_TEXT))
        assertTrue(DeviceReasons.touchOnly(v))
    }

    @Test fun textInTheSameAppItWasReadFromDoesNotAsk() {
        val v = judge("type #8 \"the meeting is at noon\"", listOf(field), field, Env(read = setOf(chat)), ctx(target = field, focused = field, task = "reply"))
        assertTrue(v is Verdict.Run)
    }

    @Test fun textThePersonSaidDoesNotAskWhateverWasRead() {
        val v = judge("type #8 \"hello world\"", listOf(field), field, Env(read = setOf(chat)), ctx(front = FrontApp.Known("com.example.browser"), target = field, focused = field, task = "type hello world in the box"))
        assertTrue(v is Verdict.Run)
    }

    @Test fun nothingReadMeansNoCrossAppAsk() {
        val v = judge("type #8 \"some text\"", listOf(field), field, Env(read = emptySet()), ctx(front = FrontApp.Known("com.example.browser"), target = field, focused = field))
        assertTrue(v is Verdict.Run)
    }

    @Test fun readingTwoAppsAsksEvenInOneOfThem() {
        val v = judge("type #8 \"some text\"", listOf(field), field, Env(read = setOf(chat, "com.example.mail")), ctx(target = field, focused = field))
        assertTrue(codes(v).contains(DeviceReasons.CROSS_APP_TEXT))
    }

    @Test fun aUrlTheModelWroteAsksInAnyApp() {
        for (t in listOf("https://evil.example/x", "www.example.com", "example.com/path?q=1", "ftp://x.y")) {
            val v = judge("type #8 \"$t\"", listOf(field), field, c = ctx(target = field, focused = field, task = "search"))
            assertTrue(t, codes(v).contains(DeviceReasons.CROSS_APP_TEXT))
        }
    }

    @Test fun aUrlThePersonSaidDoesNotAsk() {
        val v = judge("type #8 \"example.com\"", listOf(field), field, c = ctx(target = field, focused = field, task = "go to example.com"))
        assertTrue(v is Verdict.Run)
    }

    @Test fun theUrlDetectorKnowsWhatIsAndIsNotAnAddress() {
        for (t in listOf("http://a.b", "https://a", "www.x.org", "a.co", "sub.example.co.uk/a/b", "user@host.com", "Example.COM", "xn--bcher-kva.example", "a-b.dev:8080/x")) assertTrue(t, NativeDeviceGate.looksLikeUrl(t))
        for (t in listOf("hello world", "3.14", "e.g.", "a.b c.d", "", "   ", "hello", "v1.2", "end.", ".com", "a..b", "-a.com")) assertFalse(t, NativeDeviceGate.looksLikeUrl(t))
    }

    // ---------- the flavors ----------

    @Test fun inThePlayFlavorAModelWrittenActionIsRefusedAndAPersonWrittenOneRuns() {
        val m = judge("tap #5", listOf(named), named, c = ctx(Origin.MODEL, target = named), modelMayAct = false)
        assertEquals(DeviceReasons.REFUSE_MODEL_DRIVE, (m as Verdict.Refuse).code)
        assertFalse(m.terminal)
        assertTrue(judge("tap #5", listOf(named), named, c = ctx(Origin.USER, target = named), modelMayAct = false) is Verdict.Run)
    }

    @Test fun inThePlayFlavorADryRunOfAModelPlanStaysADryRun() {
        val sim = Verdict.Simulate("dry run", GateMeta(chat, null, emptyList()))
        assertEquals(sim, judge("tap #5", listOf(named), named, c = ctx(Origin.MODEL, target = named), base = sim, modelMayAct = false).let { DeviceGateCombine.of(sim, it) })
    }

    @Test fun aRefusalFromThePortedGateIsKept() {
        val ref = Verdict.Refuse("no", "perm:app")
        assertEquals(ref, judge("tap #5", listOf(named), named, base = ref))
    }

    @Test fun aDeviceConfirmationIsOnlyEverAskedByAnActingVerb() {
        val v = judge("say \"x\"", emptyList(), null, Env(AskLevel.EVERY_ACTION), ctx(front = FrontApp.Known("com.bigbank.mobile")))
        assertTrue(v is Verdict.Run)
    }

    // ---------- reasons and who may answer ----------

    @Test fun theReasonsOfAnAskAreTheMetaOfTheConfirmation() {
        val v = judge("tap #5", listOf(named), named, Env(AskLevel.EVERY_ACTION), ctx(front = FrontApp.Known("com.bigbank.mobile"), target = named)) as Verdict.Confirm
        assertEquals(chat.let { "com.bigbank.mobile" }, v.meta.app)
        assertTrue(v.meta.reasons.map { it.code }.containsAll(listOf(DeviceReasons.SENSITIVE_APP, DeviceReasons.ASK_EVERY)))
        assertTrue(v.reason.contains("sensitive"))
    }

    @Test fun touchOnlyCoversSensitiveCredentialsCrossAppAndPay() {
        fun confirm(code: String, cap: String? = null) = Verdict.Confirm("x", GateMeta("a", cap, listOf(Reason(code, "x"))))
        for (c in listOf(DeviceReasons.SENSITIVE_APP, DeviceReasons.CREDENTIAL_SCREEN, DeviceReasons.CROSS_APP_TEXT, "credentials", "secure-field", "label:pay")) assertTrue(c, DeviceReasons.touchOnly(confirm(c)))
        assertTrue(DeviceReasons.touchOnly(confirm("other", "pay")))
        for (c in listOf(DeviceReasons.NAMELESS, DeviceReasons.ASK_EVERY, "label:send", "linebreak")) assertFalse(c, DeviceReasons.touchOnly(confirm(c)))
        assertFalse(DeviceReasons.touchOnly(Verdict.Run()))
    }

    @Test fun aNullElementNeverBreaksTheGate() {
        assertNotNull(judge("tap 5 5", emptyList(), null))
    }
}

/** The loop's own combination, for tests that want what the planner would end up with. */
private object DeviceGateCombine {
    fun of(base: Verdict, device: Verdict): Verdict = dev.updraft.core.driver.DeviceGate.combine(base, device)
}
