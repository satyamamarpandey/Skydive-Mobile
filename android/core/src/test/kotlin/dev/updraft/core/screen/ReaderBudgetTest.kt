package dev.updraft.core.screen

import dev.updraft.core.screen.T.btn
import dev.updraft.core.screen.T.n
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T7: the cost of a read (docs/NATIVE-APPS-SPEC.md 4.2, 5.1). The time limits are generous multiples: they catch regressions, not device speed. */
class ReaderBudgetTest {
    private fun listScreen(rows: Int, perRow: Int = 3): FakeUiWindows {
        val kids = (0 until rows).map { i ->
            val y = 100 + i * 5
            n("android.view.ViewGroup", f = NodeFlags(clickable = true, listItem = true), b = Rect(0, y, 1080, y + 4), k = (0 until perRow).map { j ->
                n("android.widget.TextView", t = "Item $i part $j", b = Rect(j * 300, y, j * 300 + 290, y + 4))
            })
        }
        return T.windows(T.window(n("androidx.recyclerview.widget.RecyclerView", f = NodeFlags(scrollable = true, collection = true), b = T.FULL, k = kids)))
    }

    @Test fun aFourHundredNodeScreenIsReadFast() {
        val w = listScreen(100, 3) // 100 rows x (1 + 3) + root = 401 nodes
        val r = T.reader(w)
        repeat(20) { r.read() } // warm up
        val times = (0 until 40).map { val t = System.nanoTime(); r.read(); (System.nanoTime() - t) / 1_000_000.0 }.sorted()
        val median = times[times.size / 2]
        // The spec's JVM budget is 5 ms; five times that is the CI ceiling.
        assertTrue("median $median ms", median < 25.0)
        assertTrue("p95 ${times[(times.size * 0.95).toInt()]} ms", times[(times.size * 0.95).toInt()] < 60.0)
    }

    @Test fun theNodeBudgetStopsTheWalkAndMarksTheScreenTruncated() {
        val w = listScreen(800, 3) // 3,201 nodes
        val snap = T.reader(w).read()
        assertTrue(snap.screen.truncated)
        assertTrue("visited ${snap.visited}", snap.visited <= 1500 + 1)
        assertTrue(snap.screen.elements.size <= 120)
    }

    @Test fun aSmallerNodeBudgetIsHonoured() {
        val w = listScreen(100, 3)
        val snap = T.reader(w, budget = ReaderBudget(maxNodes = 50, cacheMillis = 0)).read()
        assertTrue(snap.screen.truncated)
        assertTrue(snap.visited <= 51)
    }

    @Test fun theTimeBudgetStopsTheWalk() {
        val clock = AtomicLong(0)
        // Every look at the clock is 30 ms later than the last: the 50 ms budget is gone after the second check.
        val r = T.reader(listScreen(100, 3), nanos = { clock.addAndGet(30_000_000) })
        val snap = r.read()
        assertTrue(snap.screen.truncated)
        assertTrue("visited ${snap.visited}", snap.visited < 100)
    }

    @Test fun aFastReadIsNotTruncated() {
        val clock = AtomicLong(0)
        val snap = T.reader(listScreen(20, 2), nanos = { clock.addAndGet(1_000) }).read()
        assertFalse(snap.screen.truncated)
    }

    @Test fun theTableSizeStaysBelowTheCapsOnAHugeScreen() {
        val snap = T.reader(listScreen(300, 3), budget = ReaderBudget(maxNodes = 5000, maxMillis = 10_000, cacheMillis = 0)).read()
        assertTrue(snap.screen.elements.size <= 120)
        assertTrue(dev.updraft.core.prompt.formatElements(snap.screen.elements).length <= 8000)
        assertTrue(snap.screen.truncated)
    }

    @Test fun gatherNeverLoopsOnAHugeMergedSubtree() {
        val deepText = (0 until 5000).map { T.text("t$it", Rect(0, 100, 10, 110)) }
        val row = n("android.view.ViewGroup", f = NodeFlags(clickable = true), b = Rect(0, 100, 1080, 300), k = deepText)
        val snap = T.reader(T.windows(T.window(T.root(row)))).read()
        assertTrue(snap.screen.truncated)
        assertTrue(snap.visited <= 1502)
    }

    @Test fun aCachedTableIsHandedOutOnlyWhileNothingChanged() {
        val w = T.windows(T.window(T.root(btn("A"))))
        var now = 1_000L
        val r = ScreenReader(w, { ScreenFx.world }, ScreenState.Awake, NodeLabeller(), ReaderBudget(cacheMillis = 250), millis = { now })
        val first = kotlinx.coroutines.runBlocking { r.snapshot() }
        assertTrue(first === kotlinx.coroutines.runBlocking { r.snapshot() })
        now += 100
        assertTrue("fresh enough", first === kotlinx.coroutines.runBlocking { r.snapshot() })
        r.invalidate()
        val second = kotlinx.coroutines.runBlocking { r.snapshot() }
        assertFalse("an event invalidates", first === second)
        now += 300
        assertFalse("too old", second === kotlinx.coroutines.runBlocking { r.snapshot() })
    }

    @Test fun aCachedTableIsNotUsedAfterTheFrontAppChanged() {
        val w = T.windows(T.window(T.root(btn("A"))))
        val r = ScreenReader(w, { ScreenFx.world }, ScreenState.Awake, NodeLabeller(), ReaderBudget(cacheMillis = 60_000))
        val first = kotlinx.coroutines.runBlocking { r.snapshot() }
        w.list = listOf(T.window(T.root(btn("B", pkg = "com.example.mail"), pkg = "com.example.mail"), pkg = "com.example.mail"))
        val second = kotlinx.coroutines.runBlocking { r.snapshot() }
        assertEquals("com.example.mail", second.screen.appId)
        assertFalse(first === second)
    }
}
