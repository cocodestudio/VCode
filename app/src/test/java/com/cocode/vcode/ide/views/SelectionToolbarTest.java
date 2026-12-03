package com.cocode.vcode.ide.views;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class SelectionToolbarTest {

    private Context context;
    private CodeEditText editor;
    private SelectionToolbar toolbar;
    private ClipboardManager clipboardManager;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);

        clipboardManager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboardManager != null) {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("test", "clipboard content"));
        }

        editor = new CodeEditText(context) {
            @Override
            public void setText(CharSequence text) {
                super.setText(text);
                pumpUntilTextLoaded();
            }

            @Override
            public void setText(CharSequence text, Object bufferType) {
                super.setText(text, bufferType);
                pumpUntilTextLoaded();
            }

            private void pumpUntilTextLoaded() {
                long deadline = System.currentTimeMillis() + 5000;
                while (isSettingText() && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException ignored) {}
                    org.robolectric.shadows.ShadowLooper.idleMainLooper();
                }
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
            }
        };
        toolbar = new SelectionToolbar(context);
        toolbar.bindEditor(editor);

        android.app.Activity activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class)
                .create().start().resume().visible().get();
        activity.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);
        activity.setContentView(editor);
    }

    @Test
    public void testHasSelectionAndIsAllSelected() {
        editor.setText("const x = 42;\nconst y = 100;");

        // No selection
        assertFalse(editor.hasSelection());
        assertFalse(editor.isAllSelected());

        // Partial selection
        editor.setSelection(0, 5);
        assertTrue(editor.hasSelection());
        assertFalse(editor.isAllSelected());

        // Full selection
        editor.selectAll();
        assertTrue(editor.hasSelection());
        assertTrue(editor.isAllSelected());
    }

    @Test
    public void testToolbarOptionsForPartialSelection() {
        editor.setText("hello world");
        editor.setSelection(0, 5);

        toolbar.show();
        assertTrue(toolbar.isVisible());

        View btnCut = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCut);
        View btnCopy = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCopy);
        View btnPaste = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnPaste);
        View btnSelectAll = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnSelectAll);
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);

        assertEquals(View.VISIBLE, btnCut.getVisibility());
        assertEquals(View.VISIBLE, btnCopy.getVisibility());
        assertEquals(View.VISIBLE, btnPaste.getVisibility());
        assertEquals(View.VISIBLE, btnSelectAll.getVisibility());
        assertEquals(View.VISIBLE, btnMore.getVisibility());
    }

    @Test
    public void testToolbarOptionsForFullSelectionHidesSelectAll() {
        editor.setText("hello world");
        editor.selectAll();

        toolbar.show();
        assertTrue(toolbar.isVisible());

        View btnCut = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCut);
        View btnCopy = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCopy);
        View btnPaste = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnPaste);
        View btnSelectAll = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnSelectAll);
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);

        assertEquals(View.VISIBLE, btnCut.getVisibility());
        assertEquals(View.VISIBLE, btnCopy.getVisibility());
        assertEquals(View.VISIBLE, btnPaste.getVisibility());
        assertEquals(View.GONE, btnSelectAll.getVisibility());
        assertEquals(View.VISIBLE, btnMore.getVisibility());
    }

    @Test
    public void testToolbarOptionsForEmptyLineCursorMode() {
        editor.setText("line 1\n\nline 3");
        editor.setSelection(7);

        assertFalse(editor.hasSelection());

        toolbar.show();
        assertTrue(toolbar.isVisible());

        View btnCut = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCut);
        View btnCopy = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCopy);
        View btnPaste = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnPaste);
        View btnSelectAll = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnSelectAll);
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);

        assertEquals(View.GONE, btnCut.getVisibility());
        assertEquals(View.GONE, btnCopy.getVisibility());
        assertEquals(View.VISIBLE, btnPaste.getVisibility());
        assertEquals(View.VISIBLE, btnSelectAll.getVisibility());
        assertEquals(View.VISIBLE, btnMore.getVisibility());
    }

    @Test
    public void testSelectAllButtonDoesNotDismissToolbar() {
        editor.setText("const alpha = 'beta';");
        editor.setSelection(0, 5);

        toolbar.show();
        assertTrue(toolbar.isVisible());

        View btnSelectAll = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnSelectAll);
        assertEquals(View.VISIBLE, btnSelectAll.getVisibility());

        btnSelectAll.performClick();

        assertTrue("Toolbar should stay visible after tapping Select All", toolbar.isVisible());
        assertTrue(editor.isAllSelected());
        assertEquals(View.GONE, btnSelectAll.getVisibility());

        View btnCut = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCut);
        View btnCopy = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnCopy);
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        assertEquals(View.VISIBLE, btnCut.getVisibility());
        assertEquals(View.VISIBLE, btnCopy.getVisibility());
        assertEquals(View.VISIBLE, btnMore.getVisibility());
    }

    @Test
    public void testMoreMenuOpensOnClickAndToggles() {
        editor.setText("line 1\nline 2\nline 3");
        editor.setSelection(0, 6);

        toolbar.show();
        assertTrue(toolbar.isVisible());
        assertFalse(toolbar.isMoreMenuShowing());

        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        assertEquals(View.VISIBLE, btnMore.getVisibility());

        btnMore.performClick();
        assertTrue("More menu should be showing after click", toolbar.isMoreMenuShowing());
        assertNotNull(toolbar.getMoreMenuPopup());

        btnMore.performClick();
        assertFalse("More menu should be dismissed after second click", toolbar.isMoreMenuShowing());
    }

    @Test
    public void testMoreMenuHidesWhenToolbarHides() {
        editor.setText("hello world");
        editor.setSelection(0, 5);

        toolbar.show();
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        btnMore.performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertTrue(toolbar.isMoreMenuShowing());

        toolbar.hide();
        assertFalse(toolbar.isVisible());
        assertFalse(toolbar.isMoreMenuShowing());
    }

    @Test
    public void testMoreMenuCopyLineDownAction() {
        editor.setText("line 1\nline 2");
        editor.setSelection(0);

        toolbar.show();
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        btnMore.performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertTrue(toolbar.isMoreMenuShowing());

        CustomPopupMenu menu = toolbar.getMoreMenu();
        assertNotNull(menu);
        assertTrue(menu.performItemClick(1));

        assertEquals("line 1\nline 1\nline 2", editor.getText().toString());
        assertFalse(toolbar.isMoreMenuShowing());
        assertFalse(toolbar.isVisible());
    }

    @Test
    public void testMoreMenuToggleCommentAction() {
        editor.setText("const a = 1;");
        editor.setSelection(0);

        toolbar.show();
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        btnMore.performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertTrue(toolbar.isMoreMenuShowing());

        CustomPopupMenu menu = toolbar.getMoreMenu();
        assertNotNull(menu);
        assertTrue(menu.performItemClick(menu.getEntryCount() - 1));

        assertEquals("// const a = 1;", editor.getText().toString());
        assertFalse(toolbar.isMoreMenuShowing());
        assertFalse(toolbar.isVisible());
    }

    @Test
    public void testMoreMenuHasSurfaceBackgroundColor() {
        editor.setText("line 1\nline 2");
        editor.setSelection(0);

        toolbar.show();
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        btnMore.performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertTrue(toolbar.isMoreMenuShowing());

        CustomPopupMenu menu = toolbar.getMoreMenu();
        assertNotNull(menu);
        android.widget.PopupWindow popup = toolbar.getMoreMenuPopup();
        assertNotNull(popup);
        assertEquals(0f, popup.getElevation(), 0.01f);
        assertEquals(0, popup.getAnimationStyle());
    }

    @Test
    public void testMoreMenuWidthFitsContentNotFullWidth() {
        editor.setText("line 1\nline 2");
        editor.setSelection(0);

        toolbar.show();
        View btnMore = toolbar.findViewById(com.cocode.vcode.ide.editor.ui.R.id.btnMore);
        btnMore.performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertTrue(toolbar.isMoreMenuShowing());

        CustomPopupMenu menu = toolbar.getMoreMenu();
        assertNotNull(menu);
        android.widget.PopupWindow popup = toolbar.getMoreMenuPopup();
        assertNotNull(popup);

        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int outerPaddingTotal = Math.round(6f * context.getResources().getDisplayMetrics().density) * 2;
        int maxAllowedWidth = (int) (screenWidth * 0.92f) + outerPaddingTotal;
        int windowWidth = menu.getPopupWindowWidth();

        assertTrue("Popup width (" + windowWidth + ") should be <= max allowed width (" + maxAllowedWidth + ")",
                windowWidth <= maxAllowedWidth);
        assertTrue("Popup width should be greater than 0", windowWidth > 0);
        assertEquals(7, menu.getEntryCount());
        assertFalse(menu.isClippedRight());
        assertFalse(menu.isClippedBottom());
    }
}