# Changelog

All notable changes are documented here. Format follows Keep a Changelog.

## [Unreleased]

### Added: external file change detection and conflict handling
- Open files are checked for external changes when a tab is activated, when the app
  returns to the foreground, and before saving in place. A clean tab silently reloads
  the changed file; a tab with unsaved edits shows a modal **File changed on disk**
  dialog (toggled by title/modified metadata first, with a first-4 KiB hash fallback).
- The conflict dialog offers Cancel, Reload, Diff (disabled placeholder for the separate
  diff task) and Overwrite. Cancel keeps the local text, draft and unresolved state and
  does not repeat the same prompt; pressing Save shows it again. Reload replaces the
  whole document as one undoable edit, keeps the tab identity and viewport, updates
  format and baseline and drops the draft. Overwrite writes the local buffer
  immediately, keeps undo history and becomes clean; on read-only or untitled tabs it
  falls back to Save as.
- Saving first probes the backing file and aborts into the conflict flow on a dirty
  conflict; the save transaction also verifies size and head hash while building its
  backup and aborts before truncating on a mismatch. Drafts move to format v3 with the
  external baseline while old v2 drafts still load as having no baseline. If the provider
  cannot be queried or reloaded, local text, dirty state, baseline, draft and editing
  stay untouched and a readable one-shot notice is shown. If the file itself was
  deleted externally, the tab is marked dirty with a **The file was deleted** notice and
  Save falls back to the create-document picker (Save as) instead of refusing to save.
  File trees are not refreshed automatically when returning to the foreground.

### Added: workspace file operations
- Long-press a file, folder or the folder root in the workspace tree to open its context
  menu: files offer Copy / Cut / Rename / Delete; folders add Paste / Create new file /
  Create new folder; the root offers Create new file / Create new folder / Paste / Close
  folder. Copy, cut and paste use an in-memory single-entry workspace clipboard; pasting
  a duplicate name appends ` (1)`, ` (2)`, ... and cutting into the same folder is a
  no-op. The clipboard clears when the workspace switches or closes.
- Creating/renaming uses an inline-validated name dialog (blank, forbidden characters,
  reserved names, length and duplicate sibling checks) that keeps its draft across
  rotation; Delete always asks for confirmation first, with folder wording warning that
  its contents are removed. Read-only folders disable create/rename/delete/paste/cut
  while keeping Copy and Close folder available; operation results and typed failures
  appear inside the drawer.
- Creating a file opens it as a tab; creating a folder does not expand it. Renaming or
  moving an open file updates the tab URI, name, path and save handle while preserving
  text, dirty state, undo history, selection, scroll and the draft slot. Deleting an
  open file/folder or closing the folder turns affected tabs into dirty drafts instead
  of closing them; renaming/moving a folder asks to save/discard/cancel only the tabs
  confirmed inside that subtree, then reloads just the affected directories and prunes
  stale expanded paths and cached listings.
- SAF providers without rename/move support fall back to streaming copy plus delete
  (recursively for folders) and non-empty folder deletes fall back to recursive delete;
  failures and cancellation clean up partial copies, keep the source intact and map
  provider errors to readable messages. Closing the folder clears its persisted workspace
  and expanded paths, cancels in-flight tree work, clears the clipboard and releases
  unreferenced old tree grants without touching settings, the tab snapshot or drafts.

### Added: workspace file-tree drawer
- The top-left **Sidebar** button opens a drawer with the current workspace folder tree.
  Folders are loaded lazily when expanded, entries keep the classifier's directory-first
  order, long names are ellipsized, and rows are indented by depth. Loading, per-folder
  error/retry, truncation and depth-limit rows stay inside the affected subtree.
- Ignored entries are shown dimmed by default; **Hide ignored** hides them for the current
  session only (it resets on restart or folder switch). Tapping a file opens it through
  the normal open flow (reusing an existing or blank tab, otherwise adding a tab) and
  closes the drawer; the active tab's file is highlighted by exact document URI.
- The drawer header shows the folder name, a **Read-only folder** badge, **Refresh** (with
  **Cancel** while loading) and the hide-ignored switch. With no folder it offers
  **Open folder**; a folder whose grant/root disappeared shows the reason and
  **Choose folder again** inside the drawer. The old persistent workspace status row was
  removed so workspace prompts no longer take space above the editor.
- Expanded folder paths are remembered across restarts in the workspace preferences and
  cleared when switching folders; cached listings stay in memory with a 50,000-entry cap.

### Added: open a folder workspace
- **More options → Open folder** picks a SAF directory tree and stores it as the single
  current workspace (independent `rcode_workspace` preferences, separate from settings
  and the tab snapshot). The picker asks for persisted read/write prefix access; a
  provider that grants read only becomes a read-only workspace, and a refused grant or
  unlistable root shows an error instead of pretending to be writable.
- The workspace status row shows the folder name, a read-only marker, or the reason the
  workspace is unavailable, together with a **Choose folder again** action. A restored
  workspace whose grant/root disappeared keeps its name, open tabs and drafts; it never
  crashes or clears tabs.
- Documents inside the tree inherit the tree root's grant and never take or release a
  per-document grant. Switching folders keeps the old tree grant while tabs opened from
  it remain open, releases it when the last such tab closes, and keeps at most four tree
  grants (only unreferenced old ones are dropped; referenced grants are always kept).

### Fix: dark theme no longer flashes light on a cold start, and the snackbar follows it
- Selecting **Dark** while the system is light used to show the light theme until the
  saved setting finished loading. The theme is now mirrored to a one-line startup hint
  that is read before the first frame, and the launch window uses an explicit dark
  theme, so the app opens dark in one step.
- The snackbar in the dark theme stays dark now. It was using Material's "inverse"
  surface, which is light in a dark theme; it now uses the theme's own surface.

### Added: light and dark themes (follow the system)
- **Settings → Theme** offers *Follow system*, *Light* and *Dark*. The choice is stored
  with the other settings, so it survives a restart (M2-A2); *Follow system* switches as
  soon as Android switches, without restarting the app.
- The editor, syntax highlighting, line numbers, selection, caret and handles, scrollbar,
  IME composing underline and the bottom bar all use a hand-written palette per theme.
  The dark syntax colours are re-picked for the dark canvas instead of reusing the light
  ones, and both palettes are checked to WCAG AA contrast (4.5:1 for text, 3:1 for
  non-text parts) by a unit test.
