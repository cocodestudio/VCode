package com.cocode.vcode.ide.views;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspCallback;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.LspLocation;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LspNavigationToolbarTest {

    private LspNavigationToolbar toolbar;
    private Context context;
    private TestCodeEditText mockEditor;
    private TestLspBridge bridge;

    private static class TestCodeEditText extends CodeEditText {
        boolean typing;
        boolean autoCompleteVisible;
        boolean signatureHintVisible;
        boolean hasSel;
        int selStart = 50;
        int selEnd = 50;
        int textLength = 100;

        public TestCodeEditText(Context context) {
            super(context);
        }

        @Override
        public int length() {
            return textLength;
        }

        @Override
        public int getSelectionStart() {
            return selStart;
        }

        @Override
        public int getSelectionEnd() {
            return selEnd;
        }

        @Override
        public int[] getCursorScreenCoords(int offset) {
            return new int[]{100, 100, 120};
        }

        @Override
        public boolean hasFocus() {
            return true;
        }

        @Override
        public boolean isTypingText() {
            return typing;
        }

        @Override
        public boolean isAutoCompleteVisible() {
            return autoCompleteVisible;
        }

        @Override
        public boolean isSignatureHintVisible() {
            return signatureHintVisible;
        }

        @Override
        public boolean hasSelection() {
            return hasSel;
        }
    }

    private static class TestLspBridge extends LspEditorBridge {
        boolean active = true;
        final List<LspCallback<LspLocation>> defCallbacks = new ArrayList<>();
        final List<LspCallback<List<LspLocation>>> refCallbacks = new ArrayList<>();
        final List<LspCallback<List<LspLocation>>> renameCallbacks = new ArrayList<>();
        final List<LspCallback<HoverInfo>> hoverCallbacks = new ArrayList<>();

        @Override
        public boolean isLspActive() {
            return active;
        }

        @Override
        public void requestDefinition(LspCallback<LspLocation> callback) {
            defCallbacks.add(callback);
        }

        @Override
        public void requestReferences(LspCallback<List<LspLocation>> callback) {
            refCallbacks.add(callback);
        }

        @Override
        public void requestRename(LspCallback<List<LspLocation>> callback) {
            renameCallbacks.add(callback);
        }

        @Override
        public void requestHover(LspCallback<HoverInfo> callback) {
            hoverCallbacks.add(callback);
        }
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);

        mockEditor = new TestCodeEditText(context);
        bridge = new TestLspBridge();
        toolbar = new LspNavigationToolbar(context);
        toolbar.bindEditor(mockEditor);
        toolbar.bindBridge(bridge);
        toolbar.setNavigationListener(new LspNavigationToolbar.NavigationListener() {
            @Override public void onNavigate(LspLocation loc) {}
            @Override public void onShowReferences(List<LspLocation> refs) {}
            @Override public void onRenameSymbol(String newName, List<LspLocation> locations) {}
        });
    }

    @Test
    public void testOnCursorIdle_LspNotActive_HidesToolbar() {
        bridge.active = false;
        toolbar.onCursorIdle(50);
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
    }

    @Test
    public void testOnCursorIdle_OutOfBounds_HidesToolbar() {
        bridge.active = true;
        toolbar.onCursorIdle(-1);
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
        
        toolbar.onCursorIdle(150); // > 100
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
    }

    @Test
    public void testOnCursorIdle_NothingFound_HidesToolbar() {
        bridge.active = true;
        toolbar.onCursorIdle(50);
        
        assertEquals(1, bridge.defCallbacks.size());
        assertEquals(1, bridge.refCallbacks.size());
        
        // Simulate both returning null/empty
        bridge.defCallbacks.get(0).onResult(null);
        bridge.refCallbacks.get(0).onResult(new ArrayList<>());
        
        assertFalse("Toolbar should be hidden if no defs or refs are found", toolbar.isVisible());
    }

    @Test
    public void testStaleCache_GenerationMismatch_IgnoresResult() {
        bridge.active = true;
        
        // First probe
        toolbar.onCursorIdle(50);
        assertEquals(1, bridge.defCallbacks.size());
        
        // User moves cursor -> hide increments generation
        toolbar.hide();
        
        // Second probe
        toolbar.onCursorIdle(60);
        assertEquals(2, bridge.defCallbacks.size());
        
        // First probe callback returns late
        LspLocation staleLocation = new LspLocation("file:///test", 0, 0, 0, 0);
        bridge.defCallbacks.get(0).onResult(staleLocation);
        
        // Toolbar should NOT become visible from stale callback
        assertFalse(toolbar.isVisible());
    }

    @Test
    public void testOnCursorIdle_TypingActive_SuppressesToolbar() {
        bridge.active = true;
        mockEditor.typing = true;

        toolbar.onCursorIdle(50);
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
    }

    @Test
    public void testOnCursorIdle_AutoCompleteActive_SuppressesToolbar() {
        bridge.active = true;
        mockEditor.autoCompleteVisible = true;

        toolbar.onCursorIdle(50);
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
    }

    @Test
    public void testOnCursorIdle_SignatureHintActive_SuppressesToolbar() {
        bridge.active = true;
        mockEditor.signatureHintVisible = true;

        toolbar.onCursorIdle(50);
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
    }

    @Test
    public void testOnCursorIdle_TextSelected_SuppressesToolbar() {
        bridge.active = true;
        mockEditor.hasSel = true;

        toolbar.onCursorIdle(50);
        assertFalse(toolbar.isVisible());
        assertTrue(bridge.defCallbacks.isEmpty());
    }

    @Test
    public void testOnCursorIdle_HoverAvailable_ShowsHoverDoc() {
        bridge.active = true;
        toolbar.onCursorIdle(50);

        assertEquals(1, bridge.defCallbacks.size());
        assertEquals(1, bridge.refCallbacks.size());
        assertEquals(1, bridge.renameCallbacks.size());
        assertEquals(1, bridge.hoverCallbacks.size());

        bridge.defCallbacks.get(0).onResult(null);
        bridge.refCallbacks.get(0).onResult(new ArrayList<>());
        bridge.renameCallbacks.get(0).onResult(null);
        bridge.hoverCallbacks.get(0).onResult(new com.cocode.vcode.ide.core.lsp.HoverInfo("### `test`\n\nDoc"));

        assertTrue("Toolbar should be visible when hover documentation is available", toolbar.isVisible());
    }
}
