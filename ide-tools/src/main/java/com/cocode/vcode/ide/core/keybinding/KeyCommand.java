package com.cocode.vcode.ide.core.keybinding;

import java.util.Collections;
import java.util.List;

/**
 * Registry of all bindable keyboard commands in VCode.
 * Uses standard VS Code action identifiers without Android UI resource coupling.
 */
public enum KeyCommand {
    // File
    SAVE_ALL("editor.action.save", KeyCategory.FILE, "Ctrl+S", Scope.GLOBAL),
    NEW_FILE("workbench.action.files.newFile", KeyCategory.FILE, "Ctrl+N", Scope.GLOBAL),
    NEW_FOLDER("workbench.action.files.newFolder", KeyCategory.FILE, "Ctrl+Shift+N", Scope.GLOBAL),

    // Workbench / Tabs & Navigation
    CLOSE_TAB("workbench.action.closeActiveEditor", KeyCategory.VIEW, "Ctrl+W", Scope.GLOBAL),
    NEXT_TAB("workbench.action.nextEditor", KeyCategory.NAVIGATION, "Ctrl+Tab", Scope.GLOBAL),
    PREV_TAB("workbench.action.previousEditor", KeyCategory.NAVIGATION, "Ctrl+Shift+Tab", Scope.GLOBAL),
    TOGGLE_SIDEBAR("workbench.action.toggleSidebar", KeyCategory.VIEW, "Ctrl+B", Scope.GLOBAL),
    SHOW_PROBLEMS("workbench.action.showProblems", KeyCategory.VIEW, "Ctrl+Shift+M", Scope.GLOBAL),
    RUN_PREVIEW("workbench.action.runPreview", KeyCategory.VIEW, "F5", Scope.GLOBAL),
    OPEN_SETTINGS("workbench.action.openSettings", KeyCategory.VIEW, "Ctrl+,", Scope.GLOBAL),
    OPEN_GIT("workbench.action.openGit", KeyCategory.GIT, "Ctrl+Shift+G", Scope.GLOBAL),
    SHOW_SHORTCUTS("workbench.action.showShortcuts", KeyCategory.VIEW, "F1", Scope.GLOBAL),
    TOGGLE_READ_ONLY("workbench.action.toggleEditorReadOnly", KeyCategory.VIEW, "Alt+R", Scope.GLOBAL),

    // Search & Navigation
    FIND("editor.action.find", KeyCategory.SEARCH, "Ctrl+F", Scope.GLOBAL),
    REPLACE("editor.action.replace", KeyCategory.SEARCH, "Ctrl+H", Scope.GLOBAL),
    FIND_NEXT("editor.action.findNext", KeyCategory.SEARCH, "F3", Scope.GLOBAL),
    FIND_PREV("editor.action.findPrev", KeyCategory.SEARCH, "Shift+F3", Scope.GLOBAL),
    GO_TO_LINE("editor.action.goToLine", KeyCategory.NAVIGATION, "Ctrl+G", Scope.GLOBAL),

    // Editor Actions
    UNDO("editor.action.undo", KeyCategory.EDITOR, "Ctrl+Z", Scope.EDITOR),
    REDO("editor.action.redo", KeyCategory.EDITOR, "Ctrl+Y", Scope.EDITOR, "Ctrl+Shift+Z"),
    SELECT_ALL("editor.action.selectAll", KeyCategory.EDITOR, "Ctrl+A", Scope.EDITOR),
    CUT("editor.action.cut", KeyCategory.EDITOR, "Ctrl+X", Scope.EDITOR),
    COPY("editor.action.copy", KeyCategory.EDITOR, "Ctrl+C", Scope.EDITOR),
    PASTE("editor.action.paste", KeyCategory.EDITOR, "Ctrl+V", Scope.EDITOR),
    FORMAT_DOCUMENT("editor.action.formatDocument", KeyCategory.EDITOR, "Ctrl+Shift+F", Scope.GLOBAL),
    EXTRACT_CSS("editor.action.extractCss", KeyCategory.EDITOR, "Ctrl+Shift+C", Scope.GLOBAL),
    EXTRACT_JS("editor.action.extractJs", KeyCategory.EDITOR, "Ctrl+Shift+J", Scope.GLOBAL),
    TOGGLE_COMMENT("editor.action.commentLine", KeyCategory.EDITOR, "Ctrl+/", Scope.EDITOR),
    INDENT("editor.action.indent", KeyCategory.EDITOR, "Tab", Scope.EDITOR),
    OUTDENT("editor.action.outdent", KeyCategory.EDITOR, "Shift+Tab", Scope.EDITOR),

