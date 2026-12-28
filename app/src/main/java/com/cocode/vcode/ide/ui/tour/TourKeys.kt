package com.cocode.vcode.ide.ui.tour

/**
 * Stable, unversioned tutorial keys for Focora's Smart Step Tracking (`showNewStepsOnly = true`).
 *
 * Append-only step rule: always add new or optional steps at the END of an existing tour's step
 * list rather than inserting or reordering earlier steps. Focora stores `<tutorialKey>_count`, so
 * appending guarantees returning users only see the newly added steps instead of re-reading
 * shifted ones.
 */
object TourKeys {
    const val PROJECTS = "tour_projects"
    const val EDITOR_CORE = "tour_editor_core"
    const val FILE_TREE = "tour_filetree"
    const val BREADCRUMB = "tour_breadcrumb"
    const val SELECTION_MORE = "tour_selection_more"
    const val LSP_TOOLBAR = "tour_lsp_toolbar"
    const val SNIPPET_TABSTOP = "tour_snippet_tabstop"
    const val PREVIEW = "tour_preview"
    const val TERMINAL = "tour_terminal"

    val ALL: List<String> = listOf(
        PROJECTS,
        EDITOR_CORE,
        FILE_TREE,
        BREADCRUMB,
        SELECTION_MORE,
        LSP_TOOLBAR,
        SNIPPET_TABSTOP,
        PREVIEW,
        TERMINAL
    )
}
