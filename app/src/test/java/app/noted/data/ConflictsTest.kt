package app.noted.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConflictsTest {
    private fun ls(s: String) = Conflicts.lines(s)

    @Test fun names() {
        assertEquals("Geschenke.md", Conflicts.originalName("Geschenke (conflict 2026-11-29-22-29-38).md"))
        assertEquals("Geschenke.md", Conflicts.originalName("Geschenke (conflict 2026-12-03-20-07-21).md"))
        assertEquals("To do (2).md", Conflicts.originalName("To do (2) (Conflict 2026-12-03).md"))
        assertEquals("Note.md", Conflicts.originalName("Note.md (conflict 2026-12-03-20-07-21)"))
        assertEquals("Note.md", Conflicts.originalName("Note (Daniel's conflicted copy 2026-12-03).md"))
        assertEquals("Note.md", Conflicts.originalName("Note.sync-conflict-20261203-200721-ABCDEFG.md"))
        assertNull(Conflicts.originalName("Geschenke.md"))
        assertNull(Conflicts.originalName("Conflict resolution.md"))
        assertNull(Conflicts.originalName("Notes (2026).md"))
        assertNull(Conflicts.originalName(".noted (conflict 2026-12-03).json"))
    }

    @Test fun twoWayKeepsAdditionsFromBoth() {
        val a = ls("# Gifts\n- Mum: scarf\n- Dad: book")
        val b = ls("# Gifts\n- Mum: scarf\n- Dad: book\n- Anna: tea")
        val c = Conflicts.merge(null, a, b)
        assertTrue(Conflicts.isClean(c))
        assertEquals("# Gifts\n- Mum: scarf\n- Dad: book\n- Anna: tea", Conflicts.text(c))

        val a2 = ls("# Gifts\n- Leo: lego\n- Mum: scarf\n- Dad: book")
        val c2 = Conflicts.merge(null, a2, b)
        assertTrue(Conflicts.isClean(c2))
        assertEquals("# Gifts\n- Leo: lego\n- Mum: scarf\n- Dad: book\n- Anna: tea", Conflicts.text(c2))
    }

    @Test fun twoWayClashesOnDifferentEdits() {
        val c = Conflicts.merge(null, ls("a\nb mine\nc"), ls("a\nb theirs\nc"))
        assertFalse(Conflicts.isClean(c))
        assertEquals("a\nb mine\nc", Conflicts.text(c) { 0 })
        assertEquals("a\nb theirs\nc", Conflicts.text(c) { 1 })
        assertEquals("a\nb mine\nb theirs\nc", Conflicts.text(c) { 2 })
    }

    @Test fun threeWayTakesOneSidedEdits() {
        val base = ls("a\nb\nc\nd\ne")
        val ours = ls("a\nB!\nc\nd\ne")
        val theirs = ls("a\nb\nc\nd\ne\nf")
        val c = Conflicts.merge(base, ours, theirs)
        assertTrue(Conflicts.isClean(c))
        assertEquals("a\nB!\nc\nd\ne\nf", Conflicts.text(c))
        // A deletion on one side sticks.
        val c2 = Conflicts.merge(base, ls("a\nc\nd\ne"), ls("a\nb\nc\nd\nE!"))
        assertTrue(Conflicts.isClean(c2))
        assertEquals("a\nc\nd\nE!", Conflicts.text(c2))
    }

    @Test fun threeWaySameEditOnBothSides() {
        val c = Conflicts.merge(ls("a\nb"), ls("a\nx\nb"), ls("a\nx\nb"))
        assertTrue(Conflicts.isClean(c))
        assertEquals("a\nx\nb", Conflicts.text(c))
    }

    @Test fun threeWayClash() {
        val c = Conflicts.merge(ls("a\nb\nc"), ls("a\nmine\nc"), ls("a\ntheirs\nc"))
        assertEquals(listOf(Chunk.Same(listOf("a")), Chunk.Clash(listOf("mine"), listOf("theirs")), Chunk.Same(listOf("c"))), c)
    }

    @Test fun trailingNewlineKept() {
        val c = Conflicts.merge(null, ls("a\n"), ls("a\nb\n"))
        assertEquals("a\nb\n", Conflicts.text(c))
    }
}
