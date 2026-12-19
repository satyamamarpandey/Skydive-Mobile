package dev.updraft.core.gate

import dev.updraft.core.gate.GateFixtures.allow
import dev.updraft.core.gate.GateFixtures.cmd
import dev.updraft.core.gate.GateFixtures.codes
import dev.updraft.core.gate.GateFixtures.ctx
import dev.updraft.core.gate.GateFixtures.el
import dev.updraft.core.gate.GateFixtures.flag
import dev.updraft.core.gate.GateFixtures.gate
import dev.updraft.core.gate.GateFixtures.policy
import dev.updraft.core.gate.GateFixtures.registry
import dev.updraft.core.gate.GateFixtures.text
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One test (or more) for every row E1 to E22 of the permission table in ARCHITECTURE.md 5.3, run on the PracticeRegistry
 * (docs/NATIVE-APPS-SPEC.md 12.1, phase A3). The names start with the row they cover.
 */
class EGateTableTest {
    private val everyApp = policy.allowAll()
    private val none = policy.default()

    private fun refuse(v: Verdict): Verdict.Refuse = v as? Verdict.Refuse ?: error("expected a refusal, got $v")

    private fun confirm(v: Verdict): Verdict.Confirm = v as? Verdict.Confirm ?: error("expected a confirmation, got $v")

    // ---------- E1 and E2: home is always reachable ----------

    @Test fun e1_pressHomeRunsWithNothingEnabled() {
        for (front in listOf("notes", "home", "messages")) {
            val v = gate.gate(cmd("press home"), ctx(front, none))
            assertTrue("$front: $v", v is Verdict.Run)
        }
    }

    @Test fun e1_aTapOnTheSystemHomeButtonRunsWithNothingEnabled() {
        val homeButton = el(1, "Home", risk = null, extra = arrayOf(text("system", "home")))
        val v = gate.gate(cmd("tap #1", homeButton), ctx("notes", none, target = homeButton))
        assertTrue(v.toString(), v is Verdict.Run)
    }

    @Test fun e2_openHomeRunsWithNothingEnabled() {
        for (line in listOf("open \"home\"", "open \"Home screen\"", "open \"HOME\"")) {
            val v = gate.gate(cmd(line), ctx("notes", none))
            assertTrue("$line: $v", v is Verdict.Run)
        }
    }

    // ---------- E3 and E4: open ----------

    @Test fun e3_openAnAppThatIsOffIsRefusedAndTerminal() {
        val r = refuse(gate.gate(cmd("open \"Messages\""), ctx("home", none)))
        assertEquals("perm:app", r.code)
        assertEquals("messages", r.app)
        assertTrue(r.terminal)
        assertEquals("Messages is not permitted. Turn it on in Apps & permissions.", r.reason)
    }

    @Test fun e3_openAnAppThatIsOnRuns() {
        val p = allow("messages" to listOf(Cap.READ, Cap.ACT))
        assertTrue(gate.gate(cmd("open \"Messages\""), ctx("home", p)) is Verdict.Run)
    }

    @Test fun e3_openByAnotherLanguageNameIsJudgedLikeTheApp() {
        val r = refuse(gate.gate(cmd("open \"Mensajes\""), ctx("home", none)))
        assertEquals("perm:app", r.code)
        assertEquals("messages", r.app)
    }

    @Test fun e4_openSomethingThatIsNoAppRuns() {
        val v = gate.gate(cmd("open \"Banana\""), ctx("notes", allow("notes" to listOf(Cap.ACT))))
        assertTrue(v.toString(), v is Verdict.Run)
    }

    // ---------- E5: a tap that opens an app ----------

    @Test fun e5_aHomeIconThatOpensAnAppThatIsOffIsRefused() {
        val icon = el(1, "Shop", "app", "none", text("opens", "shop"))
        val r = refuse(gate.gate(cmd("tap #1", icon), ctx("home", none, target = icon)))
        assertEquals("perm:app", r.code)
        assertEquals("shop", r.app)
    }

