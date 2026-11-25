package com.cocode.vcode.ide.core.quickfix;

import com.cocode.vcode.ide.core.model.Problem;

/**
 * Quick-fix transformation associated with a diagnostic problem.
 */
public interface QuickFix {

    /**
     * @return Human-readable title displayed in menus, bottom sheets, or popups (e.g. "Add alt=\"\" attribute").
     */
    String getTitle();

    /**
     * Executes the fix against the given editor target.
     *
     * @param editor  target editor view or test buffer holding content and undo stack
     * @param problem the diagnostic problem being resolved
     */
    void apply(CodeEditorTarget editor, Problem problem);
}
