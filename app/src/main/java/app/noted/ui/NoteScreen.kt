package app.noted.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noted.AppViewModel
import app.noted.Screen
import app.noted.data.Conflicts
import app.noted.data.Store
import app.noted.data.SyncBase
import app.noted.data.removeMdExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Poll [f] and call [onChange] with its text after it changed on disk (a sync app wrote it).
 * Waits until size and time have held still for one more look, so a half-written file is skipped.
 */
private suspend fun watchFile(f: File, onChange: (String) -> Unit) {
    fun stamp() = f.lastModified() to f.length()
    var last = withContext(Dispatchers.IO) { stamp() }
    var pending = false
    while (true) {
        delay(700)
        val now = withContext(Dispatchers.IO) { stamp() }
        if (now != last) { last = now; pending = true; continue }
        if (!pending) continue
        pending = false
        val disk = withContext(Dispatchers.IO) { try { f.readText() } catch (e: Exception) { null } } ?: continue
        onChange(disk)
    }
}

private fun readSafe(f: File): String = try { f.readText().also { SyncBase.saw(f, it) } } catch (e: Exception) { "" }
private fun writeSafe(f: File, s: String) = try { f.writeText(s); SyncBase.wrote(f, s); true } catch (e: Exception) { false }

/**
 * While a note is open, merge in any sync conflict copies of it that merge cleanly (unless
 * [auto] is off) and report whether some still need the compare view.
 */
private suspend fun watchConflicts(f: File, auto: Boolean, onState: (Boolean) -> Unit) {
    while (true) {
        val open = withContext(Dispatchers.IO) {
            val dir = f.parentFile ?: return@withContext false
            if (auto) f.name in Conflicts.resolveIn(dir).first else Conflicts.copiesOf(f).isNotEmpty()
        }
        onState(open)
        delay(4000)
    }
}

/** Bar under the header when a conflict copy of this note needs a look. */
@Composable
private fun ConflictBar(onReview: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(16.dp)).background(C.Pill)
            .clickable(onClickLabel = "Review sync conflict", onClick = onReview)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Changed on another device too", fontSize = 13.sp, color = C.Text2, modifier = Modifier.weight(1f))
        Box(Modifier.clip(RoundedCornerShape(14.dp)).background(C.White).padding(horizontal = 14.dp, vertical = 7.dp)) {
            Text("Review", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = C.Black)
        }
    }
}

private fun startsWithH1(src: String): Boolean =
    src.lineSequence().firstOrNull { it.isNotBlank() }?.let { classifyLine(it).let { i -> i.kind == LineKind.HEADING && i.level == 1 } } == true

/** The note's name above its text, when it doesn't start with its own # title. */
private val TitleStyle = androidx.compose.ui.text.TextStyle(
    fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp, color = C.White,
)

@Composable
fun NoteScreen(vm: AppViewModel, screen: Screen.Note) {
    if (screen.editing) EditScreen(vm, screen.file, screen.cursor) else ReadScreen(vm, screen.file)
}