- Switching the theme repaints the editor in place: the document, cursor, selection,
  scroll position and undo history are untouched, so it cannot interrupt typing or a
  composing IME.
- The launch window follows the system light/dark setting, so a dark system no longer
  flashes a white screen on a cold start; the status-bar and navigation-bar icon colours
  follow the active theme.

### Fix: a picked file that reported read-only although it was writable
- The picker's SAF grant is now persisted **before** the file is read, and verified against
  `ContentResolver.persistedUriPermissions` instead of being taken on trust. A provider
  that refuses a persistent grant (some third-party file managers and cloud providers,
  on API 24 in particular) used to look exactly like a read-only file: editing worked
  until the app process died, then the file could not be reopened — after a device
  restart the grant was always gone. It is now reported as its own case in logcat.
- A failed or cancelled open drops the grant it just took again, so the app does not
  accumulate unused entries in its persisted-grant list; a grant an open tab holds (or a
  restored tab that still refers to its file) is never released, and closing a tab only
  asks the platform for the flags it actually lists.
- The fallback chain when persisting the grant is read+write → read. A write-only grant is
  never requested: saving in place needs reading the file back, so such a grant would only
  take a slot in the persisted-grant list.

### Fix: lost SAF grant on a restored tab, and the discard-close crash
- A tab restored from the session snapshot whose file can no longer be read (usually a
  persisted SAF grant that did not survive an app update or a reinstall) no longer
  stays silently empty: the editor shows a persistent banner with the reason and two
  actions, **Pick the file again** and **Close tab**. Picking the file reloads it into
  the same tab (same `tabId`, place in the strip and window), restores the write
  handle, and drops the grant of the URI that could no longer be used. The old one-shot
  snackbar is still shown, so the failure is reported even if the banner is missed.
- The restore checks `ContentResolver.persistedUriPermissions` **before** reading, so a
  dropped grant is reported without asking the provider (some providers answer a
  revoked URI with an empty stream instead of an error, which looked like an empty
  file). A provider that reports a size but streams no bytes is also treated as a
  failed read instead of an empty document.
- Closing a dirty tab with **Discard** no longer crashes with
  `IllegalStateException: EditorSession object has already been destroyed`. The editor
  view is rebound to the neighbouring tab before the closed session is handed to the
  highlight worker (which closes it on its own thread), and applying a tab's installed
  tab width / wrap width only records the values instead of loading a viewport from the
  session that is being replaced.

### T-0049 (settings page and layered settings)
- `More options → Settings` now opens a real settings page: a landing page with the
  planned categories and an **editor settings** page for font size, line numbers, soft
  wrap, tab width and space tabs. The font row is read-only (`monospace` only in M2),
  and controls that belong to later tasks (theme, line height, format on save,
  relative line numbers, whitespace marks, indent guides, rainbow brackets, backup,
  `settings.toml`, reset defaults) are visible but disabled instead of doing nothing.
- Settings changed on that page are **global**: they are written through
  `SettingsRepository` and survive a process restart. The page always shows the stored
  global value, even when the current tab has a temporary `Edit`-menu override; in
  that case it shows a one-line hint.
- The `Edit` menu keeps its temporary settings: they are per-tab, in memory only, and
  are never written to DataStore, a draft or the session snapshot. Effective values
  are merged as `defaults → global → tab override`; a tab without an override follows
  global changes immediately, and closing a tab drops its overrides. Switching,
  restoring and closing tabs as a feature remains T-0066.
- The settings page is an overlay above the editor (navigation-compose handles its two
  pages), so the editor keeps its content, caret and viewport while the page is open.
  The covered editor also stops taking input, so a hardware keyboard or an IME cannot
  edit the hidden document. Back closes the page at its start destination; rotation
  keeps the page and its values.
- The font-size and tab-width steppers add every tap up, even when they are tapped
  faster than the stored value comes back; a rejected write falls back to the stored
  value instead of staying on an optimistic one.

### T-0064 (configurable tab width and soft/hard tabs)
- Tab display width is now configurable from 1 to 8 columns (default 4). Only existing
  `\t` characters change width; spaces always count one column, and no text is rewritten,
  converted or re-indented. The Rust wrap index and the Kotlin layout, caret, selection,
  hit testing, scrolling and syntax-highlight runs all use the same width.
- Soft tabs (`soft_tabs`, default on) decide what a new Tab press inserts: `tab_width`
  spaces when on, one `\t` when off. The bottom-bar Tab button, a hardware Tab key and
  the bottom-bar highlight now share one policy. `Shift+Tab` still goes to the platform,
  and a selection is replaced as one undoable step.
- The app reads the global `tab_width` / `soft_tabs` values without ever writing them
  back (the settings page and session overrides remain T-0049). Switching settings never
  changes the document bytes, version, caret, selection, undo history or dirty flag, and
  inserted spaces are not merged or reinterpreted when the width changes later.
- Activating, opening or creating a tab installs the current tab width in that tab's Rust
  visual index in the background; the editor keeps the old installed width until the
  rebuild completes, so a tab switch cannot show geometry that disagrees with the index.
  With soft wrap off the install is O(1).

### T-0062 (More options menu)
- The "More options" menu is now fully translated (English and Simplified Chinese)
  instead of hard-coded Chinese text, and every item has a test tag so UI tests do
  not depend on the device language.
- "New file" opens a name dialog and creates an empty tab with that name. No file is
  created on disk: the tab is saved later through the usual save-as flow. The name is
  trimmed, cannot be blank or contain a path separator, and is clamped to the limits
  of the draft/snapshot stores.
- "Close file" closes the active tab through the same Save / Discard / Cancel dialog
  as the tab strip's close button, and is disabled while a dialog or a save is in
  flight.
- "Exit" leaves the app the same way the double-Back shortcut does, after the tab set
  and the current draft are flushed.

### T-0039 (multi-draft recovery and session restore)
- The app now reopens the tabs you left open, in the same order and with the same
  active tab, after Android kills the process. The active tab's content and caret are
  restored immediately; other tabs load when you first switch to them, so a large
  number of open files does not slow down startup.
- Unsaved text is protected per tab: every tab has its own draft, keyed by its stable
  tab id, so opening the same file twice or leaving several named-but-unsaved tabs no
  longer overwrites another tab's draft. Drafts written by older internal versions are
  ignored; there is no migration.