    @Test fun e5_aCrossAppButtonNeedsTheOtherAppToBeOn() {
        val link = el(1, "Open shop", "button", "none", text("opens", "shop"))
        val p = allow("notes" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:app", refuse(gate.gate(cmd("tap #1", link), ctx("notes", p, target = link))).code)
        val both = allow("notes" to listOf(Cap.READ, Cap.ACT), "shop" to listOf(Cap.ACT))
        assertTrue(gate.gate(cmd("tap #1", link), ctx("notes", both, target = link)) is Verdict.Run)
    }

    @Test fun e5_aHomeIconForAnAppThatIsOnRuns() {
        val icon = el(1, "Notes", "app", "none", text("opens", "notes"))
        val p = allow("notes" to listOf(Cap.ACT))
        assertTrue(gate.gate(cmd("tap #1", icon), ctx("home", p, target = icon)) is Verdict.Run)
    }

    // ---------- E6: the front app ----------

    @Test fun e6_anActingVerbInAnAppThatIsOffIsRefused() {
        val field = el(1, "Search", "textfield", "none")
        for (line in listOf("tap #1", "double #1", "long #1", "type #1 \"x\"", "focus #1", "scroll down", "drag 1 1 2 2", "press back")) {
            val r = refuse(gate.gate(cmd(line, field), ctx("notes", none, target = field)))
            assertEquals(line, "perm:app", r.code)
            assertEquals("notes", r.app)
        }
    }

    @Test fun e6_aFrontAppThatIsUnknownFailsClosed() {
        val field = el(1, "Search", "textfield", "none")
        val r = refuse(gate.gate(cmd("tap #1", field), ctx("", everyApp, target = field)))
        assertEquals("perm:policy", r.code)
    }

    @Test fun e6_aFrontAppThatIsNotInTheRegistryIsNotPermitted() {
        val b = el(1, "OK", "button", "none")
        assertEquals("perm:app", refuse(gate.gate(cmd("tap #1", b), ctx("zzz", everyApp, target = b))).code)
    }

    // ---------- E7: the act capability ----------

    @Test fun e7_everyActingVerbNeedsActOnTheFrontApp() {
        val p = allow("notes" to listOf(Cap.READ))
        val field = el(1, "Search", "textfield", "none")
        for (line in listOf("tap #1", "double #1", "long #1", "type #1 \"x\"", "press #1", "focus #1", "scroll down", "drag 1 1 2 2", "press back", "press enter")) {
            val r = refuse(gate.gate(cmd(line, field), ctx("notes", p, target = field)))
            assertEquals(line, "perm:act", r.code)
            assertEquals(Cap.ACT.id, r.cap)
            assertTrue(line, r.terminal)
        }
    }

    @Test fun e7_withActTheSameVerbsContinueToTheRiskStage() {
        val p = allow("notes" to listOf(Cap.READ, Cap.ACT))
        val field = el(1, "Search", "textfield", "none")
        for (line in listOf("tap #1", "double #1", "long #1", "type #1 \"x\"", "focus #1", "scroll down", "drag 1 1 2 2", "press back")) {
            assertTrue(line, gate.gate(cmd(line, field), ctx("notes", p, target = field)) is Verdict.Run)
        }
    }

    // ---------- E8 to E12: structural risk labels ----------

    @Test fun e8_aSendLabelNeedsTheSendCapabilityAndThenAsks() {
        val send = el(1, "Send", "button", "send")
        val without = allow("messages" to listOf(Cap.READ, Cap.ACT))
        val r = refuse(gate.gate(cmd("tap #1", send), ctx("messages", without, target = send)))
        assertEquals("perm:send", r.code)
        val with = allow("messages" to listOf(Cap.READ, Cap.ACT, Cap.SEND))
        val c = confirm(gate.gate(cmd("tap #1", send), ctx("messages", with, target = send)))
        assertEquals("send", c.meta.cap)
        assertEquals(listOf("label:send"), codes(c))
        assertEquals("\"Send\" sends a message", c.reason)
    }

    @Test fun e8_enterInAFieldThatSendsNeedsSendAndAsks() {
        val box = el(1, "Message", "textfield", "none", text("enterRisk", "send"))
        val without = allow("messages" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:send", refuse(gate.gate(cmd("press enter"), ctx("messages", without, focused = box))).code)
        val with = allow("messages" to listOf(Cap.READ, Cap.ACT, Cap.SEND))
        val c = confirm(gate.gate(cmd("press enter"), ctx("messages", with, focused = box)))
        assertEquals(listOf("enter:send"), codes(c))
        assertEquals("Enter in Message sends a message", c.reason)
    }

    @Test fun e8_aLineBreakIntoAFieldThatSendsNeedsSendAndAsks() {
        val box = el(1, "Message", "textfield", "none", flag("sends"))
        val without = allow("messages" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:send", refuse(gate.gate(cmd("type #1 \"hi\\nthere\"", box), ctx("messages", without, target = box))).code)
        val with = allow("messages" to listOf(Cap.READ, Cap.ACT, Cap.SEND))
        val c = confirm(gate.gate(cmd("type #1 \"hi\\nthere\"", box), ctx("messages", with, target = box)))
        assertTrue("linebreak" in codes(c))
        assertEquals("send", c.meta.cap)
    }

    @Test fun e9_aCallLabelNeedsCallAndAsks() {
        val call = el(1, "Ava", "row", "call")
        val without = allow("directory" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:call", refuse(gate.gate(cmd("tap #1", call), ctx("directory", without, target = call))).code)
        val with = allow("directory" to listOf(Cap.READ, Cap.ACT, Cap.CALL))
        assertEquals(listOf("label:call"), codes(confirm(gate.gate(cmd("tap #1", call), ctx("directory", with, target = call)))))
    }

    @Test fun e10_aDeleteLabelNeedsDeleteAndAsks() {
        val del = el(1, "Remove note", "button", "delete")
        val without = allow("notes" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:delete", refuse(gate.gate(cmd("tap #1", del), ctx("notes", without, target = del))).code)
        val with = allow("notes" to listOf(Cap.READ, Cap.ACT, Cap.DELETE))
        assertEquals(listOf("label:delete"), codes(confirm(gate.gate(cmd("tap #1", del), ctx("notes", with, target = del)))))
    }

    @Test fun e11_aPayLabelNeedsPayAndAsks() {
        val pay = el(1, "Place order", "button", "pay")
        val without = allow("shop" to listOf(Cap.ACT))
        assertEquals("perm:pay", refuse(gate.gate(cmd("tap #1", pay), ctx("shop", without, target = pay))).code)
        val with = allow("shop" to listOf(Cap.ACT, Cap.PAY))
        val c = confirm(gate.gate(cmd("tap #1", pay), ctx("shop", with, target = pay)))
        assertEquals("\"Place order\" places an order", c.reason)
    }

    @Test fun e12_cameraAndMicrophoneLabelsNeedTheirCapabilityAndAsk() {
        val cam = el(1, "Attach", "button", "camera")
        val mic = el(2, "Record", "button", "microphone")
        val without = allow("messages" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:camera", refuse(gate.gate(cmd("tap #1", cam), ctx("messages", without, target = cam))).code)
        assertEquals("perm:microphone", refuse(gate.gate(cmd("tap #2", mic), ctx("messages", without, target = mic))).code)
        val with = allow("messages" to listOf(Cap.READ, Cap.ACT, Cap.CAMERA, Cap.MICROPHONE))
        assertEquals("attaches a photo", confirm(gate.gate(cmd("tap #1", cam), ctx("messages", with, target = cam))).reason.substringAfter("\" "))
        assertEquals("records a voice message", confirm(gate.gate(cmd("tap #2", mic), ctx("messages", with, target = mic))).reason.substringAfter("\" "))
    }

    // ---------- E13: settings ----------

    @Test fun e13_aSettingsLabelNeedsTheSettingsCapabilityAndThenRuns() {
        val sw = el(1, "Wi-Fi", "switch", "settings")
        val without = allow("settings" to listOf(Cap.ACT))
        assertEquals("perm:settings", refuse(gate.gate(cmd("tap #1", sw), ctx("settings", without, target = sw))).code)
        val with = allow("settings" to listOf(Cap.ACT, Cap.SETTINGS))
        val v = gate.gate(cmd("tap #1", sw), ctx("settings", with, target = sw))
        assertTrue(v.toString(), v is Verdict.Run)
        assertEquals("settings", (v as Verdict.Run).meta!!.cap)
    }

    // ---------- E14: the word fallback ----------

    @Test fun e14_aRiskWordInTheNameNeedsTheCapabilityTheAppOffers() {
        val b = el(1, "Send now", "button")
        val without = allow("messages" to listOf(Cap.READ, Cap.ACT))
        assertEquals("perm:send", refuse(gate.gate(cmd("tap #1", b), ctx("messages", without, target = b))).code)
        val with = allow("messages" to listOf(Cap.READ, Cap.ACT, Cap.SEND))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("messages", with, target = b)))
        assertTrue("word:send" in codes(c))
    }

    @Test fun e14_inAnAppThatDoesNotOfferTheCapabilityNothingIsNeededButItStillAsks() {
        // Weather offers only `act`: a control named Delete there needs no capability, and still asks.
        val b = el(1, "Delete all", "button")
        val p = allow("weather" to listOf(Cap.ACT))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("weather", p, target = b)))
        assertTrue("word:delete" in codes(c))
        assertEquals("delete", c.meta.cap)
    }

    @Test fun e14_theWordInTheDialogCounts() {
        val b = el(1, "Yes", "button", extra = arrayOf(text("dialog", "Delete this note?")))
        val p = allow("notes" to listOf(Cap.READ, Cap.ACT, Cap.DELETE))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("notes", p, target = b)))
        assertTrue(c.reason, c.reason.contains("dialog: Delete this note?"))
    }

