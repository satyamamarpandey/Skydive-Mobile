package dev.updraft.core.overlay

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ink layer's model (spec 4.5): the marks the agent draws, the pointer and the state, as immutable frames. */
class InkOverlayTest {
    private val frames = ArrayList<InkFrame>()
    private val ink = InkOverlay(InkSink { frames.add(it) })
    private val rows = listOf(Element.of(1, "Send", "button", 100, 200, 80, 40))

    private fun cmd(line: String): Command {
        val p = LineParser(ParseOptions(rows, Bounds(1080.0, 2400.0), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    @Test fun pointDrawsAMarkAndGivesWhereToFly() {
        val at = ink.draw(cmd("point 300 400 \"here\""))
        assertEquals(300.0 to 400.0, at)
        assertEquals(Ink.Point(300.0, 400.0, "here"), ink.current.marks.single())
    }

    @Test fun pointOnARowFliesToItsCentre() {
        assertEquals(140.0 to 220.0, ink.draw(cmd("point #1")))
    }

    @Test fun boxCircleArrowStepAndLabelAreDrawn() {
        ink.draw(cmd("box 10 20 100 50 \"a\""))
        ink.draw(cmd("circle 300 300 40"))
        ink.draw(cmd("arrow 10 10 200 200"))
        ink.draw(cmd("step 2 50 60"))
        ink.draw(cmd("label 400 500 \"note\""))
        assertEquals(listOf("Box", "Circle", "Arrow", "Step", "Text"), ink.current.marks.map { it::class.simpleName })
    }

    @Test fun clearTakesTheMarksAndThePointerAway() = runBlocking {
        ink.draw(cmd("point 10 10"))
        ink.moveTo(10.0, 10.0, "x", 0)
        ink.clear()
        assertTrue(ink.current.marks.isEmpty())
        assertNull(ink.current.pointer)
    }

    @Test fun theClearVerbClears() {
        ink.draw(cmd("point 10 10"))
        assertNull(ink.draw(cmd("clear")))
        assertTrue(ink.current.marks.isEmpty())
    }

    @Test fun theMovePutsThePointerWhereTheAgentActs() = runBlocking {
        ink.moveTo(12.0, 34.0, "would tap", 0)
        assertEquals(PointerState(12.0, 34.0, "would tap"), ink.current.pointer)
    }

    @Test fun aPulseCountsUpForTheViewToPlayARing() {
        ink.pulse(); ink.pulse()
        assertEquals(2, ink.current.pulses)
    }

    @Test fun theStateAndItsWordsAreKept() {
        ink.setState("working", "Dry run")
        assertEquals("working" to "Dry run", ink.current.state to ink.current.stateLabel)
    }

    @Test fun aLabelFromTheModelIsCutAndFlattened() {
        val long = "x".repeat(200)
        ink.draw(cmd("point 10 10 \"$long\""))
        assertTrue(ink.current.marks.single().label.length <= InkOverlay.MAX_LABEL)
    }

    @Test fun onlyTheNewestMarksAreKept() {
        repeat(60) { ink.draw(cmd("point 10 ${it + 1}")) }
        assertEquals(InkOverlay.MAX_MARKS, ink.current.marks.size)
        assertEquals(60.0, (ink.current.marks.last() as Ink.Point).y, 0.0)
    }

    @Test fun badgesRideInTheSameFrame() {
        ink.setBadges(listOf(Badge(1, 1, "s", 0, 0, 10, 10)))
        ink.draw(cmd("point 10 10"))
        assertEquals(1, ink.current.badges.size)
        assertEquals(1, ink.current.marks.size)
    }

    @Test fun everyChangeIsPublishedAsANewFrame() {
        ink.pulse(); ink.clear(); ink.setState("done", "")
        assertEquals(3, frames.size)
    }

    @Test fun aCommandThatIsNotADrawingDrawsNothing() {
        assertNull(ink.draw(cmd("tap #1")))
        assertTrue(ink.current.marks.isEmpty())
    }
}