- A tab whose file was deleted, moved or lost its permission still comes back with the
  unsaved text (read-only when there is no file) and the saved tabs around it are not
  affected. Corrupt drafts or a corrupt tab snapshot fall back to the previous
  single-document recovery instead of blocking startup.
- Fixed a startup crash where the restored tab replaced the session while the editor
  was already bound to the old one, so the next layout called a closed session.

### T-0038 (tab strip UI)
- The editor now shows a tab strip under the app bar: every open document is a tab
  with its name, a dirty dot while it has unsaved edits and an always-visible close
  button. Tabs scroll sideways when they do not fit (names are elided, never hidden
  behind an overflow menu), the active tab is tinted and marked with an indicator,
  and a trailing `+` opens a new empty `untitled.txt` tab.
- Switching tabs commits the IME composition of the tab being left, keeps the text
  and undo history of both documents, and restores each tab's scroll position
  (clamped to the new content). The keyboard is not popped up by a switch.
- Closing a tab with unsaved changes asks Save / Discard / Cancel: Save writes the
  file (or asks for a location when the tab is untitled or read-only) and closes the
  tab only after a successful write, Discard deletes the draft and the edits, Cancel
  keeps everything. Closing the last tab leaves a fresh empty one.
- When the open documents total more than 200 MiB a one-time hint appears with
  "Continue" and "Manage tabs"; the sheet lists every tab with its size and lets you
  switch to or close it. The hint resets below 180 MiB and never blocks editing.

### T-0037 (multi-document session layer)
- Opening a file while another document is active no longer replaces the current
  text: the new file gets its own tab (the original blank tab is still reused) and
  the previous document stays open behind it. The tab strip and the close-tab
  dialog arrive in T-0038, so until then the background tab is not reachable from
  the UI and **no edits are discarded** by opening another file.
- Each tab keeps its own Rust session, undo history, caret, selection and draft;
  switching tabs is a view rebind, not a re-read/re-decode of the text. Only the
  active tab is highlighted; switching cancels the old parse and releases its
  incremental tree (span cache kept for documents up to 1 MiB).
- Undo history now has a global 128 MiB budget shared by all tabs. When it is
  exceeded, the least recently edited background tabs are trimmed first; tabs that
  are composing IME text or saving are never trimmed. The per-document 64 MiB limit
  still applies.
- The total decoded size of all tabs is monitored with a 200 MiB soft hint that
  resets below 180 MiB; it never blocks opening a file. The user-facing prompt is
  part of T-0038.
- `EditorSession` gains additive `history_bytes`, `trim_history_to`,
  `cancel_highlight` and `release_highlight` bindings, and the syntax engine is now
  built once per process and shared by every tab.

### Added
- Android app skeleton (Kotlin + Jetpack Compose, minSdk 24, arm64-v8a only).
- Rust core workspace under `core/` with `rcode-ffi` UniFFI export crate.
- `ping()` exported from Rust and shown on the start screen.
- `scripts/build-core.sh` builds `librcode_ffi.so` via cargo-ndk and regenerates Kotlin bindings.
- Gradle task `:app:buildCore` runs the script before `preBuild`.
- Criterion baseline benchmark for `ping()`.
- `tracing` integration (logcat tag `rcode-core` on Android).
- GitHub Actions workflow: Rust fmt/clippy/test, ktlint, unit tests, assembleDebug.

### T-0022 (draft autosave)
- Unsaved text is now copied to an app-private draft so a crash, a background kill or
  a system process kill no longer loses it (G4). Drafts live in `filesDir/drafts/`,
  one per document, named by the SHA-256 of the document key so URIs and non-ASCII
  names never reach the filesystem. The payload is exactly the bytes
  `EditorSession.encode(format)` would save, so BOM and CRLF are preserved when
  T-0023 restores it; the header also stores the path, display name, document
  version and write time.
- A draft is written 1.5 s after the last edit, at least every 15 s while typing
  continues, and immediately when the app goes to the background (`onStop`).
  Encoding runs on the default dispatcher and file I/O on the IO dispatcher; a
  failed encode or write only logs to logcat (`rcode-open`), leaves `dirty` and the
  previous draft untouched, and retries once.
- Writes go to a temporary file in the same directory, are flushed and synced, then
  renamed over the previous draft. A failed or killed write therefore keeps the
  previous draft readable (A9). Drafts untouched for seven days and leftover
  temporary files older than one hour are deleted asynchronously at startup.
- Saving deletes the draft of the saved document (including the `untitled` draft on
  a save-as); confirming "discard and open" deletes the old document's draft only
  after the new file really opened. Draft I/O is paused while an open or save
  transaction runs.
- Pressing Back once now shows "Press back again to exit" for two seconds; a second
  Back within that window exits.

### T-0023 (draft recovery)
- Startup now restores the draft written by T-0022: the newest draft (by write time)
  is read, decoded in Rust and shown as the current document in a dirty state, so a
  process kill no longer loses text even after a cold start (G4, A8). No recovery
  dialog: the editor simply opens with the recovered text, the title shows the dirty
  marker and a one-shot "Restored the unsaved draft" snackbar explains why. Older
  drafts stay on disk for M2's multi-document recovery.
- A restored file draft is adopted through SAF without reading the file again, so a
  file changed while the app was dead is never mistaken for the user's text. When the
  URI grant is gone the text comes back read-only and saving asks for a new location;
  the same applies to a restored `untitled.txt`, which saves through "Save as".
- Restoring never counts as saving: the draft is kept until the user saves (which
  deletes it) or discards the text. Expired drafts and leftover temporary files are
  deleted before the candidates are listed, and draft autosave is paused while the
  recovery reads so it can never overwrite the draft being restored.
