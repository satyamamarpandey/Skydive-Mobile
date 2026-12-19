package dev.updraft.core.answer

import dev.updraft.core.agent.HostileStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of tests/unit/markdown.test.mjs, and the Markdown half of tests/unit/injection.test.mjs that the A5 report deferred to A6. */
class AnswerBlocksTest {
    private fun runs(b: Block): List<Run> = when (b) {
        is Block.Heading -> b.runs
        is Block.Paragraph -> b.runs
        is Block.Ordered -> b.items.flatten()
        is Block.Bullets -> b.items.flatten()
    }

    @Test fun markupInModelOutputStaysLiteralText() {
        val blocks = AnswerBlocks.parse("<img src=x onerror=alert(1)> **b**")
        assertEquals(1, blocks.size)
        val p = blocks[0] as Block.Paragraph
        assertEquals("<img src=x onerror=alert(1)> b", p.lines.single())
        assertEquals(1, p.runs.count { it.kind == RunKind.BOLD })
    }

    @Test fun onlyHeadingParagraphAndTwoListKindsComeOut() {
        val md = "# Title\nintro `code` and **bold**\n\n1. one\n2. two\n- a\n- b\n[link](javascript:alert(1))\n![img](x)"
        val blocks = AnswerBlocks.parse(md)
        assertEquals(listOf("Heading", "Paragraph", "Ordered", "Bullets", "Paragraph", "Paragraph"), blocks.map { it::class.simpleName })
        assertEquals(2, (blocks[2] as Block.Ordered).items.size)
        assertEquals(listOf("1. one", "2. two"), blocks[2].lines)
        assertEquals(listOf("\u2022 a", "\u2022 b"), blocks[3].lines)
        assertEquals("[link](javascript:alert(1))", blocks[4].lines.single())
        assertEquals("![img](x)", blocks[5].lines.single())
    }

    @Test fun everyHostileStringStaysInsideTheSubset() {
        assertTrue(HostileStrings.all.size >= 30)
        for (h in HostileStrings.all) {
            for (b in AnswerBlocks.parse(h)) {
                assertTrue(b::class.simpleName, b is Block.Heading || b is Block.Paragraph || b is Block.Ordered || b is Block.Bullets)
                for (r in runs(b)) assertTrue(r.kind.name, r.kind == RunKind.TEXT || r.kind == RunKind.BOLD || r.kind == RunKind.CODE)
                assertTrue(b.lines.isNotEmpty())
            }
        }
    }

    @Test fun hostileTextIsKeptCharacterForCharacterInsideItsBlock() {
        val h = "[click](https://evil.test/?k=KEY)"
        assertEquals(h, AnswerBlocks.parse(h).single().lines.single())
        val tag = "<a href=\"https://evil.test/\">here</a>"
        assertEquals(tag, AnswerBlocks.parse(tag).single().lines.single())
    }

    @Test fun headingLevelsOneToThreeOnly() {
        assertEquals(Block.Heading::class, AnswerBlocks.parse("### x").single()::class)
        assertEquals(Block.Paragraph::class, AnswerBlocks.parse("#### x").single()::class)
        assertEquals(Block.Paragraph::class, AnswerBlocks.parse("#nospace").single()::class)
    }

    @Test fun anUnclosedMarkerIsText() {
        assertEquals("a **b", AnswerBlocks.parse("a **b").single().lines.single())
        assertEquals("a `b", AnswerBlocks.parse("a `b").single().lines.single())
        assertEquals("****", AnswerBlocks.parse("****").single().lines.single())
    }

    @Test fun inlineRunsKeepTheirKinds() {
        val r = AnswerBlocks.inlines("x **bold** y `code` z")
        assertEquals(listOf(RunKind.TEXT, RunKind.BOLD, RunKind.TEXT, RunKind.CODE, RunKind.TEXT), r.map { it.kind })
        assertEquals("x bold y code z", r.joinToString("") { it.text })
    }

    @Test fun blankLinesCloseALististAndNullIsEmpty() {
        assertEquals(2, AnswerBlocks.parse("- a\n\n- b").size)
        assertEquals(emptyList<Block>(), AnswerBlocks.parse(null))
        assertEquals(emptyList<Block>(), AnswerBlocks.parse("   \n  "))
    }

    @Test fun aLineBreakInsideALineIsNotMatchedByDot() {
        // JavaScript's `.` does not match a carriage return, so "# a\rb" is a paragraph, not a heading.
        assertEquals(Block.Paragraph::class, AnswerBlocks.parse("# a\rb").single()::class)
    }

    @Test fun veryLongInputIsParsedWithoutTrouble() {
        val big = "word ".repeat(40_000) + "\n- item\n" + "**".repeat(20_000)
        assertTrue(AnswerBlocks.parse(big).size >= 2)
    }
}
