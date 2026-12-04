Noted is a minimal, pure-black markdown editor. Notes are plain `.md` files in a folder you choose, so any sync app can keep phone and computer in step.

### Downloads
| Platform | File |
|---|---|
| Windows 10/11 | `Noted-*-windows-x64.exe` (portable, no install) |
| macOS 11+ (Apple silicon and Intel) | `Noted-*-macos-universal.dmg` or `.zip` |
| Linux | `.AppImage`, `.deb`, or `.tar.gz` |
| Android 11+ | `Noted-*-android.apk` |

### What's new
- **Numbered lists stay in order, always.** Numbering was rebuilt from scratch: after any edit (typing, Enter, paste, cut, dragging blocks, indenting) every list you touched is counted 1, 2, 3 from where it starts. Deleting or moving the first item no longer makes a list start at 2, lists you didn't touch are left as written, nested lists count on their own, and Enter in the middle of an item splits it into two.
- **Sync conflicts clean themselves up.** When a sync app leaves a copy like `Note (conflict 2026-12-03).md`, Noted merges it back into the note and removes the copy. If both devices changed the same lines, the note shows a "Changed on another device too · Review" bar where you pick which version to keep for each clash. Removed copies are backed up inside the app.
- **Rename by double-clicking** a note's title or a folder's name (double-tap on Android).
- **Pin folders** from the pin button in their header.
- **Android:** no more big empty gaps around long list items, and the line you're editing stays above the keyboard.

### First launch on macOS
The app is not notarized by Apple. After moving it to Applications, right-click it and choose **Open**, or run:
```
xattr -cr /Applications/Noted.app
```