- A draft that cannot be read or decoded is deleted and reported once ("The draft is
  damaged and could not be restored."), so it does not block or repeat on every start;
  the normal empty `untitled.txt` stays. If the user already typed or opened a file
  while the recovery was running, the recovery is abandoned and the draft is kept.
- The header shows "Restoring draft…" while the recovery reads and decodes, without
  blocking the editor; the result snackbar is one-shot and does not reappear after a
  rotation. English and Simplified Chinese strings are included.

### Fixed
- Taking a screenshot no longer pops up the soft keyboard. SystemUI's screenshot
  preview takes window focus for a moment and gives it back, and the editor asked the
  IME to open on every window focus gain, so the keyboard appeared over the screen the
  user had just closed it on. The keyboard now comes back only when it was open as the
  window lost focus (`ImeVisibility`), which keeps returning from an app switch or the
  notification shade behaving as before.
- Line numbers stay in the gutter while the text scrolls horizontally. With the
  line-number gutter on and soft wrap off, the numbers were painted inside the scroll
  translation, so a left swipe dragged them out of the view and scrolled-in text was
  drawn on top of them. They are now painted in screen coordinates after the content,
  the content is clipped at the text area's left edge, and a selection handle pinned to
  that edge is clamped against the gutter instead of half inside it.
- The floating selection menu no longer closes on a touch that cannot change the
  selection: pressing the title bar, a bottom-bar button that neither edits nor moves
  the caret, or the IME area keeps the menu (and its selection) on screen. The menu was
  a watch-outside-touch popup, so the platform delivered `ACTION_OUTSIDE` for every
  touch elsewhere on the display; the editor is now the only owner of the dismissal
  (tap, drag or scroll in the text, an edit, a selection change, focus loss).
- The floating selection menu no longer covers the selection handles when it flips
  below the selection: below placement now clears the space the teardrops hang in.
- Selection/caret handles at the left or right edge of the viewport can be grabbed and
  dragged again: the touch target follows the drawn (viewport-clamped) teardrop and a
  visible handle wins over the scrollbar's edge touch strip.
- The floating selection menu no longer chases the text while scrolling: a drag or
  fling hides it, and it reopens once the content stops moving (finger lifted with no
  fling, or the fling settled) instead of being repositioned on every frame.

### T-0021 (editor view settings)
- The top-bar `Edit` button now opens a menu with two session-only view settings:
  line numbers, and a font-size stepper (`A−`, the current size in its own size,
  `A+`; 8–32 sp in 1 sp steps, default 14, the matching button disabled at the
  bounds). Both apply immediately, never touch the document (no version, undo or
  dirty change), and are kept across rotation in the view model; nothing is written
  to disk, so a process restart returns to 14 sp with line numbers off.
- Changing the font size rebuilds the line geometry and keeps the first visible line
  as the scroll anchor, then reveals the caret with the smallest scroll; the caret's
  byte offset is untouched. Click, drag, selection handles, the IME composing
  underline, the horizontal scroll range and the scrollbars all use the new metrics.
- Line numbers are drawn in a fixed gutter on the left: right aligned, one point
  smaller than the text, only for the visible rows, and painted from strings that are
  generated outside the draw path. The gutter does not follow the horizontal scroll,
  never takes part in text hit testing (a tap or long press there changes nothing),
  and only changes width when the line count gains a digit (9→10, 99→100). Turning it
  off restores the previous layout and scroll range.

### T-0034 (soft wrap)
- The `Edit` menu has a **Soft wrap** checkbox, off by default (Q7). Turning it on
  wraps long lines to the text area, so there is no horizontal scrolling: `scrollX`
  is pinned to 0 and the horizontal scrollbar is hidden (Q-T34-4). Turning it off
  restores the previous unwrapped layout and scroll range exactly.
- Wrapping follows display columns, not characters: a tab is four columns, East Asian
  wide characters take two, combining marks and format characters take none, and a
  break retracts to the nearest whitespace or punctuation within eight code points
  before falling back to a hard break (ADR-0003 §2). Grapheme clusters are never
  split.
- Rust keeps a document-wide visual row index (`rcode-buffer::VisualIndex`), updated
  incrementally after every edit, undo and redo. Total height, the scrollbar, "scroll
  to the last row" and `line_at_visual_row` therefore never need a full-document scan;
  very long lines get a checkpoint every 64 rows so drawing a deep row does not scan
  the line from its start.
- Hit testing, the caret, the IME composing underline, the selection highlight, the
  handles, drag auto-scroll and the scrollbar all work in visual rows. Up/down arrows
  and the bottom-bar arrows move one visual row and keep the caret x (Q-T34-3);
  `HOME`/`END` stay per logical line. Line numbers are drawn only on the first row of
  a logical line; continuation rows are blank (Q-T34-5).
- A width, font size or gutter change recomputes the columns per row and rebuilds the
  index off the UI thread, keeping the checkbox disabled until it is installed
  (Q-T34-6); typing is never blocked and the old index stays valid in the meantime.

### T-0030 (mouse input)
- A USB / Bluetooth / DeX / Chromebook mouse now works in the editor. The left button
  places the caret and drags a selection anchored at the pressed character; holding a
  physical `Shift` extends from the current selection end instead, and a drag past the
  top or bottom edge keeps extending while the viewport auto-scrolls.
- The right button opens the floating Copy/Cut/Paste menu just above the pointer,
  centred on it, flipping below only when there is no room above. Clicking inside an
  existing selection keeps it, any other point moves the caret there first; with
  nothing selected the menu still opens with Copy/Cut disabled. A right click never
  focuses the editor or pops up the keyboard.
- The wheel scrolls the viewport three lines per notch in the direction the wheel is
  turned, `Shift`+wheel scrolls right one 48 dp step per notch, and a trackpad's
  horizontal axis works the same way; fractional axis values from high-resolution
  wheels are accumulated. Wheel scrolling never moves the caret, never edits and never
  starts a fling.
- Touch input is unchanged: mouse events are dispatched before the touch gesture
  chain, so a right click and a wheel turn cannot be mistaken for a tap or a drag.

### T-0033 (hardware keys and bottom-bar arrows)
- A physical `TAB`, arrow or bracket key (`[` `]` `{` `}`) now lights the matching
  bottom-bar button while the key is held and for 150 ms after it is released, so
  the bar shows which button the keyboard is standing in for. Keys without a button
  (letters, `Enter`, backspace, `HOME`/`END`, shortcuts) light nothing.
- Holding one of the four bottom-bar arrows moves the caret continuously: after
  400 ms it repeats every 60 ms until the finger is lifted or slides off the button.
  A tap still moves exactly one step, and the release after a repeat does not add
  one more (Q-T33-5).

### T-0032 (bottom bar press feedback)
- Every bottom-bar button now keeps its blue press tint visible for 150 ms after the
  last release (Q-T32-4): a quick tap no longer flashes by unseen, a long press ends
  with the same flash, and a rapid second tap restarts the window. The click still
  runs at release with no added delay. Ctrl / Shift keep their separate on/off
  highlight.

### T-0029 (hardware keyboard)
- A physical (Bluetooth/USB/DeX) keyboard can now type: letters, digits, symbols,
  space and `TAB` (four spaces) insert through the same IME handler as the soft
  keyboard, so composing ranges and undo grouping stay identical. Auto-repeat works
  for text and movement.
- Shortcuts: `Ctrl+S` save, `Ctrl+Z` undo, `Ctrl+Shift+Z` / `Ctrl+Y` redo,
  `Ctrl+C` / `Ctrl+X` / `Ctrl+V`, `Ctrl+A`, `HOME` / `END` (line start / line end),
  `Shift+HOME` / `Shift+END`, `Shift+arrows` select, and `Ctrl+HOME` / `Ctrl+END`
  for the document edges. `Shift+arrows` selection was left over from T-0031.
- Physical Ctrl/Shift light up the bottom-bar CTRL / SHFT buttons while held without
  changing the touch toggles; releasing a key restores the touch state.
- Unrelated keys (volume, Back, Alt/Meta combinations) are no longer consumed.
- Fixed: letters, digits and symbols from a Bluetooth keyboard were dropped when the
  active IME consumed the keys first and forwarded them through
  `InputConnection.sendKeyEvent`; that path now uses the same dispatcher as
  `onKeyDown`, so only Enter/Delete/arrows worked before.
- Added `EditorSession.line_edge_offset` / `byte_length` to the Rust FFI: `HOME`,
  `END`, `Ctrl+END` and `Ctrl+A` no longer need the line/document text in Kotlin, so
  a 10 MB single-line file is not copied across the bridge on every key press.

### T-0028 (bottom action bar)
- Bottom bar buttons now act: Tab inserts four spaces, the arrows move the caret
  (collapsing a selection first), and `{ } [ ]` insert that character at the caret or
  replace the selection, each as one undoable edit. Undo / Redo run one history step
  and are disabled when the session has nothing to undo or redo.
- CTRL and SHFT are toggles tinted with a brighter blue (`#1E88E5`; the theme
  primary read too dark on the bar). Tapping Ctrl again, any other bottom-bar
  button, or typing in the editor releases Ctrl; Shift stays on until it is tapped
  again or another bottom-bar button is pressed. While Shift is on, a tap
  in the editor selects from the careted anchor to the tap, in either direction and
  across lines, with the usual highlight and teardrops.
- The Save button shows a warm amber dot beside the icon's top-right corner while
  the document has unsaved changes (drawn outside the icon, so it does not cover it),
  and the title shows the same dot before the file name instead of the former `* `
  prefix. Save is disabled while a save runs and for read-only documents;
  Search and More do nothing yet (their panels arrive in M2).
- Every bottom-bar button turns the same blue while pressed and the default press
  ripple is gone; a press is now expressed only by the tint.
- All bottom-bar labels and content descriptions moved to `strings.xml` (English and
  Simplified Chinese) and the buttons carry stable test tags.

### M1.0 (minimal editor)
- App starts directly in an `untitled.txt` editing session; the M0 version screen is replaced by a toolbar that keeps showing the core version.
- Rust `EditorSession` (temporary `String` buffer): insert, delete, replace range, move caret, viewport queries, UTF-16 context for the IME. Offsets are UTF-8 bytes.
- Custom `EditorView` draws only the visible lines on a Canvas, with caret and composing-text underline; line layout is cached per document version.
- `InputConnection` support for English/CJK IME input: `commitText`, `setComposingText`, `finishComposingText`, `deleteSurroundingText` (UTF-16 and code point variants), Enter/Delete/arrow key events.
- Composing span state machine (`EditorInputHandler`) with JVM unit tests; session survives activity rotation via the ViewModel.
- Instrumented tests for the cold-start screen (A0) and FFI editing session.

### T-0007 (rope text buffer)
- Added `rcode-buffer`, a rope-backed text buffer (`ropey`). Byte/char/line/UTF-16
  offset conversions and line lookups are `O(log n)` instead of full-document scans.
  Public API is documented with units; 1000-case property tests compare it against a
  `String` reference model.
- Changed `EditorSession` (Rust) to store text in `rcode-buffer::TextBuffer`. The
  UniFFI surface is unchanged, so Kotlin needed no code changes.
- Changed: no-op edits (`insert_text("")`, `replace_range(a, a, "")`, empty
  `delete_range`) no longer increment the document version.
- Added Criterion benchmarks for the buffer on a synthetic 10 MB document.

### T-0009 (text codec)
- Added `rcode-fs` with the `codec` module: `decode` turns a file's bytes into the
  buffer text plus a `DocumentFormat` (whether the file had a UTF-8 BOM and which
  line ending it uses), and `encode`/`encode_into` write it back. `decode` strips
  one leading BOM, rewrites `\r\n` as `\n`, and rejects UTF-16/UTF-32 BOMs and files
  containing a `NUL` byte as `UnsupportedEncoding` while reporting other invalid
  UTF-8 as `NotUtf8 { offset }` (offset counted in the original bytes, BOM included).
- Changed: files whose line breaks are all `\n` or all `\r\n` round-trip byte for
  byte, BOM included (A6). A file with **mixed** line endings is no longer preserved
  per line: `decode` records the dominant form (most frequent; ties go to the first
  break; LF when there is none) and saving writes that form for every line, so such
  a file's bytes change on save (Q-T9-2). New lines in an edited file use the same
  form. `DocumentFormat::new_file()` is UTF-8 without BOM and with LF (Q-T9-5).
- Fixed: two stale assertions in `rcode-ffi`'s `EditorSession` tests referred to
  error variants that the previous commit removed/renamed (`InvalidOffset`,
  `InvalidRange` for an out-of-bounds range), which had left `cargo test` red.

### T-0010 (atomic save)
- Added `EditorSession::encode(format)` and the FFI records `DocumentFormat`
  (`bom`, `line_ending`), `LineEnding` and `EncodedDocument { version, bytes }`.
  Encoding runs in Rust through `rcode-fs::codec::encode_into`; the text snapshot
  and the version are taken under one lock, and the method does not change text,
  caret or version. Twelve codec fixtures round-trip through
  `decode -> insert_text -> encode` byte for byte (A6, Rust side).
- Added `platform/document`: `SavableDocument`, `ContentResolverDocument`,
  `AtomicDocumentSaver` and `SaveResult`/`SaveStage`. Saving writes the new bytes
  to `cacheDir/save/new-*.tmp`, copies the original to `old-*.tmp`, overwrites the
  document with `"wt"`, reads it back and compares it byte for byte; any catchable
  failure restores the backup. Transactions are serialized per saver (`Mutex`) and
  run under `NonCancellable`, so cancelling the coroutine cannot stop a rollback.
- Guarantee boundary (Q-T10-1, Q-T10-2): **failure atomicity only**. After a
  catchable I/O or verification failure the document still has its pre-save bytes
  (A7); a failed restore reports `originalPreserved = false` and keeps the backup.
  If the process is killed between truncating the document and finishing the
  rollback, the file can be incomplete. No save reports success in that case, and
  the draft mechanism (T-0022/T-0023, G4) remains the recovery path. Disk-level
  crash recovery is left to an M2 evaluation.
- Added JVM tests for the success path, four injected failure points, a failed
  restore, empty bytes, concurrent saves and cancellation, plus instrumented tests
  for FFI encoding and A7 through `ContentResolverDocument`.
- Fixed: an unused `kotlin.math.roundToInt` import in `EditorView` that had left
  `ktlintCheck` red (pre-existing on `main`, not introduced by this task).

### Added
- Added bottom action bar ui.

### T-0008 (undo/redo grouping)
- Added `rcode-buffer::history`: `History` and `UndoGroup`. Undo/redo replays one
  group as a single rope replacement; a failed replay leaves the text and both
  stacks unchanged. Consecutive inserts/deletes merge within a 500 ms window when
  the caret did not jump and no newline is involved; a merged group is capped at
  64 KiB, while one paste may exceed it. Replacing a range is always its own step.
  The total text bytes of undo + redo are capped at 64 MiB by truncating the oldest
  groups, always keeping the newest one (Q9, Q15).
- Added IME composition boundaries: `begin_composition` / `end_composition` group
  an entire pinyin sequence (including the final CJK commit) into one undo step;
  a cancelled composition leaves no step.
- Added `EditorSession` exports `undo`, `redo`, `can_undo`, `can_redo`,
  `clear_history`, `begin_composition` and `end_composition`. Undo restores the
  caret recorded before the group (Q-T8-3); redo puts it just past the redone text.
  `undo`/`redo` return `None` when there is nothing to do and do not change the
  version.
- Added A5 property tests (`prop_undo`, 1000 cases), a history grouping property
  test (`prop_history`) and Criterion benchmarks for recording, single-character
  undo/redo and undoing a 64 KiB group on a 10 MB document.
- Changed `EditorInputHandler` to open a composition on `setComposingText` and to
  end it after `commitText` / `deleteSurroundingText` (rather than before): ending
  first split a committed pinyin word into two undo steps. Arrow keys and taps now
  end an active composition. `FakeEditorSession` mirrors the new API for JVM tests.
- Added Kotlin/FFI instrumented tests for undo/redo, composition grouping and
  `clearHistory`; JVM tests cover the pinyin sequence, cancelled composition and
  normal undo/redo. UI wiring of the Undo/Redo buttons remains out of scope
  (Q-T8-4, T-0028).

### T-0011 (edit-session FFI: open, format, batch viewport)
- Added `EditorSession::open(bytes)` (Rust) and the FFI record `OpenedDocument
  { version, line_count, format, cursor }`: the session decodes the file in Rust
  through `rcode-fs::codec::decode`, replaces the whole text, clears undo/redo,
  resets the caret to offset 0 and stores the detected format. Decoding happens
  before the session lock is taken, so a rejected file leaves text, format, caret,
  version and history untouched. Opening increments the version exactly once even
  when the bytes equal the current text, and is never an undoable step.
- Added `EditorSession::format()` and `EditorError::{NotUtf8, UnsupportedEncoding}`
  with `UnsupportedEncodingKind` (UTF-16/UTF-32 BOMs and `Binary { nul_offset }`),
  an FFI mirror of the codec's detection. On the bridge these map to the sealed
  `DocumentOpenException` (`NotUtf8(offset)`, `UnsupportedEncoding(kind)`).
- Added `TextBuffer::reset(&str)` (buffer): whole-document replacement with a
  single version bump, no `Edit` and no history bookkeeping.
- Added Criterion benchmark `rcode-ffi/open` for `open` on 10 MB mixed-script and
  10 MB ASCII documents, plus `viewport(0, 100)` after opening (V10).
- Formalized `viewport(first_line, max_lines)` as the only bulk line API: one
  call per screen, `first_line` clamped, `max_lines` clamped to `1..=10000`,
  `start_byte` in UTF-8 bytes, line text without its terminator, and `version` /
  lines / cursor from one locked snapshot.
- Added Kotlin `OpenedDocumentState`, `DocumentOpenException`,
  `UnsupportedEncodingKind`, and `open` / `format` on `EditorSessionApi` (real
  bridge and JVM fake). Added instrumented tests for BOM+CRLF opening, the
  open → insert → undo → viewport flow, history reset, rejected encodings keeping
  the document intact, and repeated opening.

### T-0012 (SAF open: URI → Rust decode → editor state)
- Added `platform/document/DocumentIo`: `DocumentKey` (SAF URI as a string, so
  `state` and JVM tests never depend on `android.net.Uri`), `ReadDocument`,
  `DocumentReadException` (`NotFound`, `PermissionDenied`, `TooLarge`, `Io`) and the
  production `ContentResolverDocumentIo`. It reads the whole document into one
  `ByteArray` with a hard 64 MiB cap (Q-T12-3, stops reading instead of loading),
  takes the picker's persisted read/write grant (read-only providers and `file://`
  URIs still open with `canWrite = false`), resolves the display name from
  `OpenableColumns.DISPLAY_NAME` with a `lastPathSegment` fallback, and hands the
  same URI to T-0013 as a `ContentResolverDocument`.
