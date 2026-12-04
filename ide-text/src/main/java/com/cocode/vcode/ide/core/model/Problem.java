package com.cocode.vcode.ide.core.model;

import java.io.File;

/**
 * Model representing a diagnostic problem (error, warning, or info) in a source file.
 */
public class Problem {
    private final File file;
    private int line;
    private int column;
    private final int length;
    private final String message;
    private final Severity severity;
    private final String code;
    private String source;
    private boolean unnecessary;
    private boolean deprecated;
    private Object data;
    private Object cachedPath;
    private java.util.List<com.cocode.vcode.ide.core.quickfix.QuickFix> customQuickFixes;

    public Problem(File file, int line, int column, int length, String message, Severity severity, String code, Object data) {
        this(file, line, column, length, message, severity, code);
        this.data = data;
    }

    public Problem(File file, int line, int column, int length, String message, Severity severity,
                   String code, String source, Object data, boolean unnecessary, boolean deprecated) {
        this(file, line, column, length, message, severity, code);
        this.source = source;
        this.data = data;
        this.unnecessary = unnecessary;
        this.deprecated = deprecated;
    }

    public Problem(File file, int line, int column, int length, String message, Severity severity, String code) {
        this.file = file;
        this.line = line;
        this.column = column;
        this.length = length;
        this.message = message;
        this.severity = severity;
        this.code = code;
    }

    public Problem(File file, int line, int column, int length, String message, Severity severity, com.cocode.vcode.ide.core.diagnostic.ProblemCode problemCode) {
        this(file, line, column, length, message, severity, problemCode != null ? problemCode.name() : null);
    }

    public Problem(File file, int line, int column, int length, String message, Severity severity) {
        this(file, line, column, length, message, severity, (String) null);
    }

    public Problem(File file, int line, int column, String message, Severity severity) {
        this(file, line, column, 1, message, severity, (String) null);
    }

    public File getFile() {
        return file;
    }

    public int getLine() {
        return line;
    }

    /**
     * Updates the 1-based line coordinate of this problem.
     * Clears any cached underline rendering path so the squiggle re-anchors to the new line.
     */
    public void setLine(int line) {
        this.line = line;
        this.cachedPath = null;
    }

    public int getColumn() {
        return column;
    }

    /**
     * Updates the 1-based column coordinate of this problem.
     * Clears any cached underline rendering path so the squiggle re-anchors to the new column.
     */
    public void setColumn(int column) {
        this.column = column;
        this.cachedPath = null;
    }

    public int getLength() {
        return length;
    }

    public String getMessage() {
        return message;
    }

    public Severity getSeverity() {
        return severity;
    }

    public String getCode() {
        return code;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public boolean isUnnecessary() {
        return unnecessary;
    }

    public void setUnnecessary(boolean unnecessary) {
        this.unnecessary = unnecessary;
    }

    public boolean isDeprecated() {
        return deprecated;
    }

    public void setDeprecated(boolean deprecated) {
        this.deprecated = deprecated;
    }

    public Object getData() {
        return data;
    }

    public void setData(Object data) {
        this.data = data;
    }

    public Problem withData(Object data) {
        this.data = data;
        return this;
    }

    public com.cocode.vcode.ide.core.diagnostic.ProblemCode getProblemCode() {
        if (code == null) return null;
        try {
            return com.cocode.vcode.ide.core.diagnostic.ProblemCode.valueOf(code);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public Object getCachedPath() {
        return cachedPath;
    }

    public void setCachedPath(Object cachedPath) {
        this.cachedPath = cachedPath;
    }

    public java.util.List<com.cocode.vcode.ide.core.quickfix.QuickFix> getCustomQuickFixes() {
        return customQuickFixes;
    }

    public void setCustomQuickFixes(java.util.List<com.cocode.vcode.ide.core.quickfix.QuickFix> customQuickFixes) {
        this.customQuickFixes = customQuickFixes;
    }

    public void addCustomQuickFix(com.cocode.vcode.ide.core.quickfix.QuickFix quickFix) {
        if (quickFix == null) return;
        if (this.customQuickFixes == null) {
            this.customQuickFixes = new java.util.ArrayList<>();
        }
        this.customQuickFixes.add(quickFix);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Problem problem = (Problem) o;
        if (line != problem.line) return false;
        if (column != problem.column) return false;
        if (length != problem.length) return false;
        if (severity != problem.severity) return false;
        if (file != null ? !file.equals(problem.file) : problem.file != null) return false;
        if (message != null ? !message.equals(problem.message) : problem.message != null) return false;
        return code != null ? code.equals(problem.code) : problem.code == null;
    }

    @Override
    public int hashCode() {
        int result = file != null ? file.hashCode() : 0;
        result = 31 * result + line;
        result = 31 * result + column;
        result = 31 * result + length;
        result = 31 * result + (message != null ? message.hashCode() : 0);
        result = 31 * result + (severity != null ? severity.hashCode() : 0);
        result = 31 * result + (code != null ? code.hashCode() : 0);
        return result;
    }

    public enum Severity {
        ERROR, WARNING, INFO
    }
}