    // Line Operations
    DUPLICATE_LINE("editor.action.duplicateLine", KeyCategory.LINE, "Ctrl+D", Scope.EDITOR),
    DELETE_LINE("editor.action.deleteLine", KeyCategory.LINE, "Ctrl+Shift+K", Scope.EDITOR),
    MOVE_LINE_UP("editor.action.moveLineUp", KeyCategory.LINE, "Alt+Up", Scope.EDITOR),
    MOVE_LINE_DOWN("editor.action.moveLineDown", KeyCategory.LINE, "Alt+Down", Scope.EDITOR),
    COPY_LINE_UP("editor.action.copyLineUp", KeyCategory.LINE, "Shift+Alt+Up", Scope.EDITOR),
    COPY_LINE_DOWN("editor.action.copyLineDown", KeyCategory.LINE, "Shift+Alt+Down", Scope.EDITOR),
    INSERT_LINE_BELOW("editor.action.insertLineBelow", KeyCategory.LINE, "Ctrl+Enter", Scope.EDITOR),
    INSERT_LINE_ABOVE("editor.action.insertLineAbove", KeyCategory.LINE, "Ctrl+Shift+Enter", Scope.EDITOR),

    FOLD_INNERMOST("editor.fold", KeyCategory.EDITOR, "Ctrl+Shift+[", Scope.EDITOR),
    UNFOLD_INNERMOST("editor.unfold", KeyCategory.EDITOR, "Ctrl+Shift+]", Scope.EDITOR),
    FOLD_ALL("editor.foldAll", KeyCategory.EDITOR, "Ctrl+Shift+-", Scope.EDITOR),
    UNFOLD_ALL("editor.unfoldAll", KeyCategory.EDITOR, "Ctrl+Shift+=", Scope.EDITOR);

    public enum KeyCategory {
        FILE,
        NAVIGATION,
        EDITOR,
        LINE,
        SEARCH,
        VIEW,
        GIT
    }

    public enum Scope {
        GLOBAL,
        EDITOR
    }

    private final String commandId;
    private final KeyCategory category;
    private final String defaultKeySpec;
    private final Scope scope;
    private final List<KeyStroke> defaultAliases;

    KeyCommand(String commandId, KeyCategory category, String defaultKeySpec, Scope scope) {
        this(commandId, category, defaultKeySpec, scope, null);
    }

    KeyCommand(String commandId, KeyCategory category, String defaultKeySpec, Scope scope, String defaultAliasSpec) {
        this.commandId = commandId;
        this.category = category;
        this.defaultKeySpec = defaultKeySpec;
        this.scope = scope;
        if (defaultAliasSpec != null && !defaultAliasSpec.isEmpty()) {
            KeyStroke alias = KeyStroke.fromString(defaultAliasSpec);
            this.defaultAliases = alias != null ? Collections.singletonList(alias) : Collections.emptyList();
        } else {
            this.defaultAliases = Collections.emptyList();
        }
    }

    public String getCommandId() {
        return commandId;
    }

    public KeyCategory getCategory() {
        return category;
    }

    public String getDefaultKeySpec() {
        return defaultKeySpec;
    }

    public Scope getScope() {
        return scope;
    }

    /**
     * Secondary default shortcuts that stay active only while this command remains at its default
     * binding and no other command claims the chord.
     */
    public List<KeyStroke> getDefaultAliases() {
        return defaultAliases;
    }

    public static KeyCommand fromCommandId(String id) {
        if (id == null) return null;
        String trimmed = id.trim();
        for (KeyCommand cmd : values()) {
            if (cmd.commandId.equalsIgnoreCase(trimmed)) {
                return cmd;
            }
        }
        return null;
    }
}