- Added the open flow to `MainViewModel`: `openDocument` reads on the I/O
  dispatcher and calls `EditorSession.open` on the work dispatcher, asks before
  opening files above 10 MiB (Q6), asks before discarding unsaved edits
  (`session.version() != lastLoadedVersion`, Q-T12-4), maps every failure to an
  `OpenFailure` without touching the current document, serializes overlapping
  requests, releases the replaced document's grant (Q-T12-5) and logs
  `read`/`decode` timings plus stack traces for unexpected errors. `currentDocument`
  exposes the `SavableDocument` T-0013 will save into.
- Added the SAF entry point and document UI: `ACTION_OPEN_DOCUMENT` with read+write
  grant flags (Q-T12-2, no MIME filter per Q-T12-1), the file name as the title with
  a `*` while dirty and a read-only marker, an "opening…" indicator, a large-file
  dialog, a discard-changes dialog and a snackbar for failures. New strings are in
  `values/strings.xml` and `values-zh-rCN/strings.xml`.
- Added `EditorView.onDocumentOpened()` / `showDocument(documentId)`: resets the
  viewport to the first line and calls `InputMethodManager.restartInput` because the
  composing range and surrounding text are stale after `open` (Q-T12-6). The view
  now reports version changes back to the view model, which is how `*` appears.
