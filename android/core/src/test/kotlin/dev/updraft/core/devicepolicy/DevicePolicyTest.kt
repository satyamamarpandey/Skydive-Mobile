package dev.updraft.core.devicepolicy

import dev.updraft.core.devicepolicy.DeviceFixtures.auth
import dev.updraft.core.devicepolicy.DeviceFixtures.bank
import dev.updraft.core.devicepolicy.DeviceFixtures.chat
import dev.updraft.core.devicepolicy.DeviceFixtures.music
import dev.updraft.core.devicepolicy.DeviceFixtures.policy
import dev.updraft.core.devicepolicy.DeviceFixtures.scanned
import dev.updraft.core.devicepolicy.DeviceFixtures.settings
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.parseLine
import dev.updraft.core.gate.GateContext
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.SafetyGate
import dev.updraft.core.gate.TargetRef
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.AppCategory
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Caps
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceStateCodec
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.Surface
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** D1 to D4 of docs/ARCHITECTURE.md 5.2 on installed apps, and the categories of spec 6.2. */
class DevicePolicyTest {
    private val p = policy()
    private val mp = music.pkg

    // ---------- D1: everything is off by default ----------

    @Test fun d1_aFreshStateAndAFreshScanHaveNothingOn() {
        assertEquals(emptyList<String>(), p.enabledIds(Permissions()))
        val s = scanned()
        assertEquals(emptyList<String>(), p.enabledIds(s))
        assertTrue(s.apps.values.all { g -> !g.enabled && g.caps.values.none { it } })
        assertFalse(s.can(p.registry, mp, Cap.READ))
    }

    @Test fun d1_theFirstScanMarksNothingNewAndALaterScanMarksTheNewApp() {
        val first = scanned()
        assertTrue(first.apps.values.none { it.isNew })
        val more = DeviceFixtures.policy(DeviceFixtures.all + InstalledApp("com.example.fresh", "Fresh"))
        val second = more.reconcile(first, 2_000L)
        assertTrue(second.apps.getValue("com.example.fresh").isNew)
        assertFalse(second.apps.getValue(mp).isNew)
        assertEquals(listOf("com.example.fresh"), more.newlyFound(first, second))
    }

    @Test fun d1_vanishedAppsGoAndTheirGrantsWithThem() {
        var s = p.setApp(scanned(), mp, true)
        val fewer = DeviceFixtures.policy(DeviceFixtures.all - music)
        s = fewer.reconcile(s, 3_000L)
        assertFalse(mp in s.apps)
        assertFalse(s.appEnabled(mp))
    }

    // ---------- D2: enabling grants only read and act ----------

    @Test fun d2_enablingAnAppGrantsReadAndActAndNothingElse() {
        val s = p.setApp(scanned(), mp, true)
        assertTrue(s.can(p.registry, mp, Cap.READ))
        assertTrue(s.can(p.registry, mp, Cap.ACT))
        for (c in Cap.entries - setOf(Cap.READ, Cap.ACT)) assertFalse(c.id, s.can(p.registry, mp, c))
        assertEquals(scanned().rev + 1, s.rev)
    }

    @Test fun d2_aHighRiskCapabilityIsAlwaysItsOwnSwitch() {
        var s = p.setApp(scanned(), mp, true)
        for (c in Caps.highRisk) {
            assertFalse(s.can(p.registry, mp, c))
            s = p.setCap(s, mp, c, true)
            assertTrue(s.can(p.registry, mp, c))
        }
        assertEquals(setOf(Cap.SEND, Cap.CALL, Cap.DELETE, Cap.PAY, Cap.CAMERA, Cap.MICROPHONE), Caps.highRisk)
    }

    // ---------- D3: disabling clears every capability ----------

    @Test fun d3_disablingClearsAllCapabilitiesAndReEnablingStartsFromTheDefaults() {
        var s = p.setApp(scanned(), mp, true)
        s = p.setCap(s, mp, Cap.PAY, true)
        s = p.setApp(s, mp, false)
        assertTrue(s.apps.getValue(mp).caps.values.none { it })
        s = p.setApp(s, mp, true)
        assertFalse("a stale Pay grant must not come back", s.can(p.registry, mp, Cap.PAY))
        assertTrue(s.can(p.registry, mp, Cap.READ))
    }

