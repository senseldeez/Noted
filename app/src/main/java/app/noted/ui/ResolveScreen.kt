package app.noted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noted.AppViewModel
import app.noted.data.Chunk
import app.noted.data.Conflicts
import app.noted.data.removeMdExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What to keep from a clash. */
private const val MINE = 0
private const val OTHER = 1
private const val BOTH = 2

/**
 * Compare view for a sync conflict whose two versions changed the same lines. Lines both agree
 * on are shown dimmed; for each clash the user taps the version to keep, or keeps both.
 * Saving writes the note and deletes the conflict copy; the next copy (if any) follows.
 */
@Composable
fun ResolveScreen(vm: AppViewModel, file: File) {
    var review by remember(file) { mutableStateOf<Conflicts.Review?>(null) }
    var loaded by remember(file) { mutableStateOf(false) }
    var note by remember(file) { mutableStateOf<String?>(null) }
    val picks = remember(file) { mutableStateListOf<Int>() }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        val r = withContext(Dispatchers.IO) {
            file.parentFile?.let { Conflicts.resolveIn(it) }
            Conflicts.review(file)
        }
        picks.clear()
        r?.chunks?.forEach { if (it is Chunk.Clash) picks += BOTH }
        review = r
        loaded = true
    }
    LaunchedEffect(file) { load() }
    LaunchedEffect(loaded, review) { if (loaded && review == null) vm.pop() }

    Column(Modifier.fillMaxSize().background(C.Black).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Back, "Back") { vm.pop() }
            Text(file.name.removeMdExtension(), fontSize = 12.sp, color = C.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val r = review ?: return@Column
        val other = "Other version · " + Conflicts.copyLabel(r.copy)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Sync conflict", fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp)
            Text(
                "This note was changed on two devices in the same place. Everything else is merged already. " +
                    "Tap the version to keep, or keep both.",
                fontSize = 13.sp, lineHeight = 19.sp, color = C.Text3,
            )
            Spacer(Modifier.height(4.dp))
            var k = 0
            r.chunks.forEachIndexed { ci, c ->
                when (c) {
                    is Chunk.Same -> Context(c.lines, first = ci == 0, last = ci == r.chunks.size - 1)
                    is Chunk.Clash -> {
                        val idx = k++
                        val p = picks.getOrElse(idx) { BOTH }
                        Version("This note", c.ours, p == MINE || p == BOTH) { picks[idx] = MINE }
                        Version(other, c.theirs, p == OTHER || p == BOTH) { picks[idx] = OTHER }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Chip("Keep both", p == BOTH) { picks[idx] = BOTH }
                        }
                    }
                }
            }
            note?.let { Text(it, fontSize = 12.sp, color = C.Muted) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PillButton("Cancel", primary = false, modifier = Modifier.weight(1f)) { vm.pop() }
            PillButton("Save", primary = true, modifier = Modifier.weight(1f)) {
                val text = Conflicts.text(r.chunks) { picks.getOrElse(it) { BOTH } }
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { Conflicts.apply(r, text) }
                    note = if (ok) null else "The note changed while you were looking. Showing it again."
                    load()
                }
            }
        }
    }
}

/** Lines both versions agree on, dimmed; long runs are cut down to the lines next to a clash. */
@Composable
private fun Context(lines: List<String>, first: Boolean, last: Boolean) {
    val keep = 2
    val shown: List<String?> = when {
        lines.size <= keep * 2 + 1 -> lines
        first -> listOf(null) + lines.takeLast(keep)
        last -> lines.take(keep) + listOf(null)
        else -> lines.take(keep) + listOf(null) + lines.takeLast(keep)
    }
    Column(Modifier.padding(horizontal = 4.dp)) {
        shown.forEach { l ->
            if (l == null) Text("⋯", fontSize = 13.sp, color = C.Syntax)
            else Text(l.ifEmpty { " " }, fontSize = 13.sp, lineHeight = 19.sp, color = C.Muted)
        }
    }
}

@Composable
private fun Version(label: String, lines: List<String>, picked: Boolean, onPick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (picked) C.Pill else C.Black)
            .border(if (picked) 2.dp else 1.dp, if (picked) C.White else C.Border, shape)
            .clickable(onClickLabel = "Keep $label", onClick = onPick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (picked) C.White else C.Muted)
        if (lines.isEmpty() || lines.all { it.isBlank() }) {
            Text("Removed these lines", fontSize = 13.sp, fontStyle = FontStyle.Italic, color = C.Muted)
        } else {
            Text(lines.joinToString("\n"), fontSize = 14.sp, lineHeight = 21.sp, color = if (picked) C.White else C.Text3)
        }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.clip(shape).then(if (on) Modifier.background(C.White) else Modifier.border(1.5.dp, C.Border, shape))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    ) { Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (on) C.Black else C.White) }
}