- Added JVM tests for every open-flow branch (success, read-only, large-file
  confirm/cancel, each read and decode failure, unexpected failure logging, dirty
  confirmation, re-entrancy, cancellation, grant release) and instrumented tests for
  `ContentResolverDocumentIo` (whole-document read, display-name fallback, size cap,
  not-found, no-op release, BOM+CRLF round trip through the session) and for the
  viewport reset after opening.
- Changed: the header subtitle under the file name now shows where the document
  lives instead of staying empty — the real path for `file://`, `<volume root>/...`
  for the external-storage provider (`/storage/emulated/0/...`, `/storage/<id>/...`),
  and the decoded URI for other providers. Long paths are front-ellipsized
  (`TextOverflow.StartEllipsis`) so the end of the path stays visible; a read-only
  document shows `<read-only marker> · <path>` and the marker keeps its own text
  node, so the ellipsis can never swallow it.

### T-0013 (save flow in the UI: encode → atomic write → feedback)
- Added `platform/document/DocumentSaver` (the save transaction the UI drives;
  `AtomicDocumentSaver` now implements it) and `DocumentIo.adopt(WritableDocument)`
  for `ACTION_CREATE_DOCUMENT` results: the persisted grant is taken without reading
  the created document, and providers that refuse it still yield a handle with
  `canWrite = false` instead of an exception.
