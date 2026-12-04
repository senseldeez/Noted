package app.noted.ui

/*
 * Numbered lists, kept in order after every edit.
 *
 * The rule, in one place:
 *  - After any change (typing, Enter, paste, cut, block moves, toolbar actions) the text before
 *    and after are compared line by line. Every numbered list the change touched is counted
 *    again 1, 2, 3… from its start, with nothing skipped or repeated. Lists the change did not
 *    touch are left exactly as they are.
 *  - A list keeps the start it had before the edit: deleting or moving its first item never
 *    makes it start at 2. Only typing a different number on the first item changes the start.
 *  - Nested lists are counted on their own, and each nested list starts afresh under its parent.
 *
 * Structure: an item indented deeper than the item above is nested under it; blank lines don't
 * end a list; a line of text that isn't indented under the item does, and so does a heading.
 * `1.` and `1)` lists are separate lists. Code blocks are left alone.
 *
 * The desktop app (desktop/src/lists.rs) does exactly the same; the tests are shared in spirit.
 */

private val NumItem = Regex("^([ \\t]*)(\\d{1,9})([.)])([ \\t]+|$)")
private val BulletItem = Regex("^([ \\t]*)([-*+])([ \\t]+|$)")
private val HeadingLine = Regex("^[ \\t]{0,3}#{1,6}([ \\t]|$)")

/** Visual column of char index [end] in [l], counting a tab as 4. */
private fun col(l: String, end: Int): Int {
    var n = 0
    for (k in 0 until end) n += if (l[k] == '\t') 4 else 1
    return n
}

/** One list: its item lines, top to bottom. Only lists at one nesting level; children are runs of their own. */
class ListRun(val ordered: Boolean, val delim: Char) {
    val items = mutableListOf<Int>()
}

/** The number written on an ordered item line, or null. */
fun itemNumber(l: String): Long? = NumItem.find(l)?.groupValues?.get(2)?.toLongOrNull()

/**
 * Every list in [lines], ordered by first item. An item indented deeper than the item above
 * it starts a nested list, so structure never depends on how wide the numbers are.
 */
fun listRuns(lines: List<String>): List<ListRun> {
    class Level(val indent: Int, val run: ListRun)
    val runs = mutableListOf<ListRun>()
    val stack = ArrayList<Level>()
    var fence: String? = null
    for ((i, l) in lines.withIndex()) {
        val t = l.trimStart()
        if (fence != null) {
            if (t.startsWith(fence)) fence = null
            continue
        }
        if (t.isEmpty()) continue
        val ind = col(l, l.length - t.length)
        val num = NumItem.find(l)
        val m = num ?: BulletItem.find(l)
        if (m == null) {
            // Text indented under an item belongs to it; anything else ends the lists it isn't inside.
            if (HeadingLine.containsMatchIn(l)) stack.clear()
            else while (stack.isNotEmpty() && ind <= stack.last().indent) stack.removeAt(stack.size - 1)
            if (t.startsWith("```") || t.startsWith("~~~")) fence = t.substring(0, 3)
            continue
        }
        // Leave the levels this item isn't inside.
        while (stack.isNotEmpty()) {
            val top = stack.last()
            if (ind >= top.indent) break
            val parent = stack.getOrNull(stack.size - 2)
            if (parent != null && ind > parent.indent) break // a sibling, just less indented
            stack.removeAt(stack.size - 1)
        }
        val ordered = num != null
        val delim = if (ordered) num!!.groupValues[3][0] else '-'
        val top = stack.lastOrNull()
        if (top != null && ind <= top.indent) {
            if (top.run.ordered == ordered && top.run.delim == delim) {
                top.run.items += i
                continue
            }
            stack.removeAt(stack.size - 1)
        }
        val run = ListRun(ordered, delim).also { it.items += i }
        runs += run
        stack += Level(ind, run)
    }
    return runs
}

/**
 * For each line of [new], the line of [old] it is (same text), or -1 for a line that was
 * typed, edited or pasted. Unchanged lines around the edit match directly, the edited middle
 * by longest common subsequence, and a line that only moved matches the line it came from.
 */
