package app.noted.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Numbered lists stay in order through every kind of edit. Mirrors desktop/src/lists.rs tests. */
class ListsTest {
    private fun edit(old: String, new: String) = renumberEdit(old.split('\n'), new.split('\n')).joinToString("\n")

    @Test fun insertAnywhere() {
        assertEquals("1. a\n2. x\n3. b\n4. c", edit("1. a\n2. b\n3. c", "1. a\n2. x\n2. b\n3. c"))
        assertEquals("1. a\n2. b\n3. c\n4. x", edit("1. a\n2. b\n3. c", "1. a\n2. b\n3. c\n4. x"))
        assertEquals("1. x\n2. a\n3. b", edit("1. a\n2. b", "1. x\n1. a\n2. b"))
        // A pasted item above keeps the list's start.
        assertEquals("1. b\n2. a\n3. b", edit("1. a\n2. b", "2. b\n1. a\n2. b"))
        // Pasting items into the middle.
        assertEquals("1. a\n2. x\n3. y\n4. b", edit("1. a\n2. b", "1. a\n1. x\n2. y\n2. b"))
    }

    @Test fun deleteAnywhere() {
        assertEquals("1. b\n2. c", edit("1. a\n2. b\n3. c", "2. b\n3. c"))
        assertEquals("1. a\n2. c", edit("1. a\n2. b\n3. c", "1. a\n3. c"))
        assertEquals("1. a\n2. b", edit("1. a\n2. b\n3. c", "1. a\n2. b"))
        assertEquals("Intro\n1. b", edit("Intro\n1. a\n2. b", "Intro\n2. b"))
        // A list that starts at 5 keeps starting at 5.
        assertEquals("5. b\n6. c", edit("5. a\n6. b\n7. c", "6. b\n7. c"))
    }

    @Test fun moveItems() {
        assertEquals("1. c\n2. a\n3. b", edit("1. a\n2. b\n3. c", "3. c\n1. a\n2. b"))
        assertEquals("1. b\n2. c\n3. a", edit("1. a\n2. b\n3. c", "2. b\n3. c\n1. a"))
        val nine = (1..9).joinToString("\n") { "$it. i$it" }
        val moved = (2..9).joinToString("\n") { "$it. i$it" } + "\n1. i1"
        assertEquals((1..8).joinToString("\n") { "$it. i${it + 1}" } + "\n9. i1", edit(nine, moved))
    }

    @Test fun startIsWhatYouType() {
        assertEquals("4. a\n5. b", edit("1. a\n2. b", "4. a\n2. b"))
        assertEquals("10. a\n11. b", edit("1. a\n2. b", "10. a\n2. b"))
        // A new single line that happens to start with a number is left alone.
        assertEquals("Text\n2024. was a year", edit("Text", "Text\n2024. was a year"))
    }

    @Test fun untouchedListsStayAsWritten() {
        val old = "1. a\n1. b\n\ntext\n\n1. x\n2. y"
        assertEquals("1. a\n1. b\n\ntext!\n\n1. x\n2. y", edit(old, "1. a\n1. b\n\ntext!\n\n1. x\n2. y"))
        // Typing inside an item's text doesn't renumber anything.
        assertEquals("3. a\n7. b!", edit("3. a\n7. b", "3. a\n7. b!"))
    }

    @Test fun nesting() {
        // Indenting an item makes it the first of a nested list.
        assertEquals("1. a\n   1. b\n2. c", edit("1. a\n2. b\n3. c", "1. a\n   2. b\n3. c"))
        // Outdenting a nested item makes it a top-level item again.
        assertEquals("1. a\n   1. x\n2. y\n3. b", edit("1. a\n   1. x\n   2. y\n2. b", "1. a\n   1. x\n2. y\n2. b"))
        // Nested lists count on their own, and bullets in between don't break the outer list.
        assertEquals("1. a\n   - k\n2. n\n3. b", edit("1. a\n   - k\n2. b", "1. a\n   - k\n1. n\n2. b"))
        assertEquals("1. a\n\t1. x\n\t2. y\n2. b", edit("1. a\n\t1. x\n2. b", "1. a\n\t1. x\n\t1. y\n2. b"))
        // A nested list under each parent starts at 1.
        assertEquals("1. a\n   1. x\n2. b\n   1. y\n   2. z", edit("1. a\n   1. x\n2. b\n   1. y", "1. a\n   1. x\n2. b\n   1. y\n   1. z"))
    }

    @Test fun joinAndSplit() {
        // Deleting the text between two lists joins them.
        assertEquals("1. a\n2. b\n3. c\n4. d", edit("1. a\n2. b\ntext\n1. c\n2. d", "1. a\n2. b\n1. c\n2. d"))
        // Text put between items splits the list; the lower part keeps counting.
        assertEquals("1. a\ntext\n2. b\n3. c", edit("1. a\n2. b\n3. c", "1. a\ntext\n2. b\n3. c"))
        // Blank lines don't end a list.
        assertEquals("1. a\n\n2. b\n3. c", edit("1. a\n\n2. b", "1. a\n\n2. b\n1. c"))
        // A heading does.
        assertEquals("1. a\n# H\n1. b\n2. c", edit("1. a\n# H\n1. b", "1. a\n# H\n1. b\n1. c"))
    }

