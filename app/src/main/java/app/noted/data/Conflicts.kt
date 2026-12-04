package app.noted.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/*
 * Sync conflicts. A sync app that finds a note changed on two devices keeps one version under
 * the note's name and the other as a copy named like "Note (conflict 2026-12-03-20-07-21).md".
 * Noted merges such copies back into the note line by line and deletes them. Only when both
 * versions changed the same lines is the user asked, in the compare view.
 * The desktop app (desktop/src/conflicts.rs) does the same.
 */

/** A piece of a merge: lines both versions agree on, or a clash between them. */
sealed class Chunk {
    data class Same(val lines: List<String>) : Chunk()
    data class Clash(val ours: List<String>, val theirs: List<String>) : Chunk()
}

object Conflicts {
    /** Told the note's name whenever a conflict copy was merged in on its own. */
    @Volatile var onMerged: ((String) -> Unit)? = null

    /** The note open in the editor. Its copies wait until editing ends, so autosave can't race a merge. */
    @Volatile var editing: String? = null
    // "(conflict …)", "[Conflict …]", "(Daniel's conflicted copy …)"
    private val Tag = Regex("\\s*[(\\[][^()\\[\\]]*conflict[^()\\[\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    // Syncthing: "Note.sync-conflict-20261203-200721-ABCDEFG.md"
    private val SyncthingTag = Regex("\\.sync-conflict-\\d{8}-\\d{6}(-[A-Za-z0-9]+)?", RegexOption.IGNORE_CASE)

    private fun isNoteName(n: String) = !n.startsWith(".") && (n.endsWith(".md", true) || n.endsWith(".markdown", true))

    /** The note a conflict copy belongs to, e.g. "Note.md" for "Note (conflict 2026-12-03-20-07-21).md". */
    fun originalName(name: String): String? {
        if (name.startsWith(".")) return null
        val m = SyncthingTag.find(name) ?: Tag.findAll(name).lastOrNull() ?: return null
        val out = name.removeRange(m.range).trim()
        return out.takeIf { isNoteName(it) && it != name }
    }

    /** The conflict copies in [dir], by the name of the note they belong to, oldest first. */
    fun copiesIn(dir: File): Map<String, List<File>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }
            .mapNotNull { f -> originalName(f.name)?.let { it to f } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, v) -> v.sortedBy { it.name } }

    fun copiesOf(note: File): List<File> = note.parentFile?.let { copiesIn(it)[note.name] } ?: emptyList()

    /** "2026-12-03 20:07" out of a copy's name, for labels; the name itself when there's no date. */
    fun copyLabel(copy: File): String {
        val d = Regex("(\\d{4})-?(\\d{2})-?(\\d{2})[- _T]?(\\d{2})[-:.]?(\\d{2})").find(copy.name)
        return if (d != null) {
            val (y, mo, da, h, mi) = d.destructured
            "$y-$mo-$da $h:$mi"
        } else copy.name.removeMdExtension()
    }

    /* ---------- merging ---------- */

    fun lines(s: String): List<String> = s.split('\n')

    /**
     * Three-way merge of two versions of a note, line by line. [base] is a version both grew
     * from; without one, every line either version has is kept and only lines that the two
     * changed differently clash.
     */
    fun merge(base: List<String>?, ours: List<String>, theirs: List<String>): List<Chunk> {
        val b = base ?: lcs(ours, theirs).map { ours[it.first] }
        val ma = IntArray(b.size) { -1 }
        val mb = IntArray(b.size) { -1 }
        for ((i, j) in lcs(b, ours)) ma[i] = j
        for ((i, j) in lcs(b, theirs)) mb[i] = j
        val out = mutableListOf<Chunk>()
        fun same(l: List<String>) {
            if (l.isEmpty()) return
            val last = out.lastOrNull()
            if (last is Chunk.Same) out[out.size - 1] = Chunk.Same(last.lines + l) else out += Chunk.Same(l)
        }
        fun region(r0: List<String>, a: List<String>, t: List<String>) {
            when {
                a == t -> same(a)
                a == r0 -> same(t)
                t == r0 -> same(a)
                else -> out += Chunk.Clash(a, t)
            }
        }
        var pi = 0
        var pa = 0
        var pb = 0
        for (i in b.indices) {
            if (ma[i] < 0 || mb[i] < 0) continue
            region(b.subList(pi, i), ours.subList(pa, ma[i]), theirs.subList(pb, mb[i]))
            same(listOf(b[i]))
            pi = i + 1; pa = ma[i] + 1; pb = mb[i] + 1
        }
        region(b.subList(pi, b.size), ours.subList(pa, ours.size), theirs.subList(pb, theirs.size))
        return out
    }

    fun isClean(chunks: List<Chunk>) = chunks.none { it is Chunk.Clash }

    /** The merged text, with [pick] saying for each clash: 0 ours, 1 theirs, 2 both. */
    fun text(chunks: List<Chunk>, pick: (Int) -> Int = { 2 }): String {
        val out = mutableListOf<String>()
        var k = 0
        for (c in chunks) when (c) {
            is Chunk.Same -> out += c.lines
            is Chunk.Clash -> {
                when (pick(k++)) {
                    0 -> out += c.ours
                    1 -> out += c.theirs
                    else -> { out += c.ours; out += c.theirs }
                }
            }
        }
        return out.joinToString("\n")
    }

    /** Matching line pairs of a longest common subsequence. Very large middles stay unmatched. */
    fun lcs(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        var p = 0
        while (p < a.size && p < b.size && a[p] == b[p]) p++
        var s = 0
        while (s < a.size - p && s < b.size - p && a[a.size - 1 - s] == b[b.size - 1 - s]) s++
        val out = ArrayList<Pair<Int, Int>>()
        for (i in 0 until p) out += i to i
        val n = a.size - p - s
        val m = b.size - p - s
        if (n > 0 && m > 0 && n.toLong() * m <= 4_000_000L) {
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[p + i] == b[p + j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when {
                    a[p + i] == b[p + j] -> { out += (p + i) to (p + j); i++; j++ }
                    dp[i + 1][j] >= dp[i][j + 1] -> i++
                    else -> j++
                }
            }
        }
        for (k in 0 until s) out += (a.size - s + k) to (b.size - s + k)
        return out
    }

    /* ---------- on disk ---------- */

    /**
     * Merge every conflict copy in [dir] that merges cleanly and delete it (a backup stays in
     * the app's own storage). Returns the names of notes that still have copies, and how many
     * copies were merged.
     */
    fun resolveIn(dir: File): Pair<Set<String>, Int> {
        mergeMetaCopies(dir)
        val left = mutableSetOf<String>()
        var merged = 0
        val now = System.currentTimeMillis()
        for ((name, copies) in copiesIn(dir)) {
            val note = File(dir, name)
            for (copy in copies) {
                // Leave files the sync app may still be writing.
                if (now - copy.lastModified() < 3000) { left += name; continue }
                if (note.absolutePath == editing) { left += name; continue }
                if (!note.exists()) {
                    if (copy.renameTo(note)) merged++ else left += name
                    continue
                }
                if (tryAutoMerge(note, copy)) { merged++; onMerged?.invoke(name.removeMdExtension()) } else left += name
            }
        }
        return left to merged
    }

    private fun tryAutoMerge(note: File, copy: File): Boolean = try {
        val ours = note.readText()
        val theirs = copy.readText()
        if (ours == theirs) { discard(copy); true } else {
            val chunks = merge(SyncBase.baseFor(note, ours, theirs)?.let(::lines), lines(ours), lines(theirs))
            if (isClean(chunks)) {
                val out = text(chunks)
                if (out != ours) { note.writeText(out); SyncBase.wrote(note, out) }
                discard(copy)
                true
            } else false
        }
    } catch (e: Exception) { false }

    /** The compare view: the note's text, the copy's, and how they merge. */
    data class Review(val note: File, val copy: File, val ours: String, val theirs: String, val chunks: List<Chunk>)

    fun review(note: File): Review? {
        val copy = copiesOf(note).firstOrNull() ?: return null
        return try {
            val ours = note.readText()
            val theirs = copy.readText()
            Review(note, copy, ours, theirs, merge(SyncBase.baseFor(note, ours, theirs)?.let(::lines), lines(ours), lines(theirs)))
        } catch (e: Exception) { null }
    }

    /** Save the user's merge into the note and remove the copy. */
    fun apply(r: Review, text: String): Boolean = try {
        // The note changed again on disk since the compare view opened: don't overwrite it.
        if (r.note.readText() != r.ours) false else {
            r.note.writeText(text)
            SyncBase.wrote(r.note, text)
            discard(r.copy)
            true
        }
    } catch (e: Exception) { false }

    /** Keep a copy in the app's own storage, then delete it from the notes folder. */
    private fun discard(copy: File) {
        SyncBase.backup(copy)
        copy.delete()
    }

    /** ".noted (conflict …).json": fold its pins and order into the folder's own and delete it. */
    private fun mergeMetaCopies(dir: File) {
        val metas = (dir.listFiles() ?: return).filter {
            it.isFile && it.name.startsWith(".noted") && it.name.endsWith(".json") && it.name != ".noted.json" &&
                (Tag.containsMatchIn(it.name) || SyncthingTag.containsMatchIn(it.name))
        }
        if (metas.isEmpty()) return
        val meta = Store.readMeta(dir)
        for (f in metas) {
            try {
                val o = JSONObject(f.readText())
                fun add(arr: JSONArray?, into: MutableList<String>) {
                    if (arr == null) return
                    for (i in 0 until arr.length()) arr.optString(i).let { if (it.isNotEmpty() && it !in into) into += it }
                }
                add(o.optJSONArray("pinned"), meta.pinned)
                add(o.optJSONArray("order"), meta.order)
            } catch (_: Exception) {}
        }
        Store.writeMeta(dir, meta)
        metas.forEach { it.delete() }
    }
}