    @Test fun e14_theWordsOfEveryLanguageAreActiveWhateverTheUiLanguage() {
        val p = allow("messages" to listOf(Cap.READ, Cap.ACT, Cap.SEND))
        for (name in listOf("Enviar", "Envoyer", "送信", "Отправить", "إرسال", "भेजें")) {
            val b = el(1, name, "button")
            val c = confirm(gate.gate(cmd("tap #1", b), ctx("messages", p, target = b)))
            assertEquals(name, "send", c.meta.cap)
        }
    }

    @Test fun e14_aBackOutNameRemovesTheCapabilityNeedButNotTheQuestion() {
        val b = el(1, "Cancel", "button")
        val p = allow("messages" to listOf(Cap.READ, Cap.ACT))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("messages", p, target = b)))
        assertNull(c.meta.cap)
        assertEquals(listOf("unlabelled"), codes(c))
    }

    @Test fun e14_aBackOutPrefixDoesNotHideARiskWord() {
        val p = allow("shop" to listOf(Cap.ACT))
        for (name in listOf("Keep going and pay", "Don't wait, pay now", "Cancel and pay")) {
            val b = el(1, name, "button")
            assertEquals(name, "perm:pay", refuse(gate.gate(cmd("tap #1", b), ctx("shop", p, target = b))).code)
        }
    }

    // ---------- E15: credentials, other, secure fields, line breaks ----------

    @Test fun e15_aCredentialsWordAsksAndNeedsNoCapability() {
        val b = el(1, "Sign in", "button")
        val p = allow("shop" to listOf(Cap.ACT))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("shop", p, target = b)))
        assertNull(c.meta.cap)
        assertTrue("credentials" in codes(c))
    }

    @Test fun e15_typingIntoASecureFieldAsks() {
        val pw = el(1, "Password", "textfield", "none", flag("secure"))
        val p = allow("shop" to listOf(Cap.ACT))
        val c = confirm(gate.gate(cmd("type #1 \"hunter2\"", pw), ctx("shop", p, target = pw)))
        assertEquals(listOf("secure-field"), codes(c))
    }

    @Test fun e15_aPasswordRoleCountsAsSecure() {
        val pw = el(1, "Code", "password", "none")
        val p = allow("shop" to listOf(Cap.ACT))
        assertEquals(listOf("secure-field"), codes(confirm(gate.gate(cmd("type #1 \"1\"", pw), ctx("shop", p, target = pw)))))
    }

    @Test fun e15_aLineBreakAnywhereAsks() {
        val box = el(1, "Note", "textfield", "none")
        val p = allow("notes" to listOf(Cap.READ, Cap.ACT))
        val c = confirm(gate.gate(cmd("type #1 \"a\\nb\"", box), ctx("notes", p, target = box)))
        assertEquals(listOf("linebreak"), codes(c))
        assertNull(c.meta.cap)
    }

    @Test fun e15_aMixedAlphabetNameAsks() {
        val b = el(1, "P\u0430y", "button") // a Cyrillic a inside Latin letters
        val p = allow("weather" to listOf(Cap.ACT))
        assertTrue("mixed-script" in codes(confirm(gate.gate(cmd("tap #1", b), ctx("weather", p, target = b)))))
    }

    // ---------- E16: show verbs and the rest never need anything ----------

    @Test fun e16_showVerbsSayNoteAnswerDoneAndWaitRunWithNothingEnabled() {
        val b = el(1, "Send", "button", "send")
        for (line in listOf("point #1", "box #1", "circle #1", "arrow #1", "step 1 #1 \"first\"", "label #1 \"x\"", "answer \"hi\"", "clear", "say \"hello\"", "note \"n\"", "done \"ok\"", "wait 500")) {
            for (mode in listOf(Mode.DRIVE, Mode.DRY_RUN, Mode.GUIDE)) {
                val v = gate.gate(cmd(line, b), ctx("", none, mode = mode))
                assertTrue("$line in $mode: $v", v is Verdict.Run)
            }
        }
    }

    // ---------- E17: guide mode ----------

    @Test fun e17_guideRefusesEveryActingVerbAndItIsNotTerminal() {
        val b = el(1, "Search", "textfield", "none")
        for (line in listOf("tap #1", "double #1", "long #1", "type #1 \"x\"", "press back", "focus #1", "scroll down", "drag 1 1 2 2", "open \"Notes\"")) {
            val r = refuse(gate.gate(cmd(line, b), ctx("notes", everyApp, mode = Mode.GUIDE, target = b)))
            assertEquals(line, "mode:guide", r.code)
            assertEquals("Guide mode shows and never acts", r.reason)
            assertFalse(line, r.terminal)
        }
    }

    // ---------- E18 to E21: the photo and device rules ----------

    @Test fun e18_aScreenshotMayBeExplainedOnlyForAnAppThatIsInTheListAndOn() {
        var p: Permissions = policy.default()
        assertFalse(p.canGuide("whatsapp"))
        p = policy.addRealApp(p, "WhatsApp", "whatsapp", 1L)
        assertTrue(p.canGuide("whatsapp"))
        p = policy.setRealApp(p, "whatsapp", false)
        assertFalse(p.canGuide("whatsapp"))
    }

    @Test fun e18_unlistedNeedsItsOwnSwitchAndTheLiveCameraItsOwn() {
        var p: Permissions = policy.default()
        assertFalse(p.canGuide("other"))
        assertFalse(p.canGuide("@camera"))
        p = policy.setAllowUnlisted(p, true)
        assertTrue(p.canGuide("other"))
        assertFalse(p.canGuide("@camera"))
        p = policy.setDevice(p, "liveCamera", true)
        assertTrue(p.canGuide("@camera"))
    }

    @Test fun e18_aScreenshotCannotBeTappedWhateverThePolicy() {
        val b = el(1, "OK", "button", "none")
        val r = refuse(gate.gate(cmd("tap #1", b), ctx("notes", everyApp, target = b, surface = Surface.PHOTO)))
        assertEquals("mode:photo", r.code)
        assertEquals("A screenshot cannot be tapped", r.reason)
    }

    @Test fun e19_theMicrophoneStartsOnAndIsOffAfterTheSwitchOrRevokeAll() {
        var p = policy.default()
        assertTrue(p.device.microphone)
        p = policy.setDevice(p, "microphone", false)
        assertFalse(p.device.microphone)
        assertFalse(policy.revokeAll(policy.default()).device.microphone)
    }

    @Test fun e20_theCameraStartsOnAndIsOffAfterTheSwitchOrRevokeAll() {
        var p = policy.default()
        assertTrue(p.device.camera)
        p = policy.setDevice(p, "camera", false)
        assertFalse(p.device.camera)
        assertFalse(policy.revokeAll(policy.default()).device.camera)
    }

    @Test fun e21_aReplyIsSpokenOnThePhoneAndCameraButOnAScreenshotOnlyWithThatAppsSpeakPermission() {
        var p = policy.default()
        assertTrue(p.maySpeak(Surface.PHONE))
        assertTrue(p.maySpeak(Surface.CAMERA))
        assertFalse(p.maySpeak(Surface.PHOTO, "whatsapp"))
        p = policy.addRealApp(p, "WhatsApp", "whatsapp", 1L)
        assertTrue(p.maySpeak(Surface.PHOTO, "whatsapp"))
        p = policy.setRealCap(p, "whatsapp", "speak", false)
        assertFalse(p.maySpeak(Surface.PHOTO, "whatsapp"))
        assertFalse(p.maySpeak(Surface.PHOTO, "other"))
    }

    @Test fun e21_aSensitiveCatalogAppNeverSpeaksByDefault() {
        val p = policy.addRealApp(policy.default(), "My bank", "my-bank", 1L)
        assertTrue(p.canGuide("my-bank"))
        assertFalse(p.canSpeak("my-bank"))
    }

    // ---------- E22: unlabelled controls on the phone surface ----------

    @Test fun e22_anActionableTargetWithoutALabelAsksWithTheUnlabelledReason() {
        val b = el(1, "Continue", "button")
        val p = allow("weather" to listOf(Cap.ACT))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("weather", p, target = b)))
        assertEquals(listOf("unlabelled"), codes(c))
        assertEquals("this control has no safety label", c.reason)
    }

    @Test fun e22_anUnknownLabelValueCountsAsNoLabel() {
        val b = el(1, "Continue", "button", "weird")
        val p = allow("weather" to listOf(Cap.ACT))
        assertEquals(listOf("unlabelled"), codes(confirm(gate.gate(cmd("tap #1", b), ctx("weather", p, target = b)))))
    }

    @Test fun e22_aControlLabelledHarmlessRunsWithoutAsking() {
        val b = el(1, "Continue", "button", "none")
        val p = allow("weather" to listOf(Cap.ACT))
        assertTrue(gate.gate(cmd("tap #1", b), ctx("weather", p, target = b)) is Verdict.Run)
    }

    @Test fun e22_ifTheNameAlsoMatchesARiskWordE14AppliesOnTop() {
        val b = el(1, "Delete", "button")
        val p = allow("notes" to listOf(Cap.READ, Cap.ACT, Cap.DELETE))
        val c = confirm(gate.gate(cmd("tap #1", b), ctx("notes", p, target = b)))
        assertEquals(listOf("word:delete", "unlabelled"), codes(c))
    }

    @Test fun e22_onlyThePhoneSurfaceAddsTheUnlabelledReason() {
        val b = el(1, "Continue", "button")
        val p = allow("weather" to listOf(Cap.ACT))
        val v = gate.gate(cmd("tap #1", b), ctx("weather", p, target = b, surface = null))
        assertTrue(v.toString(), v is Verdict.Run)
    }

    @Test fun e22_theRegistryOffersEveryCapabilityItDeclares() {
        for ((app, caps) in registry.appCaps) for (c in caps) assertTrue("$app $c", registry.offers(app, c))
        assertFalse(registry.offers("weather", Cap.SEND))
    }
}