    @Test fun d3_aCapabilityCannotBeTurnedOnWhileTheAppIsOff() {
        val s = scanned()
        assertSame(s, p.setCap(s, mp, Cap.SEND, true))
    }

    // ---------- D4: a permission does not replace a confirmation ----------

    private val sendButton = Element.of(1, "Send", "button", 10, 10, 80, 40, mapOf("risk" to JsonPrimitive("send")))

    private fun verdict(s: Permissions, app: String = mp): Verdict {
        val gate = SafetyGate(p.registry)
        val cmd = parseLine("tap #1", ParseOptions(elements = listOf(sendButton))) as Command
        return gate.gate(cmd, GateContext(mode = Mode.DRIVE, policy = s, app = app, target = TargetRef.Given(sendButton), surface = Surface.PHONE))
    }

    @Test fun d4_withSendOnTheGateStillAsksAndWithSendOffItRefusesTerminally() {
        var s = p.setApp(scanned(), mp, true)
        val refused = verdict(s)
        assertTrue(refused is Verdict.Refuse && refused.terminal)
        s = p.setCap(s, mp, Cap.SEND, true)
        assertTrue("a permission is not a confirmation", verdict(s) is Verdict.Confirm)
    }

    @Test fun d4_anAppThatIsOffIsRefusedForEveryCommand() {
        val r = verdict(scanned()) as Verdict.Refuse
        assertTrue(r.terminal)
    }

    // ---------- categories (6.2) ----------

    @Test fun protectedAppsAreNeverListedAndNeverEnabled() {
        val reg = p.registry
        val listed = reg.apps.map { it.pkg }.toSet()
        for (a in listOf(DeviceFixtures.permissionController, DeviceFixtures.installer, DeviceFixtures.vpn, DeviceFixtures.updraft)) {
            assertFalse(a.pkg, a.pkg in listed)
            assertEquals(AppCategory.PROTECTED, reg.category(a.pkg))
            val s = scanned()
            assertSame(s, p.setApp(s, a.pkg, true, credentialOk = true))
        }
        assertEquals(AppCategory.PROTECTED, reg.category("android"))
    }

    @Test fun sensitiveByListByPatternAndByTheUser() {
        val reg = DeviceFixtures.registry(userSensitive = setOf(chat.pkg))
        assertEquals(AppCategory.SENSITIVE, reg.category(settings.pkg))
        assertEquals(AppCategory.SENSITIVE, reg.category(auth.pkg))
        assertEquals(AppCategory.SENSITIVE, reg.category(bank.pkg))
        assertEquals(AppCategory.SENSITIVE, reg.category(chat.pkg))
        assertEquals(AppCategory.NORMAL, reg.category(music.pkg))
        for (name in listOf("com.x.mywallet", "com.y.otpgen", "org.z.keepassxc", "com.w.my2fa", "com.v.passwordsafe", "com.u.payments")) {
            assertEquals(name, AppCategory.SENSITIVE, reg.category(name))
        }
        assertEquals(AppCategory.SENSITIVE, reg.category("uk.gov.id"))
    }

    @Test fun anAppThatIsNotInTheScanIsUnknownAndCannotBeEnabled() {
        val s = scanned()
        assertSame(s, p.setApp(s, "com.example.ghost", true))
        assertEquals("com.example.ghost", p.registry.label("com.example.ghost"))
    }

    @Test fun enablingASensitiveAppNeedsTheCredentialAndGrantsActOnly() {
        val s = scanned()
        assertTrue(p.needsCredential(bank.pkg))
        assertFalse(p.needsCredential(mp))
        assertSame("without the credential nothing changes", s, p.setApp(s, bank.pkg, true))
        val on = p.setApp(s, bank.pkg, true, credentialOk = true)
        assertTrue(on.can(p.registry, bank.pkg, Cap.ACT))
        assertFalse("read starts off in a sensitive app", on.can(p.registry, bank.pkg, Cap.READ))
    }

