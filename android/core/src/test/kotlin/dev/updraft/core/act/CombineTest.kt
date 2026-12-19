package dev.updraft.core.act

import dev.updraft.core.driver.DeviceGate
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Reason
import dev.updraft.core.gate.Verdict
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** `DeviceGate.combine` keeps the same rule as `DeviceGates.combine` of GateKit (shared/spec/driver.md section 4). */
class CombineTest {
    private fun confirm(app: String = "a", cap: String? = null, reason: String = "r", vararg codes: String) =
        Verdict.Confirm(reason, GateMeta(app, cap, codes.map { Reason(it, "text of $it") }))

    private fun rank(v: Verdict) = when (v) { is Verdict.Run -> 0; is Verdict.Simulate -> 1; is Verdict.Confirm -> 2; is Verdict.Refuse -> 3 }

    @Test fun twoConfirmationsKeepEveryReasonAndTheBaseAction() {
        val b = confirm(codes = arrayOf("x"), reason = "a")
        val d = confirm(cap = "pay", codes = arrayOf("x", "board-button-only"), reason = "b")
        val r = DeviceGate.combine(b, d) as Verdict.Confirm
        assertEquals(listOf("x", "board-button-only"), r.meta.reasons.map { it.code })
        assertEquals("pay", r.meta.cap)
        assertEquals("a; b", r.reason)
    }

    @Test fun theBaseCapabilityIsKeptWhenItHasOne() {
        val r = DeviceGate.combine(confirm(cap = "send", codes = arrayOf("x")), confirm(cap = "pay", codes = arrayOf("y"))) as Verdict.Confirm
        assertEquals("send", r.meta.cap)
    }

    @Test fun aConfirmationThatMeetsItselfIsTheSameObject() {
        val b = confirm(codes = arrayOf("x"))
        assertSame(b, DeviceGate.combine(b, b))
        assertSame(b, DeviceGate.combine(b, confirm(reason = "other", codes = arrayOf("x"))))
    }

    @Test fun aDeviceReasonIsNeverLostBehindABaseWithNoReasons() {
        val b = Verdict.Confirm("ask", GateMeta("a", null, emptyList()))
        val r = DeviceGate.combine(b, confirm(codes = arrayOf(DeviceReasons.CROSS_APP_TEXT), reason = "away")) as Verdict.Confirm
        assertEquals(listOf(DeviceReasons.CROSS_APP_TEXT), r.meta.reasons.map { it.code })
        assertTrue(DeviceReasons.touchOnly(r))
    }

    @Test fun aMergedConfirmationOfAPayAndASensitiveAppIsTouchOnly() {
        val b = confirm(cap = "pay", codes = arrayOf("label:pay"))
        val d = confirm(codes = arrayOf(DeviceReasons.SENSITIVE_APP))
        assertTrue(DeviceReasons.touchOnly(DeviceGate.combine(b, d)))
    }

    @Test fun aPlainRunBecomesTheDevicesConfirmation() {
        val d = confirm(codes = arrayOf("x"))
        assertSame(d, DeviceGate.combine(Verdict.Run(), d))
    }

    @Test fun aDryRunStaysADryRunUnlessRefused() {
        val sim = Verdict.Simulate("dry", GateMeta("a", null, emptyList()))
        assertSame(sim, DeviceGate.combine(sim, confirm(codes = arrayOf("x"))))
        assertSame(sim, DeviceGate.combine(sim, Verdict.Run()))
        val ref = Verdict.Refuse("no", "perm:protected")
        assertSame(ref, DeviceGate.combine(sim, ref))
    }

    @Test fun aRefusalOfTheBaseIsNeverUndone() {
        val ref = Verdict.Refuse("no", "perm:app")
        assertSame(ref, DeviceGate.combine(ref, Verdict.Run()))
        assertSame(ref, DeviceGate.combine(ref, confirm(codes = arrayOf("x"))))
    }

    @Test fun aConfirmationMetByARunIsKept() {
        val b = confirm(codes = arrayOf("x"))
        assertSame(b, DeviceGate.combine(b, Verdict.Run()))
    }

    @Test fun overTenThousandRandomPairsTheResultIsNeverLooserAndNeverLosesAReason() {
        val rnd = Random(7)
        fun any(): Verdict = when (rnd.nextInt(5)) {
            0 -> Verdict.Run()
            1 -> Verdict.Simulate("dry", GateMeta("a", null, emptyList()))
            2, 3 -> Verdict.Confirm("ask", GateMeta("a", listOf(null, "pay", "send")[rnd.nextInt(3)], (0 until rnd.nextInt(3)).map { Reason("c${rnd.nextInt(4)}", "t") }.distinctBy { it.code }))
            else -> Verdict.Refuse("no", "perm:x")
        }
        var merged = 0
        repeat(10_000) {
            val base = any()
            val dev = any()
            val out = DeviceGate.combine(base, dev)
            assertTrue("$base + $dev -> $out", rank(out) >= rank(base))
            if (base is Verdict.Refuse && dev !is Verdict.Refuse) assertSame(base, out)
            if (dev is Verdict.Refuse) assertSame(dev, out)
            if (base is Verdict.Confirm && dev is Verdict.Confirm) {
                out as Verdict.Confirm
                val have = out.meta.reasons.map { it.code }.toSet()
                assertTrue(have.containsAll(base.meta.reasons.map { it.code }) && have.containsAll(dev.meta.reasons.map { it.code }))
                if (out !== base) merged++
            }
            if (base is Verdict.Simulate) assertTrue(out === base || out is Verdict.Refuse)
        }
        assertTrue("the random pairs merged some confirmations ($merged)", merged > 100)
    }
}
