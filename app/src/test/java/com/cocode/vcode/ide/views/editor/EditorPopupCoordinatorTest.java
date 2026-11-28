package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.views.AutoCompletePopup;
import com.cocode.vcode.ide.views.DocumentationPopup;
import com.cocode.vcode.ide.views.HoverDocPopup;
import com.cocode.vcode.ide.views.LspNavigationToolbar;
import com.cocode.vcode.ide.views.SignatureHintPopup;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorPopupCoordinator} verifying mutual exclusion between autocomplete and
 * signature hints, pending signature restoration, hover scroll-shielding, and repositioning.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class EditorPopupCoordinatorTest {

    private FakeAutoCompletePopup autoCompletePopup;
    private FakeDocumentationPopup documentationPopup;
    private SignatureHintPopup signatureHintPopup;
    private HoverDocPopup hoverDocPopup;
    private FakeNavigationToolbar navigationToolbar;

    private View anchorView;
    private EditorPopupCoordinator coordinator;

    @Before
    public void setUp() {
        anchorView = new View(RuntimeEnvironment.getApplication());
        EditorState state = new EditorState();
        state.getContent().loadText("foo(bar)");
        VisualLayoutEngine layout = createLayout(state);

        autoCompletePopup = new FakeAutoCompletePopup();
        documentationPopup = new FakeDocumentationPopup();
        signatureHintPopup = new SignatureHintPopup(documentationPopup);
        hoverDocPopup = new HoverDocPopup(documentationPopup);
        navigationToolbar = new FakeNavigationToolbar();

        coordinator = new EditorPopupCoordinator(
                autoCompletePopup,
                documentationPopup,
                signatureHintPopup,
                hoverDocPopup,
                layout,
                new EditorPopupCoordinator.Host() {
                    @NonNull @Override public View getAnchorView() { return anchorView; }
                    @Override public int getSelectionStartOffset() { return 4; }
                    @Override public int getCursorFlatOffset() { return 4; }
                    @Override public boolean isInsideImportStatement(int flatOffset) { return false; }
                    @NonNull @Override public String getWordBeforeCursor() { return "ba"; }
                    @Override public void postOnAnimation(@NonNull Runnable action) { action.run(); }
                });
        coordinator.setLspNavigationToolbar(navigationToolbar);
    }

    @Test
    public void testPendingSignatureHelpQueuedWhileAutoCompleteShowingAndRestoredOnDismiss() {
        autoCompletePopup.showing = true;
        SignatureHelp help = new SignatureHelp(Collections.emptyList(), 0, 0);

        coordinator.showSignatureHint(help);

        assertSame(help, coordinator.getPendingSignatureHelp());
        assertTrue(coordinator.isSignatureHintVisible());
        assertFalse(documentationPopup.isSignatureMode());

        autoCompletePopup.showing = false;
        coordinator.dismissAutoCompletePopup();

        assertNull(coordinator.getPendingSignatureHelp());
        assertTrue(documentationPopup.isSignatureMode());
        assertSame(help, documentationPopup.lastSignature);
    }

    @Test
    public void testShowAutoCompleteHidesSignatureAndNavToolbar() {
        documentationPopup.mode = DocumentationPopup.PopupMode.SIGNATURE;
        navigationToolbar.visible = true;
        CompletionItem item = new CompletionItem("bar", "bar", "detail", CompletionItem.Type.FUNCTION);

        coordinator.showLspCompletions(Collections.singletonList(item));

        assertFalse(documentationPopup.isSignatureMode());
        assertFalse(navigationToolbar.isVisible());
        assertTrue(autoCompletePopup.isShowing());
        assertEquals(1, autoCompletePopup.lastItems.size());
    }

    @Test
    public void testHoverDismissShieldedDuringConfigurationScrollAdjustment() {
        documentationPopup.mode = DocumentationPopup.PopupMode.HOVER;
        coordinator.setAdjustingScrollForConfiguration(true);

        coordinator.dismissHoverOnScroll();
        assertTrue(documentationPopup.isHoverMode());

        coordinator.setAdjustingScrollForConfiguration(false);
        coordinator.dismissHoverOnScroll();
        assertFalse(documentationPopup.isHoverMode());
    }

    @Test
    public void testRepositionUpdatesVisiblePopups() {
        autoCompletePopup.showing = true;
        documentationPopup.mode = DocumentationPopup.PopupMode.SIGNATURE;

        coordinator.repositionVisiblePopups();

        assertEquals(1, autoCompletePopup.updatePosCount);
        assertEquals(1, documentationPopup.updatePosCount);

        Hover hover = new Hover("docs");
        coordinator.showHoverDoc(hover);
        assertTrue(documentationPopup.isHoverMode());
        assertSame(hover, documentationPopup.lastHover);
        assertSame(navigationToolbar, coordinator.getLspNavigationToolbar());
    }

    private static final class FakeAutoCompletePopup extends AutoCompletePopup {
        boolean showing;
        List<CompletionItem> lastItems = Collections.emptyList();
        int updatePosCount;

        FakeAutoCompletePopup() {
            super();
        }

        @Override public void show(List<CompletionItem> items, View editorView, int cursorOffset) {
            this.lastItems = items;
            this.showing = true;
        }
        @Override public void dismiss() { this.showing = false; }
        @Override public boolean isShowing() { return showing; }
        @Override public void updatePosition() { updatePosCount++; }
    }

    private static final class FakeDocumentationPopup extends DocumentationPopup {
        PopupMode mode = PopupMode.NONE;
        SignatureHelp lastSignature;
        Hover lastHover;
        int updatePosCount;

        FakeDocumentationPopup() {
            super();
        }

        @Override public void showSignature(SignatureHelp help, View editorView, int cursorOffset) {
            this.lastSignature = help;
            this.mode = PopupMode.SIGNATURE;
        }
        @Override public void showHover(Hover info, View editorView, int cursorOffset) {
            this.lastHover = info;
            this.mode = PopupMode.HOVER;
        }
        @Override public void dismiss() { this.mode = PopupMode.NONE; }
        @Override public boolean isShowing() { return mode != PopupMode.NONE; }
        @Override public boolean isSignatureMode() { return mode == PopupMode.SIGNATURE; }
        @Override public boolean isHoverMode() { return mode == PopupMode.HOVER; }
        @Override public void updatePosition() { updatePosCount++; }
    }

    private static final class FakeNavigationToolbar extends LspNavigationToolbar {
        boolean visible;

        FakeNavigationToolbar() {
            super();
        }

        @Override public boolean isVisible() { return visible; }
        @Override public void hide() { visible = false; }
    }

    private static VisualLayoutEngine createLayout(@NonNull EditorState state) {
        return new VisualLayoutEngine(state, new VisualLayoutEngine.Host() {
            private final Paint paint = new Paint();
            @Override public int getViewWidth() { return 400; }
            @Override public int getViewHeight() { return 200; }
            @Override public int getPaddingLeftPx() { return 0; }
            @Override public int getPaddingTopPx() { return 0; }
            @Override public int getPaddingRightPx() { return 0; }
            @Override public int getPaddingBottomPx() { return 0; }
            @Override public int getScrollXPx() { return 0; }
            @Override public int getScrollYPx() { return 0; }
            @Override public int getDisplayWidthPx() { return 400; }
            @Override public void getWindowLocation(@NonNull int[] outLocation) {}
            @Override @Nullable public Paint getTextPaint() { return paint; }
            @Override public void postToUi(@NonNull Runnable action) { action.run(); }
            @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) {}
            @Override public void removeUiCallbacks(@NonNull Runnable action) {}
            @Override public void postOnAnimation(@NonNull Runnable action) { action.run(); }
            @Override public void requestViewLayout() {}
            @Override public void invalidateView() {}
            @Override public void scrollViewTo(int x, int y) {}
            @Override public void scrollAdjustedTo(int x, int y) {}
            @Override public void syncLineMetricsToGutter() {}
            @Override public void repositionVisiblePopups() {}
        });
    }
}