    @Test fun readInASensitiveAppNeedsTheCredentialToo() {
        val on = p.setApp(scanned(), auth.pkg, true, credentialOk = true)
        assertSame(on, p.setCap(on, auth.pkg, Cap.READ, true))
        assertTrue(p.setCap(on, auth.pkg, Cap.READ, true, credentialOk = true).can(p.registry, auth.pkg, Cap.READ))
        assertFalse(p.needsCredential(bank.pkg, enabling = false))
    }

    @Test fun switchingASensitiveAppOffNeedsNoCredential() {
        val on = p.setApp(scanned(), bank.pkg, true, credentialOk = true)
        assertFalse(p.setApp(on, bank.pkg, false).appEnabled(bank.pkg))
    }

    @Test fun allowRecommendedPicksTheSpecCategoriesAndNothingSensitiveOrProtected() {
        val s = p.applyRecommended(Permissions(), 5_000L)
        val on = p.enabledIds(s).toSet()
        assertEquals(
            setOf(music.pkg, DeviceFixtures.video.pkg, DeviceFixtures.photos.pkg, DeviceFixtures.maps.pkg, DeviceFixtures.news.pkg, DeviceFixtures.clock.pkg, DeviceFixtures.calculator.pkg),
            on,
        )
        for (id in on) {
            assertTrue(s.can(p.registry, id, Cap.READ) && s.can(p.registry, id, Cap.ACT))
            for (c in Caps.highRisk) assertFalse(s.can(p.registry, id, c))
        }
        assertFalse(bank.pkg in on || settings.pkg in on || auth.pkg in on)
    }

    @Test fun recommendedNeverIncludesAMediaAppThatIsSensitive() {
        val sensitiveMusic = InstalledApp("com.example.paymusic", "Pay Music", AndroidCategory.AUDIO)
        val pol = DeviceFixtures.policy(listOf(sensitiveMusic, music))
        assertEquals(setOf(mp), pol.enabledIds(pol.applyRecommended(Permissions(), 1L)).toSet())
    }

    @Test fun groupsPutSensitiveFirstAndLeaveOutEmptyOnes() {
        val groups = p.registry.grouped()
        assertEquals("sensitive", groups.first().first.id)
        assertEquals(groups.map { it.first.ordinal }, groups.map { it.first.ordinal }.sorted())
        assertTrue(groups.all { it.second.isNotEmpty() })
        assertTrue(groups.first().second.map { it.pkg }.containsAll(listOf(bank.pkg, settings.pkg, auth.pkg)))
    }

    @Test fun anAppLabelIsCleanedOfDirectionAndControlCharacters() {
        val evil = InstalledApp("com.example.evil", "Pay\u202E gnidnes\u0007\u200B", AndroidCategory.UNDEFINED)
        val reg = DeviceFixtures.registry(listOf(evil))
        assertEquals("Pay gnidnes", reg.apps.single().label)
        assertEquals(AppRef.App(evil.pkg), reg.resolveApp("pay gnidnes"))
    }

    @Test fun resolveAppIsByLabelAndTheLauncherIsHome() {
        val reg = p.registry
        assertEquals(AppRef.App(mp), reg.resolveApp(" music "))
        assertEquals(AppRef.Home, reg.resolveApp("Home screen"))
        assertNull(reg.resolveApp("nothing like it"))
    }

    // ---------- normalising untrusted state (D7) ----------

