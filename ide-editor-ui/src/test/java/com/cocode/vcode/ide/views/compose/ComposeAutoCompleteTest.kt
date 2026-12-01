package com.cocode.vcode.ide.views.compose

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind
import com.cocode.vcode.ide.core.lsp.model.CompletionItemLabelDetails
import com.cocode.vcode.ide.core.lsp.model.CompletionItemTag
import com.cocode.vcode.ide.views.compose.autocomplete.AutoCompletePopupContent
import com.cocode.vcode.ide.views.compose.autocomplete.AutoCompletePopupState
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ComposeAutoCompleteTest {

    @Test
    fun codeAndPathRowsComposeWithoutClipOrCrash() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        val cssColor = CompletionItem.builder("aliceblue")
            .setKind(CompletionItemKind.COLOR)
            .setLabelDetails(CompletionItemLabelDetails("", "#F0F8FF"))
            .setDetail("#F0F8FF")
            .setCustomColor(0xFFF0F8FF.toInt())
            .setType(CompletionItem.Type.CSS_VALUE)
            .build()

        val deprecatedFn = CompletionItem.builder("legacyHelper")
            .setKind(CompletionItemKind.FUNCTION)
            .setTags(listOf(CompletionItemTag.DEPRECATED))
            .setLabelDetails(CompletionItemLabelDetails("(a, b)", "+ utils/legacy.js"))
            .setDetail("+ utils/legacy.js")
            .setType(CompletionItem.Type.FUNCTION)
            .build()

        val longLabelItem = CompletionItem.builder("veryLongCompletionIdentifierNameWithoutTruncation")
            .setKind(CompletionItemKind.VARIABLE)
            .setLabelDetails(CompletionItemLabelDetails(": CustomResultType", "local"))
            .setDetail("local")
            .setType(CompletionItem.Type.VALUE)
            .build()

        var clickedLabel: String? = null
        val composeView = ComposeView(activity)
        composeView.setContent {
            VCodeTheme(darkTheme = true) {
                AutoCompletePopupContent(
                    state = AutoCompletePopupState(
                        items = listOf(cssColor, deprecatedFn, longLabelItem),
                        selectedIndex = 1,
                        activePrefix = "leg",
                        isPathMode = false,
                        isAboveCursor = true,
                        isVisible = true
                    ),
                    animationsEnabled = false,
                    onItemSelected = { clickedLabel = it.label },
                    onExitAnimationComplete = {}
                )
            }
        }
        activity.setContentView(composeView)
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(840, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST)
        )
        composeView.layout(0, 0, 840, composeView.measuredHeight)
        assertTrue(composeView.measuredHeight > 0)
        assertEquals(null, clickedLabel)
    }

    @Test
    fun pathRowsComposeFolderAndFileIconsCleanly() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        val folder = CompletionItem.builder("widgets/")
            .setKind(CompletionItemKind.FOLDER)
            .setLabelDetails(CompletionItemLabelDetails("", "folder"))
            .setDetail("folder")
            .setType(CompletionItem.Type.FOLDER)
            .build()

        val nestedFile = CompletionItem.builder("Button.tsx")
            .setKind(CompletionItemKind.FILE)
            .setLabelDetails(CompletionItemLabelDetails("", "packages/ui/src/components"))
            .setDetail("packages/ui/src/components")
            .setType(CompletionItem.Type.FILE)
            .build()

        val composeView = ComposeView(activity)
        composeView.setContent {
            VCodeTheme(darkTheme = false) {
                AutoCompletePopupContent(
                    state = AutoCompletePopupState(
                        items = listOf(folder, nestedFile),
                        selectedIndex = 0,
                        activePrefix = "Bu",
                        isPathMode = true,
                        isAboveCursor = false,
                        isVisible = true
                    ),
                    animationsEnabled = false,
                    onItemSelected = {},
                    onExitAnimationComplete = {}
                )
            }
        }
        activity.setContentView(composeView)
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(840, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST)
        )
        composeView.layout(0, 0, 840, composeView.measuredHeight)
        assertTrue(composeView.measuredHeight > 0)
    }
}