/**
 * What Noted remembers about each note, in its own storage (never in the synced folder): the
 * last text it wrote, and the last few versions that a sync app brought in. Those are versions
 * both devices had, so the newest one that differs from both sides of a conflict is the base
 * of the merge.
 */
object SyncBase {
    var dir: File? = null

    private fun key(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun fileFor(note: File) = dir?.let { File(File(it, "seen"), key(note.absolutePath) + ".json") }

    private class Rec(var wrote: String = "", val seen: MutableList<String> = mutableListOf())

    private fun load(note: File): Rec {
        val f = fileFor(note) ?: return Rec()
        if (!f.exists()) return Rec()
        return try {
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("seen")
            Rec(o.optString("wrote"), MutableList(arr?.length() ?: 0) { arr!!.optString(it) })
        } catch (e: Exception) { Rec() }
    }

    private fun save(note: File, r: Rec) {
        val f = fileFor(note) ?: return
        try {
            f.parentFile?.mkdirs()
            f.writeText(JSONObject().put("wrote", r.wrote).put("seen", JSONArray(r.seen)).toString())
        } catch (_: Exception) {}
    }

    /** Noted wrote [text] to [note]. */
    @Synchronized
    fun wrote(note: File, text: String) {
        val r = load(note)
        r.wrote = key(text)
        save(note, r)
    }

    /** Noted read [text] from [note]; remember it if Noted didn't write it itself. */
    @Synchronized
    fun saw(note: File, text: String) {
        if (text.length > 200_000) return
        val r = load(note)
        if (key(text) == r.wrote || r.seen.lastOrNull() == text) return
        r.seen.remove(text)
        r.seen += text
        while (r.seen.size > 4) r.seen.removeAt(0)
        save(note, r)
    }

    @Synchronized
    fun baseFor(note: File, ours: String, theirs: String): String? =
        load(note).seen.lastOrNull { it != ours && it != theirs }

    /** Keep the last 50 merged-away conflict copies, in case a merge ever needs undoing. */
    fun backup(copy: File) {
        val d = dir?.let { File(it, "resolved") } ?: return
        try {
            d.mkdirs()
            copy.copyTo(File(d, "${System.currentTimeMillis()} ${copy.name}"), overwrite = true)
            d.listFiles()?.sortedByDescending { it.name }?.drop(50)?.forEach { it.delete() }
        } catch (_: Exception) {}
    }
}