    @Test fun normalizeKeepsOnlyInstalledNonProtectedGrantsWithKnownCapabilities() {
        val raw = buildJsonObject {
            put("rev", 7)
            put("practice", buildJsonObject {
                put(mp, buildJsonObject { put("enabled", true); put("caps", buildJsonObject { put("read", true); put("telepathy", true); put("send", "yes") }) })
                put("com.example.ghost", buildJsonObject { put("enabled", true) })
                put(DeviceFixtures.installer.pkg, buildJsonObject { put("enabled", true) })
                put("__proto__", buildJsonObject { put("enabled", true) })
                put("../etc", buildJsonObject { put("enabled", true) })
            })
        }
        val n = p.normalize(raw)
        assertEquals(setOf(mp), n.apps.keys)
        assertTrue(n.can(p.registry, mp, Cap.READ))
        assertFalse(n.can(p.registry, mp, Cap.SEND))
        assertEquals(Cap.entries.map { it.id }.toSet(), n.apps.getValue(mp).caps.keys)
        assertEquals(7L, n.rev)
    }

    @Test fun normalizeDropsCapabilitiesOfAnAppThatIsOffAndSurvivesGarbage() {
        val raw = buildJsonObject { put("practice", buildJsonObject { put(mp, buildJsonObject { put("enabled", false); put("caps", buildJsonObject { put("pay", true) }) }) }) }
        assertFalse(p.normalize(raw).apps.getValue(mp).caps.getValue("pay"))
        for (junk in listOf(null, JsonPrimitive("x"), JsonPrimitive(3), JsonObject(emptyMap()))) assertEquals(emptyList<String>(), p.enabledIds(p.normalize(junk)))
    }

    @Test fun theStateFileRoundTripsAndAnUnreadableFileIsTheDefaults() {
        val s = p.setApp(scanned(), mp, true)
        val text = DeviceStateCodec.encode(s, setOf(chat.pkg, "not a package!"))
        val d = DeviceStateCodec.decode(text)
        assertEquals(setOf(chat.pkg), d.userSensitive)
        assertEquals(s.toJson(), p.normalize(d.permissions).toJson())
        for (bad in listOf(null, "", "{", "[]", "\u0000")) {
            val x = DeviceStateCodec.decode(bad)
            assertNull(x.permissions)
            assertEquals(emptySet<String>(), x.userSensitive)
        }
    }

    @Test fun revokeAllTurnsEverythingOffAndKeepsTheList() {
        var s = p.setApp(scanned(), mp, true)
        s = p.setCap(s, mp, Cap.SEND, true)
        s = p.setDevice(s, "screenCapture", true)
        val r = p.revokeAll(s)
        assertEquals(emptyList<String>(), p.enabledIds(r))
        assertEquals(s.apps.keys, r.apps.keys)
        assertFalse(r.device.microphone || r.device.screenCapture)
        assertTrue(r.rev > s.rev)
    }

    @Test fun summaryIsOffOrTheCapabilityLabelsJoinedByCommas() {
        val s = scanned()
        assertEquals("Off", p.summary(s, mp, "Off", "No actions") { Caps.label(it) })
        val on = p.setApp(s, mp, true)
        assertEquals("Read content, Tap, type and scroll", p.summary(on, mp, "Off", "No actions") { Caps.label(it) })
        assertEquals("No actions", p.summary(p.setCap(p.setCap(on, mp, Cap.READ, false), mp, Cap.ACT, false), mp, "Off", "No actions") { Caps.label(it) })
    }

    @Test fun deviceSwitchesAreOnlyMicrophoneAndScreenCapture() {
        val s = scanned()
        assertTrue(p.setDevice(s, "screenCapture", true).device.screenCapture)
        assertSame(s, p.setDevice(s, "liveCamera", true))
        assertSame(s, p.setDevice(s, "nonsense", true))
    }

    @Test fun theAccessSummaryNamesOnlyEnabledApps() {
        val on = p.setApp(scanned(), mp, true)
        assertEquals("Apps you may use: Music (read content, tap, type and scroll).", p.accessSummary(on))
        assertEquals("Apps you may use: none.", p.accessSummary(scanned()))
    }

    @Test fun validPackageNames() {
        assertTrue(DevicePolicy.validPackage("com.example.app_1"))
        for (bad in listOf("", "android", "1com.x", "com..x", "com.x y", "com.x/..", "a".repeat(300) + ".b")) assertFalse(bad, DevicePolicy.validPackage(bad))
        assertNotNull(AndroidCategory.entries.firstOrNull { it.id == "maps" })
    }
}