fun lineMap(old: List<String>, new: List<String>): IntArray {
    val map = IntArray(new.size) { -1 }
    var p = 0
    while (p < old.size && p < new.size && old[p] == new[p]) { map[p] = p; p++ }
    var s = 0
    while (s < old.size - p && s < new.size - p && old[old.size - 1 - s] == new[new.size - 1 - s]) {
        map[new.size - 1 - s] = old.size - 1 - s
        s++
    }
    val oa = p; val ob = old.size - s; val na = p; val nb = new.size - s
    val usedOld = BooleanArray(old.size)
    for (i in 0 until p) usedOld[i] = true
    for (i in ob until old.size) usedOld[i] = true
    val n = ob - oa
    val m = nb - na
    if (n > 0 && m > 0 && n.toLong() * m <= 250_000) {
        // dp[i][j]: LCS length of old[oa+i..ob) and new[na+j..nb).
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (old[oa + i] == new[na + j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                old[oa + i] == new[na + j] -> { map[na + j] = oa + i; usedOld[oa + i] = true; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
    }
    // Lines that moved: same text, nowhere matched yet.
    if (n > 0 && m > 0) {
        val free = HashMap<String, ArrayDeque<Int>>()
        for (o in oa until ob) if (!usedOld[o]) free.getOrPut(old[o]) { ArrayDeque() }.addLast(o)
        for (k in na until nb) if (map[k] < 0) free[new[k]]?.removeFirstOrNull()?.let { map[k] = it }
    }
    return map
}

/**
 * For lines of [new] that [map] left unmatched: the old line they are an edited version of, or -1.
 * Between two matched lines, when as many lines were removed as were added, they pair up in
 * order (typing in a line, indenting it, changing its number).
 */
fun editedPairs(old: List<String>, new: List<String>, map: IntArray): IntArray {
    val pair = IntArray(new.size) { -1 }
    var po = -1
    var pn = -1
    for (k in 0..new.size) {
        val o = if (k < new.size) map[k] else old.size
        if (k < new.size && o < 0) continue
        // Gap between matched (pn, po) and (k, o).
        if (o > po && k - pn - 1 > 0 && k - pn == o - po) {
            for (d in 1 until k - pn) pair[pn + d] = po + d
        }
        pn = k
        po = o
    }
    return pair
}

private fun indentCols(l: String): Int = col(l, l.length - l.trimStart().length)

/** [new] (the text right after an edit of [old]) with the numbered lists the edit touched counted again. */
fun renumberEdit(old: List<String>, new: List<String>): List<String> {
    if (old == new) return new
    val newRuns = listRuns(new).filter { it.ordered }
    if (newRuns.isEmpty()) return new
    val oldRuns = listRuns(old).filter { it.ordered }
    val exact = lineMap(old, new)
    val pair = editedPairs(old, new, exact)
    /** The old line new line [k] was, same or edited, or -1. */
    fun was(k: Int) = if (exact[k] >= 0) exact[k] else pair[k]
    val oldRunOf = IntArray(old.size) { -1 }
    val oldItemIdx = IntArray(old.size) { -1 }
    for ((r, run) in oldRuns.withIndex()) for ((k, i) in run.items.withIndex()) { oldRunOf[i] = r; oldItemIdx[i] = k }
    val oldStart = oldRuns.map { itemNumber(old[it.items[0]]) ?: 1L }
    val newOf = IntArray(old.size) { -1 }
    for (k in new.indices) was(k).let { if (it >= 0) newOf[it] = k }
    val newRunOf = IntArray(new.size) { -1 }
    for ((r, run) in newRuns.withIndex()) for (i in run.items) newRunOf[i] = r

    val out = new.toMutableList()
    for ((r, run) in newRuns.withIndex()) {
        val olds = run.items.map { was(it) }
        // Untouched: the same items as one old list, in the same order, with the same numbers.
        val o0 = olds[0]
        if (o0 >= 0 && oldRunOf[o0] >= 0 && oldRuns[oldRunOf[o0]].items == olds &&
            run.items.all { itemNumber(new[it]) == itemNumber(old[was(it)]) }
        ) continue
        val f = run.items[0]
        val wf = was(f)
        val sameLevel = { k: Int -> was(k).let { it >= 0 && oldRunOf[it] >= 0 && indentCols(old[it]) == indentCols(new[k]) } }
        val start: Long = if (sameLevel(f) && oldItemIdx[wf] == 0) {
            // Still the list's first item: its number is the start (and typing a new one changes it).
            itemNumber(new[f]) ?: 1L
        } else {
            val from = run.items.firstOrNull(sameLevel)
            when {
                from != null -> {
                    val o = oldRunOf[was(from)]
                    // Items of that old list that are now in an earlier list (it was split) still count.
                    val before = oldRuns[o].items.count { oi -> newOf[oi] >= 0 && newRunOf[newOf[oi]] in 0 until r }
                    oldStart[o] + before
                }
                wf >= 0 -> 1L // an item indented or outdented into a list of its own
                else -> itemNumber(new[f]) ?: 1L // a brand-new list: start where it was written
            }
        }
        var n = start
        for (i in run.items) {
            val l = new[i]
            val mm = NumItem.find(l)!!
            out[i] = mm.groupValues[1] + n + l.substring(mm.groups[2]!!.range.last + 1)
            n++
        }
    }
    return out
}

/** Where offset [c] of [old] lands in [new], the same lines with some list numbers changed. */
fun renumberOffset(old: List<String>, new: List<String>, c: Int): Int {
    var s = 0
    var ns = 0
    for (i in old.indices) {
        if (c <= s + old[i].length || i == old.size - 1) {
            val col = c - s
            val w = old[i].length - old[i].trimStart().length
            val d = new[i].length - old[i].length
            return ns + if (col <= w) col else (col + d).coerceIn(w, new[i].length)
        }
        s += old[i].length + 1
        ns += new[i].length + 1
    }
    return c
}

/** [after] (an edit of [before]) with the touched numbered lists counted again, selection kept on the same characters. */
fun renumberAfterEdit(before: String, after: String, a: Int, b: Int): Triple<String, Int, Int> {
    if (before == after) return Triple(after, a, b)
    val lines = after.split('\n')
    val out = renumberEdit(before.split('\n'), lines)
    if (out == lines) return Triple(after, a, b)
    return Triple(out.joinToString("\n"), renumberOffset(lines, out, a), renumberOffset(lines, out, b))
}
