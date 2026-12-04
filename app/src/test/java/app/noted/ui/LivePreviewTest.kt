package app.noted.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePreviewTest {
    /**
     * A paragraph style edge already breaks the line in Compose; a newline right there would add
     * an empty row (the big gaps around wrapped list items). Those newlines are shown as
     * zero-width spaces, keeping every offset where it was.
     */
    @Test fun noEmptyRowsAroundHangingIndents() {
        val text = "Intro\n1. long item\n2. short\n- bullet\nend"
        val t = LivePreview(0..0, emptySet(), mapOf(1 to 20.sp, 3 to 14.sp)).filter(AnnotatedString(text)).text
        assertEquals(text.length, t.length)
        val edges = t.paragraphStyles.flatMap { listOf(it.start, it.end) }.toSet()
        assertTrue(edges.isNotEmpty())
        for (k in text.indices) if (text[k] == '\n') {
            if (k + 1 in edges) assertEquals('​', t.text[k]) else assertEquals('\n', t.text[k])
        }
        // Without hanging indents the text is untouched.
        val plain = LivePreview(0..0, emptySet()).filter(AnnotatedString(text)).text
        assertEquals(text.count { it == '\n' }, plain.text.count { it == '\n' })
    }
}
