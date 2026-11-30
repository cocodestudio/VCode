package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.IdeLogger;

/**
 * Dispatcher that routes source code formatting requests to language-specific formatters
 * registered in {@link LanguageHub}.
 */
public class CodeFormatter {

    /**
     * Returns true if code formatting is supported for the given file type.
     */
    public static boolean isFormatSupported(FileType language) {
        return LanguageHub.getInstance().getFormatter(language) != null;
    }

    /**
     * Formats the given source code based on its language type.
     *
     * @param code     the raw source code string
     * @param language the file type of the code
     * @return the formatted code string, or the original code if unsupported or on syntax errors
     */
    public static String format(String code, FileType language) {
        if (code == null || code.trim().isEmpty()) return code;

        try {
            BaseFormatter formatter = LanguageHub.getInstance().getFormatter(language);
            if (formatter != null) {
                return formatter.format(code);
            }
            return code;
        } catch (Exception e) {
            IdeLogger.Global.e("VCode", "Formatting failed", e);
            return code;
        }
    }
}
