package com.hbcao.rcode

import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.state.session.EditorSessionFactory

/**
 * Factory for instrumented tests that hold the initial session.
 *
 * The first two calls return [initial]: the first tab, and the "new" session used to
 * reuse the pristine untitled tab, are the same object so the test can drive it after
 * an open. Later tabs get a fresh `UniffiEditorSession` (the host creates no more than
 * one per test).
 */
fun instrumentedSessionFactory(initial: EditorSessionApi): EditorSessionFactory {
    var calls = 0
    return EditorSessionFactory {
        calls += 1
        if (calls <= 2) initial else UniffiEditorSession()
    }
}
