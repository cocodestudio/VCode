package com.cocode.vcode.ide.views;

import android.content.Context;
import android.provider.Settings;
import android.view.View;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemLabelDetails;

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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Validates that AutoCompletePopup properly manages its view lifecycle
 * and clears references to the host editor to avoid memory leaks.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class AutoCompletePopupLifecycleTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    @Test
    public void testDismissReleasesActiveEditorView() {
        AutoCompletePopup popup = new AutoCompletePopup(context);
        View editorView = new View(context);
        List<CompletionItem> items = Collections.singletonList(
                new CompletionItem("testItem", "testItem", "detail", CompletionItem.Type.KEYWORD, 0));

        popup.show(items, editorView, 0);
        assertEquals("Active editor view should be retained while popup is prepared", editorView, popup.getActiveEditorView());

        popup.dismiss();
        assertNull("Active editor view must be released upon dismiss()", popup.getActiveEditorView());
    }

    @Test
    public void testPopupWindowDismissListenerReleasesActiveEditorView() {
        AutoCompletePopup popup = new AutoCompletePopup(context);
        View editorView = new View(context);
        List<CompletionItem> items = Collections.singletonList(
                new CompletionItem("testItem", "testItem", "detail", CompletionItem.Type.KEYWORD, 0));

        popup.show(items, editorView, 0);
        assertNotNull("Active editor view should be retained while popup is prepared", popup.getActiveEditorView());

        // Simulate system touch outside or window detachment triggering onDismissListener
        assertNotNull("PopupWindow must have an OnDismissListener registered", popup.getDismissListener());
        popup.getDismissListener().onDismiss();

        assertNull("Active editor view must be released when PopupWindow is dismissed by system", popup.getActiveEditorView());
    }

    @Test
    public void testFilterAndRank_emptyMatchDoesNotDismissPopup() {
        AutoCompletePopup popup = new AutoCompletePopup(context);
        View editorView = new View(context);
        List<CompletionItem> items = Collections.singletonList(
                new CompletionItem("head", "head", "HTML element", CompletionItem.Type.KEYWORD, 0));

        popup.show(items, editorView, 0);
        assertTrue("Popup should be showing", popup.isShowing());

        // Typing '2' results in prefix 'h2' which is not in the cached items.
        // It must return false without calling dismiss().
        boolean matched = popup.filterAndRank("h2");
        assertFalse("Should return false for no matches in cache", matched);
        assertTrue("Popup must remain showing (Case B non-destructive filtering) pending authoritative query", popup.isShowing());
    }

    @Test
    public void testDismissLogicallyHidesImmediatelyAndReShowCancelsExitCleanly() {
        AutoCompletePopup popup = new AutoCompletePopup(context);
        View editorView = new View(context);
        List<CompletionItem> first = Collections.singletonList(
                CompletionItem.builder("debounce")
                        .setLabelDetails(new CompletionItemLabelDetails("(fn, wait)", "lodash"))
                        .setDetail("lodash")
                        .build()
        );
        List<CompletionItem> second = java.util.Arrays.asList(
                new CompletionItem("map", "map(|)", "Array", CompletionItem.Type.FUNCTION, 0),
                new CompletionItem("filter", "filter(|)", "Array", CompletionItem.Type.FUNCTION, 0)
        );

        popup.show(first, editorView, 0);
        assertTrue(popup.isShowing());
        assertEquals(1, popup.getVisibleItemCount());

        // Under Robolectric animations bypass synchronously and isShowing() becomes false immediately.
        popup.dismiss();
        assertFalse("isShowing() must return false immediately upon dismiss()", popup.isShowing());
        assertEquals(0, popup.getVisibleItemCount());

        // Re-showing immediately after dismiss restores active popup cleanly.
        popup.show(second, editorView, 2);
        assertTrue(popup.isShowing());
        assertEquals(2, popup.getVisibleItemCount());
        assertEquals("map", popup.getSelectedItem().getLabel());

        popup.setSelectedIndex(1);
        assertEquals(1, popup.getSelectedIndex());
        assertEquals("filter", popup.getSelectedItem().getLabel());

        popup.dismissImmediate();
        assertFalse(popup.isShowing());
        assertEquals(0, popup.getVisibleItemCount());
    }

    @Test
    public void testReducedMotionDismissBypassesSynchronouslyAndPreservesNonFocusableFlags() {
        Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        try {
            AutoCompletePopup popup = new AutoCompletePopup(context);
            View editorView = new View(context);
            List<CompletionItem> items = Collections.singletonList(
                    new CompletionItem("aliceblue", "aliceblue", "#F0F8FF", CompletionItem.Type.CSS_VALUE, 0));

            popup.show(items, editorView, 0);
            assertNotNull(popup.getPopupWindow());
            assertEquals("Platform PopupWindow elevation must stay 0 to avoid double shadows",
                    0f, popup.getPopupWindow().getElevation(), 0.001f);
            assertFalse("PopupWindow must stay non-focusable so IME stays open", popup.getPopupWindow().isFocusable());
            assertFalse(popup.getPopupWindow().isOutsideTouchable());
            assertTrue(popup.isShowing());

            popup.dismiss();
            assertFalse(popup.isShowing());
            assertFalse(popup.getPopupWindow().isShowing());
        } finally {
            Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        }
    }
}

