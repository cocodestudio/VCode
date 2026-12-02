package com.cocode.vcode.ide.ui.editor

import android.graphics.Paint
import com.cocode.vcode.ide.core.editor.text.ContentPosition
import com.cocode.vcode.ide.core.editor.text.EditOrigin
import com.cocode.vcode.ide.core.editor.text.UndoStack
import com.cocode.vcode.ide.core.formatting.FormatterConfigResolver
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.LspEditorBridge
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.data.settings.FormatterSettingsBridge
import com.cocode.vcode.ide.views.editor.EditorDocumentMutations
import com.cocode.vcode.ide.views.editor.EditorState
import com.cocode.vcode.ide.views.editor.VisualLayoutEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FormatterPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun formatTextPreservesCursorRemappingScrollAndSingleStepUndo() {
        val state = EditorState()
        val original = "const a = 1;\nconst   b=2;\nconst c = 3;"
        state.content.loadText(original)
        // Place cursor at "const c" (after the middle changed line)
        val cursorOffset = original.indexOf("const c")
        state.cursor = state.content.positionAt(cursorOffset)

        val host = FakeMutationHost(state, scrollX = 24, scrollY = 180)
        val layout = createLayout(state)
        val mutations = EditorDocumentMutations(state, layout, host)

        val formatted = "const a = 1;\nconst b = 2;\nconst c = 3;"
        mutations.formatText(formatted)

        assertEquals(formatted, state.content.text)
        assertEquals(EditOrigin.FORMAT, state.content.lastTransaction.origin())
        // Cursor must stay on "const c", not jump to EOF
        assertEquals(formatted.indexOf("const c"), state.content.flatOffset(state.cursor))
        // Scroll coordinates preserved
        assertEquals(24, host.scrollX)
        assertEquals(180, host.scrollY)
        assertFalse(host.ensureCursorVisibleCalled)

        // Single-step Undo restores original text and cursor
        assertTrue(state.undoStack.canUndo())
        val restored = state.undoStack.undo(state.content)
        state.cursor = restored.cursor
        assertEquals(original, state.content.text)
        assertEquals(cursorOffset, state.content.flatOffset(state.cursor))
    }

    @Test
    fun applyTextEditsFullDocumentUsesMinimalDiffAndPreservesScroll() {
        val state = EditorState()
        val original = "let a = 1;\nlet   b=2;\n"
        state.content.loadText(original)
        state.cursor = ContentPosition(0, 4)

        val host = FakeMutationHost(state, scrollX = 12, scrollY = 96)
        val mutations = EditorDocumentMutations(state, createLayout(state), host)
        val fullEdit = TextEdit(
            LspRange(LspPosition(0, 0), LspPosition(2, 0)),
            "let a = 1;\nlet b = 2;\n"
        )
        mutations.applyTextEdits(listOf(fullEdit))

        assertEquals("let a = 1;\nlet b = 2;\n", state.content.text)
        assertEquals(EditOrigin.FORMAT, state.content.lastTransaction.origin())
        assertEquals(ContentPosition(0, 4), state.cursor)
        assertEquals(12, host.scrollX)
        assertEquals(96, host.scrollY)
    }

    @Test
    fun rangeFormattingAndCancellationTokenAreRespected() {
        val server = JsLspServer()
        val uri = "file:///workspace/sample.js"
        val content = "const a=1;\nconst   b=2;\n"
        server.didOpen(TextDocumentItem(uri, "javascript", 1, content))

        val cancelled = CancellationToken().apply { cancel() }
        val cancelledEdits = server.rangeFormatting(
            DocumentRangeFormattingParams(
                TextDocumentIdentifier(uri),
                LspRange(LspPosition(1, 0), LspPosition(1, 12)),
                FormattingOptions(2, true)
            ),
            cancelled
        )
        assertTrue(cancelledEdits.isEmpty())

        val edits = server.rangeFormatting(
            DocumentRangeFormattingParams(
                TextDocumentIdentifier(uri),
                LspRange(LspPosition(1, 0), LspPosition(1, 12)),
                FormattingOptions(2, true)
            ),
            CancellationToken()
        )
        assertEquals(1, edits.size)
        assertTrue(edits[0].newText.startsWith("const a=1;\n"))
        assertTrue(edits[0].newText.contains("const b = 2;"))
    }

    @Test
    fun formatOnSaveRespectsProjectFormatterRcOverride() {
        val projectDir = tempFolder.newFolder("proj")
        File(projectDir, ".formatterrc").writeText("singleQuote: true\nsemi: false\n")
        val targetFile = File(projectDir, "app.js")
        val settings = AppSettings().apply {
            formatOnSave = true
            formatSingleQuote = false
            formatSemi = true
        }
        val resolved = FormatterSettingsBridge.resolveOptions(
            settings = settings,
            filePath = targetFile.absolutePath,
            projectRoot = projectDir.absolutePath,
            languageId = "javascript",
            resolver = FormatterConfigResolver.INSTANCE
        )
        assertTrue(resolved.singleQuote)
        assertFalse(resolved.semi)
    }

    private fun createLayout(state: EditorState): VisualLayoutEngine {
        return VisualLayoutEngine(state, object : VisualLayoutEngine.Host {
            private val paint = Paint()
            override fun getViewWidth() = 400
            override fun getViewHeight() = 200
            override fun getPaddingLeftPx() = 0
            override fun getPaddingTopPx() = 0
            override fun getPaddingRightPx() = 0
            override fun getPaddingBottomPx() = 0
            override fun getScrollXPx() = 0
            override fun getScrollYPx() = 0
            override fun getDisplayWidthPx() = 400
            override fun getWindowLocation(outLocation: IntArray) {}
            override fun getTextPaint() = paint
            override fun postToUi(action: Runnable) { action.run() }
            override fun postDelayedToUi(action: Runnable, delayMs: Long) {}
            override fun removeUiCallbacks(action: Runnable) {}
            override fun postOnAnimation(action: Runnable) { action.run() }
            override fun requestViewLayout() {}
            override fun invalidateView() {}
            override fun scrollViewTo(x: Int, y: Int) {}
            override fun scrollAdjustedTo(x: Int, y: Int) {}
            override fun syncLineMetricsToGutter() {}
            override fun repositionVisiblePopups() {}
        })
    }

    private class FakeMutationHost(
        private val state: EditorState,
        var scrollX: Int,
        var scrollY: Int
    ) : EditorDocumentMutations.Host {
        var ensureCursorVisibleCalled = false
        override fun postToUi(action: Runnable) { action.run() }
        override fun getScrollXPx() = scrollX
        override fun getScrollYPx() = scrollY
        override fun scrollToCoords(x: Int, y: Int) {
            scrollX = x
            scrollY = y
        }
        override fun postScrollToCoords(x: Int, y: Int) {
            scrollX = x
            scrollY = y
        }
        override fun snapshotAt(cursor: ContentPosition, anchor: ContentPosition?): UndoStack.EditorSnapshot {
            return UndoStack.EditorSnapshot(cursor, anchor, scrollX, scrollY)
        }
        override fun setCursor(pos: ContentPosition) { state.cursor = pos }
        override fun setSelectionAnchor(anchor: ContentPosition?) { state.selectionAnchor = anchor }
        override fun setLongestLineLength(length: Int) { state.setLongestLineLength(length) }
        override fun setLongestLineDirty(dirty: Boolean) { state.setLongestLineDirty(dirty) }
        override fun setCursorVisible(visible: Boolean) { state.setCursorVisible(visible) }
        override fun scheduleBlink() {}
        override fun requestViewLayout() {}
        override fun invalidateView() {}
        override fun scheduleHighlight() {}
        override fun resetHighlightState() {}
        override fun onHighlighterContentReloaded() {}
        override fun rebuildVisualLayout() {}
        override fun dismissAutoCompletePopup() {}
        override fun cancelPendingAutoComplete() {}
        override fun cancelSnippetSession() { state.activeSnippetSession = null }
        override fun flushActiveComposingToUndo(syncIme: Boolean) {}
        override fun resetComposingTracking() {}
        override fun restartImeInputOnReload() {}
        override fun dispatchContentChanged() {}
        override fun notifySelectionChanged() {}
        override fun postEnsureCursorVisible() { ensureCursorVisibleCalled = true }
        override fun setSettingTextFlag(setting: Boolean) { state.setSettingText(setting) }
        override fun setProgrammaticChangeFlag(programmatic: Boolean) { state.setProgrammaticChange(programmatic) }
        override fun setReloadingExternalContentFlag(reloading: Boolean) { state.setReloadingExternalContent(reloading) }
        override fun beginAtomicUndoGroup() { state.undoStack.beginAtomicGroup() }
        override fun endAtomicUndoGroup() { state.undoStack.endAtomicGroup() }
        override fun getLspBridge(): LspEditorBridge? = null
        override fun getCurrentFile(): File? = state.currentFile
    }
}
