package com.cocode.vcode.ide.data.prefs;

/**
 * Constants for SharedPreferences keys used throughout the application.
 */
public final class PreferenceKeys {

    // Editor
    public static final String FONT_SIZE = "vcode_pref_font_size";
    public static final String TAB_SIZE = "vcode_pref_tab_size";
    public static final String INSERT_SPACES = "vcode_pref_insert_spaces";
    public static final String SHOW_LINE_NUMBERS = "vcode_pref_show_line_numbers";
    public static final String AUTO_CLOSE_BRACKETS = "vcode_pref_auto_close_brackets";
    public static final String AUTO_CLOSE_HTML_TAGS = "vcode_pref_auto_close_html_tags";
    public static final String AUTO_CLOSE_QUOTES = "vcode_pref_auto_close_quotes";
    public static final String WORD_WRAP = "vcode_pref_word_wrap";
    public static final String HIGHLIGHT_CURRENT_LINE = "vcode_pref_highlight_current_line";
    public static final String AUTO_INDENT = "vcode_pref_auto_indent";
    public static final String MATCH_BRACKETS = "vcode_pref_match_brackets";
    public static final String RAINBOW_BRACKETS = "vcode_pref_rainbow_brackets";
    public static final String BRACKET_HIGHLIGHTING = "vcode_pref_bracket_highlighting";
    public static final String ENABLE_DIAGNOSTICS = "vcode_pref_enable_diagnostics";
    public static final String SHOW_SQUIGGLY_LINES = "vcode_pref_show_squiggly_lines";
    public static final String DELETE_MATCHING_PAIRS = "vcode_pref_delete_matching_pairs";
    public static final String FORCE_LARGE_FILE_HIGHLIGHTING = "vcode_pref_force_large_file_highlighting";
    public static final String FORMAT_ON_SAVE = "vcode_pref_format_on_save";
    public static final String FORMAT_PRINT_WIDTH = "vcode_pref_format_print_width";
    public static final String FORMAT_SEMI = "vcode_pref_format_semi";
    public static final String FORMAT_SINGLE_QUOTE = "vcode_pref_format_single_quote";
    public static final String FORMAT_QUOTE_PROPS = "vcode_pref_format_quote_props";
    public static final String FORMAT_JSX_SINGLE_QUOTE = "vcode_pref_format_jsx_single_quote";
    public static final String FORMAT_TRAILING_COMMA = "vcode_pref_format_trailing_comma";
    public static final String FORMAT_BRACKET_SPACING = "vcode_pref_format_bracket_spacing";
    public static final String FORMAT_BRACKET_SAME_LINE = "vcode_pref_format_bracket_same_line";
    public static final String FORMAT_ARROW_PARENS = "vcode_pref_format_arrow_parens";
    public static final String FORMAT_REQUIRE_PRAGMA = "vcode_pref_format_require_pragma";
    public static final String FORMAT_INSERT_PRAGMA = "vcode_pref_format_insert_pragma";
    public static final String FORMAT_PROSE_WRAP = "vcode_pref_format_prose_wrap";
    public static final String FORMAT_HTML_WHITESPACE_SENSITIVITY = "vcode_pref_format_html_whitespace_sensitivity";
    public static final String FORMAT_VUE_INDENT_SCRIPT_AND_STYLE = "vcode_pref_format_vue_indent_script_and_style";
    public static final String FORMAT_END_OF_LINE = "vcode_pref_format_end_of_line";
    public static final String FORMAT_EMBEDDED_LANGUAGE_FORMATTING = "vcode_pref_format_embedded_language_formatting";
    public static final String FORMAT_SINGLE_ATTRIBUTE_PER_LINE = "vcode_pref_format_single_attribute_per_line";
    public static final String SHOW_QUICK_SYMBOL_BAR = "vcode_pref_show_quick_symbol_bar";
    public static final String QUICK_SYMBOLS = "vcode_pref_quick_symbols";

    // Git
    public static final String GIT_AUTHOR_NAME = "vcode_pref_git_author_name";
    public static final String GIT_AUTHOR_EMAIL = "vcode_pref_git_author_email";
    public static final String GIT_DEFAULT_BRANCH = "vcode_pref_git_default_branch";
    public static final String GIT_AUTO_FETCH = "vcode_pref_git_auto_fetch";
    public static final String GIT_CONFIRM_PUSH = "vcode_pref_git_confirm_push";
    public static final String GIT_CONFIRM_HARD_RESET = "vcode_pref_git_confirm_hard_reset";
    public static final String GIT_SHOW_FILE_STATUS = "vcode_pref_git_show_file_status";
    public static final String GIT_DEFAULT_REMOTE = "vcode_pref_git_default_remote";

    // Appearance
    public static final String THEME = "vcode_pref_theme";

    // Preview
    public static final String OPEN_PREVIEW_IN_APP = "vcode_pref_open_preview_in_app";
    public static final String AUTO_REFRESH_PREVIEW = "vcode_pref_auto_refresh_preview";

    // Auto-Save
    public static final String AUTO_SAVE = "vcode_pref_auto_save";
    public static final String AUTO_SAVE_INTERVAL = "vcode_pref_auto_save_interval";

    // Behavior
    public static final String CONFIRM_ON_TAB_CLOSE = "vcode_pref_confirm_on_tab_close";
    public static final String CONFIRM_ON_PROJECT_DEL = "vcode_pref_confirm_on_project_delete";

    // Misc
    public static final String LAST_PROJECT_ID = "vcode_pref_last_project_id";

    private PreferenceKeys() {
    }
}