- Added the save state machine to `MainViewModel`: `saveDocument()` encodes with
  `session.format()` on the work dispatcher and writes through `DocumentSaver`, then
  sets `lastSavedVersion = encoded.version` and recomputes `dirty`. `dirty` now
  compares against the last **saved** version (renamed from `lastLoadedVersion`), so
  edits made while a save is running leave the document dirty (version drift,
  Q-T13-5) instead of being silently reported as saved. Untitled and read-only
  documents go through `saveAs()`; a successful save-as switches the current URI to
  the new document, keeps `documentId` (the editor must not reset its viewport) and
  releases the old grant (Q-T13-2/3/4). Opening and repeated saves are ignored while
  a save is pending or running, so a save transaction can never lose its URI grant
  midway (Q-T13-7).
- Added `SaveRequest`/`SaveAsReason`/`SaveFailure`/`SaveOutcome` to `state`. Failures
  are mapped from `SaveStage` to stage-level text (`WRITE_TEMP`/`READ_ORIGINAL`:
  original untouched; `WRITE_ORIGINAL`/`VERIFY`: original restored); a failed restore
  surfaces the kept backup path in a dialog (V5) and unexpected exceptions are logged
  and reported as `Internal`, never swallowed.
- Added the save entries: the menu "保存"/"另存为" items, the bottom toolbar `Save`
  button and the hardware `Ctrl+S` shortcut (`EditorView.onKeyDown`), a
  `CreateDocument` picker launched once per request (rotation-safe), a "saving…"
  subtitle, success/failure snackbars and the backup-path dialog. All new strings
  are in `values/strings.xml` and `values-zh-rCN/strings.xml`.
- Added JVM tests for the save state machine (success, version drift, every
  `SaveStage`, lost backup, unknown exceptions, untitled/read-only save-as, menu
  save-as, ignored repeats and opens, cancelled picker, failing adopt, one-shot
  outcome) and instrumented tests for A6 through the production chain
  (`DocumentIo.open` → `EditorSession.open` → `encode` → `AtomicDocumentSaver`) plus
  A7 through the view model and `adopt` on a device.

### T-0014 (canvas line rendering: layout cache, prefetch, first-frame measurement)
- Added `editor/EditorLineLayout.kt`: `LaidOutLine`, `LineLayoutBuilder`, `LineMeasurer`
  (`PaintLineMeasurer` in production) and `EditorLineLayoutCache`. Layout is pure math
  with an injected measurer, so Tab expansion, CJK, surrogate pairs and the long-line
  window are covered by JVM tests without an Android framework. Tabs expand to four
  spaces (Q-T14-3); every UTF-16 boundary gets an x offset, so the caret and composing
  underline are lookups instead of `measureText` calls from the line start.
- Added the layout cache keyed by `(documentId, version, lineIndex, fontConfig)` with
  `max(3 × visible rows, 256)` least-recently-used entries (Q-T14-1). `showDocument`
  clears it when the document id changes; a **width** change rebuilds it because the
  measured x window changed, while a **height**-only change (the IME opening or
  closing via `adjustResize`) keeps every entry and only recomputes the row count and
  the capacity, which never shrinks. Saving (T-0013) does not touch it either: the
  version and the document id stay the same, so no relayout happens.
- Changed `EditorView.refreshViewport()` to fetch one viewport call covering the
  visible rows plus one screen above and below (Q-T14-2, capped at 10000 lines) and to
  lay out only those rows; `onDraw` walks the visible rows out of the cached
  `LaidOutLine`s, performs no FFI calls and allocates nothing.
- Added long-line protection (Q-T14-5): layout stops once the measured width passes
  the visible window, so a 1 MB single line costs the same as a 100 KB one; the rest of
  the line is not measured or drawn, which is the structure T-0015's horizontal scroll
  reuses.
- Added JVM tests for the layout math (Tab, wide characters, surrogate pairs, empty
  lines, truncation, window-bounded measurement) and the cache (hit, version/document/
  font invalidation, LRU eviction, capacity), plus instrumented tests that measure the
  10 MB `open` / first layout / first draw first-frame timings (A1 first data point),
  draw through 200 adjacent viewports while asserting `onDraw` calls no session method,
  and check that opening another document drops the cached layouts.
- Changed: the previous "one extra line" prefetch and the `RenderedLine` wrapper are
  gone; prefetch screens are laid out but never painted.

