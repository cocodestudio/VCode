package com.cocode.vcode.ide.views.editor

import com.cocode.vcode.ide.core.editor.text.ContentPosition
import com.cocode.vcode.ide.core.editor.text.EditOrigin
import com.cocode.vcode.ide.core.editor.text.UndoStack
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.snippet.SnippetSession
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class JsDocCompletionInserterTest {

    @Test
    fun insertingBlockTagOverPrefixDoesNotDuplicateAtSign() {
        val text = "/**\n * @par\n */"
        val cursorOffset = text.indexOf("@par") + 4
        val (state, inserter) = createInserter(text, cursorOffset)

        val item = CompletionItem.Builder("@param")
            .setKind(CompletionItemKind.SNIPPET)
            .setDetail("JSDoc param")
            .setInsertText("@param {\${1:type}} \${2:name}")
            .setInsertTextFormat(InsertTextFormat.SNIPPET)
            .setReplaceLength(4)
            .build()

        inserter.insertCompletion(item)

        val result = state.content.toString()
        assertFalse("Must not duplicate @: $result", result.contains("@@param"))
        assertTrue("Expected @param {} in: $result", result.contains("* @param {type} name"))
    }

    @Test
    fun insertingInlineLinkOverAutoClosedBracesConsumesTrailingBraceWithoutDuplication() {
        val text = "/**\n * See {@li}\n */"
        val cursorOffset = text.indexOf("{@li") + 4
        val (state, inserter) = createInserter(text, cursorOffset)

        val item = CompletionItem.Builder("{@link ...}")
            .setKind(CompletionItemKind.SNIPPET)
            .setDetail("Inline link")
            .setInsertText("{@link \${1:target}}")
            .setInsertTextFormat(InsertTextFormat.SNIPPET)
            .setReplaceLength(4)
            .build()

        inserter.insertCompletion(item)

        val result = state.content.toString()
        assertFalse("Must not duplicate opening brace: $result", result.contains("{{@link"))
        assertFalse("Must not duplicate closing brace: $result", result.contains("}}"))
        assertTrue("Expected clean {@link target} in: $result", result.contains("See {@link target}"))
    }

    @Test
    fun insertingTypeInsideBracesPreservesClosingBrace() {
        val text = "/**\n * @param {str}\n */"
        val cursorOffset = text.indexOf("{str") + 4
        val (state, inserter) = createInserter(text, cursorOffset)

        val item = CompletionItem.Builder("string")
            .setKind(CompletionItemKind.CLASS)
            .setDetail("Primitive")
            .setInsertText("string")
            .setReplaceLength(3)
            .build()

        inserter.insertCompletion(item)

        val result = state.content.toString()
        assertTrue("Expected {string} in: $result", result.contains("@param {string}"))
        assertFalse("Must not duplicate braces: $result", result.contains("{{") || result.contains("}}"))
    }

    @Test
    fun insertingDocStubOverAutoClosedCommentConsumesTrailingCloser() {
        val text = "/***/\nfunction greet(name) { return name; }"
        val cursorOffset = 3 // right after /** before */
        val (state, inserter) = createInserter(text, cursorOffset)

        val item = CompletionItem.Builder("/** ... */")
            .setKind(CompletionItemKind.SNIPPET)
            .setDetail("JSDoc stub")
            .setInsertText("/**\n * \${1:Description}\n * @param {\${2:any}} name\n * @returns {\${3:any}}\n */\$0")
            .setInsertTextFormat(InsertTextFormat.SNIPPET)
            .setReplaceLength(3)
            .setReplaceAfterLength(2)
            .build()

        inserter.insertCompletion(item)

        val result = state.content.toString()
        assertEquals(
            "/**\n * Description\n * @param {any} name\n * @returns {any}\n */\nfunction greet(name) { return name; }",
            result
        )
    }

    private fun createInserter(initialText: String, cursorOffset: Int): Pair<EditorState, EditorCompletionInserter> {
        val state = EditorState()
        val content = state.content
        content.replace(0, 0, 0, 0, initialText, EditOrigin.PROGRAMMATIC)
        state.fileType = FileType.JAVASCRIPT
        val pos = content.positionAt(cursorOffset)
        state.cursor = pos
        state.selectionAnchor = pos

        val host = Proxy.newProxyInstance(
            EditorInputController.Host::class.java.classLoader,
            arrayOf(EditorInputController.Host::class.java)
        ) { _, method, args ->
            when (method.name) {
                "snapshotAt" -> UndoStack.EditorSnapshot(
                    args[0] as ContentPosition,
                    args[1] as? ContentPosition,
                    0,
                    0
                )
                "setCursor" -> {
                    state.cursor = args[0] as ContentPosition
                    Unit
                }
                "setSelectionAnchor" -> {
                    state.selectionAnchor = args[0] as? ContentPosition
                    Unit
                }
                "setSelectionRange" -> {
                    val start = args[0] as Int
                    val end = args[1] as Int
                    state.selectionAnchor = state.content.positionAt(start)
                    state.cursor = state.content.positionAt(end)
                    Unit
                }
                "collapseSelection" -> {
                    state.selectionAnchor = state.cursor
                    Unit
                }
                "startSnippetSession" -> {
                    val snippet = args[0] as ParsedSnippet
                    val offset = args[1] as Int
                    val pos = state.content.positionAt(offset)
                    val session = SnippetSession.create(snippet, offset, "", "  ")
                    state.content.insert(pos.line, pos.column, session.expandedText, EditOrigin.SNIPPET)
                    Unit
                }
                "postToUi" -> {
                    (args[0] as Runnable).run()
                    Unit
                }
                "isViewFocused" -> true
                "getInitialComposingSnapshot" -> ""
                "getInitialComposingStart" -> 0
                "findWordBoundary" -> ContentPosition(0, 0)
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as EditorInputController.Host

        val inserter = EditorCompletionInserter(state, host, Runnable { })
        return state to inserter
    }
}