@Composable
private fun ReadScreen(vm: AppViewModel, file: File) {
    var text by remember(file) { mutableStateOf<String?>(null) }
    var pinned by remember(file) { mutableStateOf(false) }
    var modified by remember(file) { mutableStateOf(0L) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            val t = readSafe(file)
            val p = Store.isPinned(file)
            val m = file.lastModified()
            withContext(Dispatchers.Main) { text = t; pinned = p; modified = m }
        }
    }
    // Follow the note on disk, so edits synced in from another device show up live.
    LaunchedEffect(file) {
        watchFile(file) { disk ->
            if (disk != text) { text = disk; modified = file.lastModified() }
            SyncBase.saw(file, disk)
        }
    }
    var conflict by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) { watchConflicts(file, auto = true) { conflict = it } }
    val root = vm.root
    val folderName = file.parentFile?.let { if (it == root) "Noted" else it.name } ?: ""

    Box(Modifier.fillMaxSize().background(C.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.Back, "Back") { vm.pop() }
                Text(folderName, fontSize = 12.sp, color = C.Muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconBtn(if (pinned) Icons.PinFilled else Icons.Pin, if (pinned) "Unpin note" else "Pin note", size = 18.dp) {
                    pinned = !pinned
                    vm.setPinned(listOf(file), pinned)
                }
                Box {
                    IconBtn(Icons.More, "Note options") { menu = true }
                    Menu(menu, { menu = false }, listOf("Rename" to { dialog = "rename" }, "Delete" to { dialog = "delete" }))
                }
            }
            if (conflict) ConflictBar { vm.push(Screen.Resolve(file)) }
            val t = text ?: return@Column
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 30.dp, end = 22.dp, top = 8.dp, bottom = 120.dp),
            ) {
                if (!startsWithH1(t)) {
                    EditableTitle(file.name.removeMdExtension(), TitleStyle, Modifier.fillMaxWidth().padding(bottom = 14.dp)) { vm.rename(file, it) }
                }
                if (t.isBlank()) {
                    Text("Empty note. Tap the pencil to start writing.", fontSize = 13.sp, color = C.Muted)
                } else {
                    MarkdownReader(
                        t, folded = vm.foldsFor(file), onToggleFold = { vm.toggleFold(file, it) },
                        onToggleTask = { line ->
                            val nt = toggleTaskLine(t, line)
                            text = nt
                            scope.launch(Dispatchers.IO) { writeSafe(file, nt); modified = file.lastModified() }
                        },
                        // Double-tap a line: open the editor with the caret right there.
                        onEditAt = { at -> vm.replaceTop(Screen.Note(file, editing = true, cursor = at)) },
                    )
                }
                Spacer(Modifier.height(18.dp))
                Box(Modifier.fillMaxWidth().height(2.dp).background(C.Divider))
                val words = wordCount(t)
                val ago = if (modified > 0) DateUtils.getRelativeTimeSpanString(modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase() else ""
                Text(
                    "$words ${if (words == 1) "word" else "words"}" + (if (ago.isNotEmpty()) " · edited $ago" else ""),
                    fontSize = 11.sp, color = C.Muted, modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = 24.dp)
                .size(60.dp).clip(CircleShape).background(C.White)
                .clickable(onClickLabel = "Start editing") { vm.replaceTop(Screen.Note(file, editing = true)) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Edit, "Start editing", tint = C.Black, modifier = Modifier.size(24.dp)) }
    }

    when (dialog) {
        "rename" -> NameDialog("Rename", file.name.removeMdExtension(), "Rename", { dialog = null }) { name ->
            dialog = null
            vm.rename(file, name)
        }
        "delete" -> ConfirmDialog("Delete?", "\"${file.name.removeMdExtension()}\" will be deleted from your phone.", "Delete", { dialog = null }) {
            dialog = null
            vm.delete(listOf(file))
            vm.pop()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditScreen(vm: AppViewModel, file: File, cursor: Int?) {
    var value by remember(file) { mutableStateOf<TextFieldValue?>(null) }
    var saved by remember(file) { mutableStateOf("") }
    var history by remember(file) { mutableStateOf<History?>(null) }
    val focus = remember { FocusRequester() }
    val reveal = remember { BringIntoViewRequester() }
    var editorLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(file) {
        val t = withContext(Dispatchers.IO) { readSafe(file) }
        val at = (cursor ?: t.length).coerceIn(0, t.length)
        val v = TextFieldValue(t, TextRange(at))
        saved = t
        history = History(v)
        value = v
        delay(50)
        try { focus.requestFocus() } catch (_: Exception) {}
    }

    val v = value
    // Autosave shortly after typing stops.
    LaunchedEffect(v?.text) {
        val t = v?.text ?: return@LaunchedEffect
        if (t == saved) return@LaunchedEffect
        delay(600)
        withContext(Dispatchers.IO) { writeSafe(file, t) }
        saved = t
    }
    val latest by rememberUpdatedState(value?.text)
    var conflict by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) { watchConflicts(file, auto = false) { conflict = it } }
    DisposableEffect(file) {
        Conflicts.editing = file.absolutePath
        onDispose {
            if (Conflicts.editing == file.absolutePath) Conflicts.editing = null
            val t = latest
            if (t != null && t != saved) Thread { writeSafe(file, t) }.start()
        }
    }

    // Follow the note on disk: edits synced in from another device are merged in live, keeping
    // whatever was typed here since the last save, and the cursor.
    LaunchedEffect(file) {
        watchFile(file) { disk ->
            if (disk == saved) return@watchFile
            SyncBase.saw(file, disk)
            val cur = value ?: return@watchFile
            val (merged, c1) = mergeNote(saved, cur.text, disk, cur.selection.end)
            val (_, c0) = mergeNote(saved, cur.text, disk, cur.selection.start)
            saved = disk
            if (merged != cur.text) {
                val nv = TextFieldValue(merged, TextRange(c0.coerceIn(0, merged.length), c1.coerceIn(0, merged.length)))
                history?.record(cur, nv, force = true)
                value = nv
            }
        }
    }
    val toolbar = remember { NotedTextToolbar() }
    val scrollState = rememberScrollState()
    var viewport by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }

    // Keep the line being edited in sight, above the keyboard: whenever the cursor moves, the
    // text changes, or the visible area shrinks (the keyboard sliding up), scroll just enough
    // to show the cursor's line with a little room below it.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val visibleH = viewport?.height
    LaunchedEffect(v?.selection, v?.text, visibleH, editorLayout == null) {
        delay(24) // let the new text lay out first
        val l = editorLayout ?: return@LaunchedEffect
        val cur = value ?: return@LaunchedEffect
        val len = l.layoutInput.text.length
        if (len != cur.text.length) return@LaunchedEffect
        val r = l.getCursorRect(cur.selection.end.coerceIn(0, len))
        val room = with(density) { 36.dp.toPx() }
        try { reveal.bringIntoView(androidx.compose.ui.geometry.Rect(r.left, r.top - room / 2, r.right, r.bottom + room)) } catch (_: Exception) {}
    }

    fun save(then: () -> Unit) {
        val t = value?.text
        scope.launch {
            if (t != null && t != saved) withContext(Dispatchers.IO) { writeSafe(file, t) }
            if (t != null) saved = t
            then()
        }
    }
    fun done() = save { vm.replaceTop(Screen.Note(file, editing = false)) }
    BackHandler { done() }

    fun change(next: TextFieldValue, force: Boolean = false) {
        val prev = value ?: return
        val smart = if (force) next else Ops.afterChange(prev, next)
        // Every edit keeps the numbered lists it touched counted in order.
        val fixed = if (smart.text == prev.text) smart else withListsRenumbered(prev.text, smart)
        history?.record(prev, fixed, force)
        value = fixed
    }

    Column(Modifier.fillMaxSize().background(C.Black).statusBarsPadding().navigationBarsPadding().imePadding()) {
        val h = history
        h?.version // read so undo/redo enablement recomposes
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Back, "Back to folder") { save { vm.pop() } }
            Text(
                if (v == null || v.text == saved) "Saved" else "Editing",
                fontSize = 12.sp, color = C.Muted, modifier = Modifier.weight(1f),
            )
            IconBtn(Icons.Undo, "Undo", tint = if (h?.canUndo == true) C.White else C.Muted, size = 20.dp) {
                val cur = value ?: return@IconBtn
                h?.undo(cur)?.let { value = it }
            }
            IconBtn(Icons.Redo, "Redo", tint = if (h?.canRedo == true) C.White else C.Muted, size = 20.dp) {
                val cur = value ?: return@IconBtn
                h?.redo(cur)?.let { value = it }
            }
            Spacer(Modifier.width(6.dp))
            ReadButton { done() }
        }
        if (v == null) return@Column
        if (conflict) ConflictBar { save { vm.replaceTop(Screen.Note(file, editing = false)); vm.push(Screen.Resolve(file)) } }
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .onGloballyPositioned { viewport = it.boundsInWindow() }
                .verticalScroll(scrollState)
                .padding(start = 30.dp, end = 22.dp, top = 8.dp, bottom = 24.dp),
        ) {
            if (!startsWithH1(v.text)) {
                EditableTitle(file.name.removeMdExtension(), TitleStyle, Modifier.fillMaxWidth().padding(bottom = 14.dp)) { name ->
                    save { vm.rename(file, name) }
                }
            }
            CompositionLocalProvider(LocalTextToolbar provides toolbar) {
                LiveEditor(
                    v, { change(it) }, focus,
                    folded = vm.foldsFor(file), onToggleFold = { vm.toggleFold(file, it) },
                    onLayout = { editorLayout = it },
                    modifier = Modifier.fillMaxWidth().bringIntoViewRequester(reveal),
                    scroll = scrollState,
                    viewport = { viewport },
                )
            }
            // Tapping below the text focuses the end of the note.
            Spacer(
                Modifier.fillMaxWidth().height(240.dp).clickable(indication = null, interactionSource = null) {
                    value = v.copy(selection = TextRange(v.text.length))
                    try { focus.requestFocus() } catch (_: Exception) {}
                },
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = !v.selection.collapsed || toolbar.shown,
            enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
        ) {
            SelectionBar(v, { change(it, force = true) }, { toolbar.hide() }, Modifier.padding(bottom = 8.dp))
        }
        FormatToolbar(v, { change(it, force = true) }, Modifier.padding(bottom = 8.dp))
    }
}

/** Solid pill at the top of the editor: jump straight back to reading mode. */
@Composable
private fun ReadButton(onClick: () -> Unit) {
    Row(
        Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(C.White)
            .clickable(onClickLabel = "Back to reading mode", onClick = onClick)
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Read, null, tint = C.Black, modifier = Modifier.size(18.dp))
        Text("Read", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = C.Black)
    }
}
