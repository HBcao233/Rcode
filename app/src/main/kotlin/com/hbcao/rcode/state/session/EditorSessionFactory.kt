package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.EditorSessionApi

/**
 * Creates the Rust editing session of one new tab (ADR-0005 §1).
 *
 * Production passes `EditorSessionFactory { UniffiEditorSession() }`; JVM tests pass a
 * factory that returns a [com.hbcao.rcode.editor.FakeEditorSession]. The factory is
 * only used for *new* sessions, never to replace a live one by itself.
 */
fun interface EditorSessionFactory {
    /** Creates an empty untitled session; `O(1)` and safe on the UI thread. */
    fun create(): EditorSessionApi
}
