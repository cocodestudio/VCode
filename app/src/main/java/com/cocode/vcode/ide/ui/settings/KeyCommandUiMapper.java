package com.cocode.vcode.ide.ui.settings;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;

/**
 * Maps pure-Java {@link KeyCommand} and {@link KeyCommand.KeyCategory} enums to localized Android
 * string resource IDs so core keybinding logic remains free of {@code R.string} references.
 */
public final class KeyCommandUiMapper {

    private KeyCommandUiMapper() {
    }

    @StringRes
    public static int getTitleResId(@NonNull KeyCommand command) {
        switch (command) {
            case SAVE_ALL: return R.string.vcode_save_all;
            case NEW_FILE: return R.string.vcode_cmd_new_file;
            case NEW_FOLDER: return R.string.vcode_cmd_new_folder;
            case CLOSE_TAB: return R.string.vcode_cmd_close_tab;
            case NEXT_TAB: return R.string.vcode_cmd_next_tab;
            case PREV_TAB: return R.string.vcode_cmd_prev_tab;
            case TOGGLE_SIDEBAR: return R.string.vcode_cmd_toggle_sidebar;
            case SHOW_PROBLEMS: return R.string.vcode_cmd_show_problems;
            case RUN_PREVIEW: return R.string.vcode_cmd_run_preview;
            case OPEN_SETTINGS: return R.string.vcode_cmd_open_settings;
            case OPEN_GIT: return R.string.vcode_cmd_open_git;
            case SHOW_SHORTCUTS: return R.string.vcode_keyboard_shortcuts_title;
            case TOGGLE_READ_ONLY: return R.string.vcode_cmd_toggle_read_only;
            case FIND: return R.string.vcode_cmd_find;
            case FIND_NEXT: return R.string.vcode_cmd_find_next;
            case FIND_PREV: return R.string.vcode_cmd_find_prev;
            case REPLACE: return com.cocode.vcode.ide.editor.ui.R.string.vcode_replace_btn;
            case GO_TO_LINE: return R.string.vcode_go_to_line;
            case UNDO: return R.string.vcode_cmd_undo;
            case REDO: return R.string.vcode_cmd_redo;
            case SELECT_ALL: return com.cocode.vcode.ide.editor.ui.R.string.vcode_action_select_all;
            case CUT: return com.cocode.vcode.ide.editor.ui.R.string.vcode_action_cut;
            case COPY: return com.cocode.vcode.ide.editor.ui.R.string.vcode_action_copy;
            case PASTE: return com.cocode.vcode.ide.editor.ui.R.string.vcode_action_paste;
            case FORMAT_DOCUMENT: return R.string.vcode_cmd_format_document;
            case EXTRACT_CSS: return R.string.vcode_cmd_extract_css;
            case EXTRACT_JS: return R.string.vcode_cmd_extract_js;
            case TOGGLE_COMMENT: return R.string.vcode_cmd_toggle_comment;
            case INDENT: return R.string.vcode_cmd_indent;
            case OUTDENT: return R.string.vcode_cmd_outdent;
            case DUPLICATE_LINE: return R.string.vcode_cmd_duplicate_line;
            case DELETE_LINE: return R.string.vcode_cmd_delete_line;
            case MOVE_LINE_UP: return com.cocode.vcode.ide.editor.ui.R.string.vcode_cmd_move_line_up;
            case MOVE_LINE_DOWN: return com.cocode.vcode.ide.editor.ui.R.string.vcode_cmd_move_line_down;
            case COPY_LINE_UP: return com.cocode.vcode.ide.editor.ui.R.string.vcode_cmd_copy_line_up;
            case COPY_LINE_DOWN: return com.cocode.vcode.ide.editor.ui.R.string.vcode_cmd_copy_line_down;
            case INSERT_LINE_BELOW: return R.string.vcode_cmd_insert_line_below;
            case INSERT_LINE_ABOVE: return R.string.vcode_cmd_insert_line_above;
            case FOLD_INNERMOST: return R.string.vcode_cmd_fold_innermost;
            case UNFOLD_INNERMOST: return R.string.vcode_cmd_unfold_innermost;
            case FOLD_ALL: return R.string.vcode_cmd_fold_all;
            case UNFOLD_ALL: return R.string.vcode_cmd_unfold_all;
        }
        return R.string.vcode_save_all;
    }

    @StringRes
    public static int getCategoryTitleResId(@NonNull KeyCommand.KeyCategory category) {
        switch (category) {
            case FILE: return R.string.vcode_key_category_file;
            case NAVIGATION: return R.string.vcode_key_category_navigation;
            case EDITOR: return R.string.vcode_settings_category_editor;
            case LINE: return R.string.vcode_key_category_line;
            case SEARCH: return R.string.vcode_key_category_search;
            case VIEW: return R.string.vcode_key_category_view;
            case GIT: return R.string.vcode_settings_category_git;
        }
        return R.string.vcode_settings_category_editor;
    }
}
