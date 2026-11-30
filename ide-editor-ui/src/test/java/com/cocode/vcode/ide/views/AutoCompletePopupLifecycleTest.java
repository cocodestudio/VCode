package com.cocode.vcode.ide.views;

import android.content.Context;
import android.view.View;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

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
}

