package com.hbcao.rcode.platform.workspace

/**
 * Thin boundary over the Rust workspace classifier.
 *
 * The production implementation maps to the UniFFI-generated
 * `WorkspaceClassifier`; JVM tests use a fake. Calls are synchronous and bounded
 * by one directory's entries, so callers must invoke them off the UI thread.
 */
internal interface WorkspaceClassifierApi : AutoCloseable {
    /** Pushes the scope of [relativeDir] with its ignore files. */
    fun pushScope(
        relativeDir: String,
        ignoreFiles: List<IgnoreSource>,
    )

    /** Pops the innermost scope. */
    fun popScope()

    /** Classifies and sorts the entries of the current scope. */
    fun classify(entries: List<TreeEntry>): List<ClassifiedTreeEntry>

    override fun close() {}
}