### T-0015 (touch cursor and scrolling)
- Added pixel-based `scrollX` / `scrollY` to `EditorView`: one-finger drags move the
  viewport with the finger, flings decelerate through an `OverScroller` and stop at
  the document bounds, and touching the screen interrupts a fling. `onDraw` translates
  the canvas instead of recomputing a row origin, and `firstVisibleLine` is now derived
  from `scrollY`.
- Added tap-to-caret: a single tap moves the caret to the nearest character boundary
  on the tapped line, including CJK, emoji (never inside a surrogate pair), tabs, the
  right-hand blank area (line end), the left padding (line start) and the blank area
  below the last line (document end). The position is requested through Rust
  `moveCursor`, so the returned byte offset stays authoritative, and
  `InputMethodManager.updateSelection` is called so the IME sees the new caret.
- Added a horizontal layout window that grows with the scroll offset in 512 px buckets
  (capped at 100 000 px): dragging right reveals the rest of a long line, and the line
  layout cache is dropped when the window bucket changes, so no stale truncated
  geometry is reused. The horizontal scroll range comes from the widest measured line
  and never shrinks while the document version, font and view width stay the same.
- Changed the caret-follow rule: edits, arrow keys and size changes scroll the caret
  into view with the smallest movement; manual scrolling no longer snaps the viewport
  back to the caret. Scrolling inside the loaded three-screen window calls no FFI.
- Added JVM tests for the viewport arithmetic (`EditorScrollGeometryTest`), the tap
  geometry (`LaidOutLineHitTest`, `EditorHitTestTest`) and instrumented tests for tap
  placement, drag-without-caret-move, bound clamping, horizontal scroll and the
  "no session call while scrolling inside the window" rule.
- Changed the "more" menu: opening it now clears editor focus, hides the soft
  keyboard, and waits until the keyboard has actually gone before the dropdown opens.
  The popup is measured against the `adjustResize` window, so creating it while the IME
  was still up kept the reduced height and clipped the last items (设置/帮助/退出); the
  open is now deferred until the IME is gone, with a 400 ms timeout so the button can
  never feel dead if the IME never hides.
- Fixed: a drag no longer focuses the editor or opens the soft keyboard. Focus and
  `showSoftInput` now wait for the tap callback, so starting a scroll with the keyboard
  hidden no longer pops it up; a tap still focuses the editor and shows the keyboard.
- Fixed: moving the caret to the end of a long previous line (Left from a line start)
  jumped the horizontal offset without re-laying out the loaded lines, so only the
  truncated prefix of that line was painted. Clamping now always re-checks the layout
  window, and the line is re-measured for the new window.
- Changed: vertical scrolling may continue past the last line by half the view height,
  leaving blank space below the text; a document that fits is still not scrollable.
- Added: draggable vertical and horizontal scrollbars. The 4 dp bar is drawn at the
  content edge whenever that axis overflows, the touch target is 24 dp, touching the
  track centers the thumb there, and dragging the bar never moves the caret.
- Fixed: a drag that started right after a tap could not scroll. `SimpleOnGestureListener`
  also implements `OnDoubleTapListener`, so the quick second touch was consumed as a
  double tap and ACTION_MOVE went to `onDoubleTapEvent` instead of `onScroll`. The
  double-tap listener is now cleared (T-0016 can install its own for word selection).
- Fixed the issue of the title wrapping.

### T-0031 (selection UI)
- Added selection to the editor UI: long-pressing a word selects it (letters, digits,
  `_`, `$`, CJK runs and punctuation runs; whitespace only places the caret), and
  moving the finger after the long press extends or shrinks the selection without
  scrolling. Double-tapping a word selects it the same way (detected from completed
  taps so tap-then-drag still scrolls). A single tap clears the selection, and
  scrolling keeps the existing T-0015 behaviour.
- Added a teardrop caret handle under the caret and two mirrored teardrop handles at
  the selection ends, drawn with the theme `primary` colour. Dragging a handle moves
  the caret or the corresponding selection endpoint (crossing the other end is
  allowed) and auto-scrolls when the finger reaches a view edge. Handles have a
 32 dp touch target; the drawn shape is 12 dp.
- Added the text selection highlight (theme `primary` at 28% opacity) under the text,
  spanning lines and tabs correctly, and clipped to the drawn rows.
- Added a floating Copy / Cut / Paste menu above (or below, when there is no room
  above) a non-empty selection. Copy leaves the text untouched; Cut deletes the
  selection in one undo step; Paste replaces the selection (or inserts at the caret)
  with plain clipboard text. URI/Intent clips are ignored with a message, a selection
  larger than 1 MiB is copied only in part with a message, and Paste is disabled when
  the clipboard has no plain text.
- Added selection awareness to the IME path: `getSelectedText` returns the selected
  text, `setSelection` maps UTF-16 offsets to Rust byte offsets, typing and composing
  replace the selection in one edit, Backspace/Delete remove it, and Left/Right/Up/Down
  collapse it before moving. `updateSelection` now reports the real start/end.
- Selection changes do not change the document version or drop the line layout cache;
  dragging a handle calls `setSelection` at most once per frame and only requests a new
  `viewport` when an endpoint leaves the loaded three-screen window.
- Added an in-app crash report viewer: an uncaught exception is written to
  `Android/data/<package>/files/crashes/` (every build type) and the next launch shows
  it in a dialog with Copy and Save as, so a crash can be collected on devices where
  `adb logcat` is not available (for example Android 7 without wireless debugging).

### T-0020 (syntax highlighting in the editor)
- Opening a Kotlin, Rust, Python, JSON or Markdown file now paints syntax colours.
  The language is chosen from the file name's extension; unknown extensions, untitled
  documents and files without an extension stay plain text. Colours never change the
  font weight or style in M1, and the palette lives entirely in `ui/theme`.
- Highlighting runs on a background worker, one parse at a time, debounced 120 ms after
  the last edit and at most every 500 ms while typing continues. The first frame is
  painted immediately without waiting for the parse, and the colours appear when the
  pass finishes; opening, typing, undo/redo and saving never wait for it.
- Only the loaded three-screen window is fetched with the text, in the same
  `viewport` call, so text and colours always belong to the same document version.
  Scrolling inside that window does not parse or transfer spans again.
- Highlight failures (missing grammar, a query error, an invalid edit) degrade to plain
  text with a log line and a bounded retry; the document stays editable and nothing is
  shown to the user.
- Colours stay on screen while typing: after an edit the spans of unaffected tokens are
  shifted with the text and only the edited token waits for the next background pass,
  so the document no longer flashes to plain text on every keystroke.