    @Test fun leftAlone() {
        assertEquals("```\n1. a\n1. b\n```", edit("```\n1. a\n```", "```\n1. a\n1. b\n```"))
        assertEquals("1) a\n2) b\n1. c", edit("1) a\n1. c", "1) a\n1) b\n1. c"))
        assertEquals("- a\n- b", edit("- a", "- a\n- b"))
    }

    @Test fun enterSplitsAnItem() {
        val v = TextFieldValue("1. hello world\n2. b", TextRange(8))
        val typed = TextFieldValue("1. hello\n world\n2. b", TextRange(9))
        val r = withListsRenumbered(v.text, Ops.afterChange(v, typed))
        assertEquals("1. hello\n2. world\n3. b", r.text)
        assertEquals(12, r.selection.start)
        // Enter before the number just pushes the item down.
        val v2 = TextFieldValue("1. a\n2. b", TextRange(5))
        val r2 = withListsRenumbered(v2.text, Ops.afterChange(v2, TextFieldValue("1. a\n\n2. b", TextRange(6))))
        assertEquals("1. a\n\n2. b", r2.text)
        // Enter at the end continues the list, Enter on an empty item ends it.
        val v3 = TextFieldValue("1. a\n2. b", TextRange(4))
        val r3 = withListsRenumbered(v3.text, Ops.afterChange(v3, TextFieldValue("1. a\n\n2. b", TextRange(5))))
        assertEquals("1. a\n2. \n3. b", r3.text)
        assertEquals(8, r3.selection.start)
    }

    @Test fun cursorFollowsItsText() {
        val (t, a, _) = renumberAfterEdit("1. a\n2. b", "1. a\n2. x\n2. b", 9, 9)
        assertEquals("1. a\n2. x\n3. b", t)
        assertEquals(9, a)
        val (t2, a2, _) = renumberAfterEdit((1..9).joinToString("\n") { "$it. i" }, (1..9).joinToString("\n") { "$it. i" } + "\n1. new", 47, 47)
        assertEquals("10. new", t2.split('\n').last())
        assertEquals(48, a2)
    }

    @Test fun blockOpsKeepNumbers() {
        val v = TextFieldValue("1. a\n2. b\n3. c")
        fun op(line: Int, o: BlockOp, clip: String = "") = withListsRenumbered(v.text, applyBlockOp(v, line, o, emptySet(), clip) {}!!).text
        assertEquals("1. b\n2. c", op(0, BlockOp.DELETE))
        assertEquals("1. a\n2. b\n3. b\n4. c", op(1, BlockOp.DUPLICATE))
        assertEquals("1. b\n2. a\n3. c", op(0, BlockOp.DOWN))
        assertEquals("1. a\n2. b\n3. x\n4. y\n5. c", op(1, BlockOp.PASTE, "1. x\n2. y"))
        assertEquals("1. x\n2. a\n3. b\n4. c", withListsRenumbered(v.text, TextFieldValue("1. x\n1. a\n2. b\n3. c")).text)
    }

    /** Random documents and random edits: lists always come out counted 1 by 1, and only numbers change. */
    @Test fun randomEdits() {
        val rnd = Random(7)
        val pool = listOf("1. a", "2. b", "3. c", "   1. x", "   2. y", "- d", "text", "", "# H", "1) p", "\t1. t", "```", "9. z")
        repeat(4000) {
            var old = List(rnd.nextInt(1, 12)) { pool[rnd.nextInt(pool.size)] }
            old = normalize(old)
            val new = old.toMutableList()
            repeat(rnd.nextInt(1, 3)) {
                when (rnd.nextInt(5)) {
                    0 -> new.add(rnd.nextInt(new.size + 1), pool[rnd.nextInt(pool.size)])
                    1 -> if (new.size > 1) new.removeAt(rnd.nextInt(new.size))
                    2 -> if (new.size > 1) { val l = new.removeAt(rnd.nextInt(new.size)); new.add(rnd.nextInt(new.size + 1), l) }
                    3 -> { val i = rnd.nextInt(new.size); new[i] = "   " + new[i] }
                    else -> { val i = rnd.nextInt(new.size); new[i] = new[i] + "!" }
                }
            }
            val out = renumberEdit(old, new)
            assertEquals(new.size, out.size)
            for (i in new.indices) assertEquals("only numbers change", new[i].replace(Regex("^(\\s*)\\d+"), "$1#"), out[i].replace(Regex("^(\\s*)\\d+"), "$1#"))
            // Every list the edit touched is counted 1 by 1; doing it again changes nothing.
            for (run in listRuns(out).filter { it.ordered }) {
                val nums = run.items.map { itemNumber(out[it])!! }
                if (run.items.any { out[it] != new[it] }) for (k in 1 until nums.size) assertEquals("$old -> $new -> $out", nums[k - 1] + 1, nums[k])
            }
            // A later edit somewhere else leaves the numbers alone.
            assertEquals("stable: $old -> $new", out + "after", renumberEdit(out, out + "after"))
        }
    }

    /** Count every list from its first number, the state a document is in after normal editing. */
    private fun normalize(lines: List<String>): List<String> {
        val out = lines.toMutableList()
        for (run in listRuns(lines).filter { it.ordered }) {
            var n = itemNumber(lines[run.items[0]])!!
            for (i in run.items) { out[i] = out[i].replaceFirst(Regex("\\d+"), (n++).toString()) }
        }
        return out
    }
}
