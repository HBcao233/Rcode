package com.hbcao.rcode.state

import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.state.session.EditorSessionFactory

/**
 * Factory for JVM tests that already hold the initial session.
 *
 * The factory always returns the injected session. The host creates the first tab and
 * the "new" session used to reuse the pristine untitled tab, and the M1 tests keep
 * driving that single fake; multi-tab isolation tests build a factory that returns a
 * fresh fake per call instead.
 */
fun testSessionFactory(initial: EditorSessionApi): EditorSessionFactory = EditorSessionFactory { initial }
