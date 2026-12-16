package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses user-written documentation comments (JSDoc, block comments,
 * and single-line comment blocks) directly preceding functions, methods, classes, variables,
 * and identifiers for signature help and hover documentation.
 */
public final class DocCommentParser {

    private static final Pattern PAT_PARAM = Pattern.compile(
            "^@param\\s*(?:\\{([^}]+)\\})?\\s*(?:\\[?\\s*([a-zA-Z0-9_$.]+)(?:=[^\\]]+)?\\]?)\\s*(?:-\\s*)?(.*)$",
            Pattern.DOTALL
    );

    private static final Pattern PAT_RETURNS = Pattern.compile(
            "^@returns?\\s*(?:\\{((?:[^{}]|\\{[^{}]*\\})+)\\})?\\s*(?:-\\s*)?(.*)$",
            Pattern.DOTALL
    );

    private static final Pattern PAT_THROWS = Pattern.compile(
            "^@(?:throws|exception)\\s*(?:\\{([^}]+)\\})?\\s*(?:-\\s*)?(.*)$",
            Pattern.DOTALL
    );

    private DocCommentParser() {
    }

    /**
     * Immutable container holding structured documentation extracted from a source comment.
     */
    public static final class DocCommentInfo {
        public final String description;
        public final Map<String, String> paramDocs;
        public final Map<String, String> paramTypes;
        public final String returnDoc;
        public final String returnType;
        public final Map<String, String> throwsDocs;
        public final boolean deprecated;
        public final String deprecatedMessage;
        public final List<String> templateParams;
        public final String rawComment;

        public DocCommentInfo(String description,
                              Map<String, String> paramDocs,
                              Map<String, String> paramTypes,
                              String returnDoc,
                              String returnType,
                              String rawComment) {
            this(description, paramDocs, paramTypes, returnDoc, returnType, Collections.emptyMap(), rawComment);
        }

        public DocCommentInfo(String description,
                              Map<String, String> paramDocs,
                              Map<String, String> paramTypes,
                              String returnDoc,
                              String returnType,
                              Map<String, String> throwsDocs,
                              String rawComment) {
            this(description, paramDocs, paramTypes, returnDoc, returnType, throwsDocs,
                    false, "", Collections.emptyList(), rawComment);
        }

        public DocCommentInfo(String description,
                              Map<String, String> paramDocs,
                              Map<String, String> paramTypes,
                              String returnDoc,
                              String returnType,
                              Map<String, String> throwsDocs,
                              boolean deprecated,
                              String deprecatedMessage,
                              List<String> templateParams,
                              String rawComment) {
            this.description = description != null ? description.trim() : "";
            this.paramDocs = paramDocs != null ? Collections.unmodifiableMap(paramDocs) : Collections.emptyMap();
            this.paramTypes = paramTypes != null ? Collections.unmodifiableMap(paramTypes) : Collections.emptyMap();
            this.returnDoc = returnDoc != null ? returnDoc.trim() : "";
            this.returnType = returnType != null ? returnType.trim() : "";
            this.throwsDocs = throwsDocs != null ? Collections.unmodifiableMap(throwsDocs) : Collections.emptyMap();
            this.deprecated = deprecated;
            this.deprecatedMessage = deprecatedMessage != null ? deprecatedMessage.trim() : "";
            this.templateParams = templateParams != null ? Collections.unmodifiableList(templateParams) : Collections.emptyList();
            this.rawComment = rawComment != null ? rawComment : "";
        }

        public boolean isEmpty() {
            return description.isEmpty() && paramDocs.isEmpty() && returnDoc.isEmpty()
                    && returnType.isEmpty() && throwsDocs.isEmpty() && !deprecated && templateParams.isEmpty();
        }

        /**
         * Formats this documentation into Markdown for hover documentation.
         *
         * @param signatureLine Code declaration (e.g. "function calculateTotal(subtotal, taxRate): number")
         * @param language      Language tag (e.g. "javascript" or "typescript")
         * @return Full Markdown string
         */
        public String toMarkdown(String signatureLine, String language) {
            StringBuilder sb = new StringBuilder();
            if (signatureLine != null && !signatureLine.trim().isEmpty()) {
                sb.append("```").append(language != null ? language : "javascript").append("\n");
                sb.append(signatureLine.trim()).append("\n");
                sb.append("```\n\n");
            }
            if (deprecated) {
                sb.append("@deprecated");
                if (!deprecatedMessage.isEmpty()) {
                    sb.append(" — ").append(formatInlineLinks(deprecatedMessage));
                }
                sb.append("\n\n");
            }
            if (!description.isEmpty()) {
                sb.append(formatInlineLinks(description)).append("\n\n");
            }
            if (!templateParams.isEmpty()) {
                for (String tp : templateParams) {
                    sb.append("@template `").append(tp).append("`\n");
                }
                sb.append("\n");
            }
            if (!paramDocs.isEmpty()) {
                for (Map.Entry<String, String> entry : paramDocs.entrySet()) {
                    String pName = entry.getKey();
                    String pDoc = entry.getValue();
                    String pType = paramTypes.get(pName);
                    sb.append("@param `").append(pName);
                    if (pType != null && !pType.isEmpty()) {
                        sb.append(": ").append(pType);
                    }
                    sb.append("`");
                    if (pDoc != null && !pDoc.isEmpty()) {
                        sb.append(" — ").append(pDoc);
                    }
                    sb.append("\n");
                }
                sb.append("\n");
            }
            if (!returnDoc.isEmpty() || !returnType.isEmpty()) {
                sb.append("@returns");
                if (!returnType.isEmpty()) {
                    sb.append(" `").append(returnType).append("`");
                }
                if (!returnDoc.isEmpty()) {
                    sb.append(" — ").append(returnDoc);
                }
                sb.append("\n\n");
            }
            if (throwsDocs != null && !throwsDocs.isEmpty()) {
                for (Map.Entry<String, String> entry : throwsDocs.entrySet()) {
                    String tType = entry.getKey();
                    String tDoc = entry.getValue();
                    sb.append("@throws");
                    if (tType != null && !tType.isEmpty()) {
                        sb.append(" `").append(tType).append("`");
                    }
                    if (tDoc != null && !tDoc.isEmpty()) {
                        sb.append(" — ").append(tDoc);
                    }
                    sb.append("\n");
                }
                sb.append("\n");
            }
            return sb.toString().trim();
        }
    }

    /**
     * Extracts user-written documentation (JSDoc, block comment, or single-line comment block)
     * immediately preceding the declaration at the given character offset in source text.
     *
     * @param text       Entire source code buffer
     * @param declOffset Character offset where the function, method, class, or variable begins
     * @return Extracted documentation info, or null if no preceding documentation comment exists
     */
    /**
     * Parses a raw comment string (JSDoc block or single-line comments) directly into structured documentation.
     *
     * @param commentText Raw comment text (e.g. block comment or line comments)
     * @return Extracted documentation info, or null if comment is empty or unparseable
     */
    @Nullable
    public static DocCommentInfo parse(@Nullable String commentText) {
        if (commentText == null) return null;
        String trimmed = commentText.trim();
        if (trimmed.isEmpty()) return null;

        if (trimmed.startsWith("/*")) {
            boolean isJsDoc = trimmed.length() >= 3 && trimmed.charAt(2) == '*';
            return parseBlockComment(trimmed, isJsDoc);
        } else if (trimmed.startsWith("//")) {
            String[] rawLines = trimmed.split("\n", -1);
            List<String> commentLines = new ArrayList<>(rawLines.length);
            for (String line : rawLines) {
                String l = line.trim();
                if (l.startsWith("//")) {
                    commentLines.add(l.substring(2).trim());
                } else if (!l.isEmpty()) {
                    commentLines.add(l);
                }
            }
            if (commentLines.isEmpty()) return null;
            String desc = String.join("\n", commentLines).trim();
            return new DocCommentInfo(desc, null, null, null, null, trimmed);
        }
        return null;
    }

    public static DocCommentInfo extractDoc(String text, int declOffset) {
        if (text == null || declOffset <= 0 || declOffset > text.length()) {
            return null;
        }

        // Scan backward from declOffset skipping whitespace and empty lines
        int pos = declOffset - 1;
        while (pos >= 0 && Character.isWhitespace(text.charAt(pos))) {
            pos--;
        }
        int effectiveDeclOffset = declOffset;

        // Skip preceding export, default, async, declare, and declaration keywords to locate the doc comment
        while (pos >= 0 && (Character.isJavaIdentifierPart(text.charAt(pos)) || text.charAt(pos) == '*')) {
            if (pos >= 1 && text.charAt(pos) == '/' && text.charAt(pos - 1) == '*') {
                break;
            }
            int wordEnd = pos;
            while (pos >= 0 && Character.isJavaIdentifierPart(text.charAt(pos))) {
                pos--;
            }
            if (pos == wordEnd) {
                if (text.charAt(pos) == '*' && (pos == 0 || text.charAt(pos - 1) != '/')) {
                    pos--;
                    while (pos >= 0 && Character.isWhitespace(text.charAt(pos))) pos--;
                    continue;
                }
                break;
            }
            String modifier = text.substring(pos + 1, wordEnd + 1);
            if ("export".equals(modifier) || "default".equals(modifier) || "async".equals(modifier)
                    || "declare".equals(modifier) || "const".equals(modifier) || "let".equals(modifier)
                    || "var".equals(modifier) || "function".equals(modifier) || "class".equals(modifier)
                    || "static".equals(modifier) || "readonly".equals(modifier) || "public".equals(modifier)
                    || "private".equals(modifier) || "protected".equals(modifier)) {
                effectiveDeclOffset = pos + 1;
                while (pos >= 0 && Character.isWhitespace(text.charAt(pos))) {
                    pos--;
                }
            } else {
                pos = wordEnd;
                break;
            }
        }
        if (pos < 0) return null;

        // 1. Check for block comment ending with "*/"
        if (pos >= 1 && text.charAt(pos) == '/' && text.charAt(pos - 1) == '*') {
            int commentEnd = pos - 1; // position of '*' in "*/"
            int commentStart = text.lastIndexOf("/*", commentEnd);
            if (commentStart >= 0) {
                boolean isJsDoc = (commentStart + 2 < text.length() && text.charAt(commentStart + 2) == '*');
                String raw = text.substring(commentStart, commentEnd + 2);
                return parseBlockComment(raw, isJsDoc);
            }
        }

        // 2. Check for consecutive single-line comments "// ..."
        return parsePrecedingLineComments(text, effectiveDeclOffset);
    }

    private static DocCommentInfo parseBlockComment(String raw, boolean isJsDoc) {
        if (raw == null || raw.length() < 4) return null;

        int start = isJsDoc ? 3 : 2;
        int end = raw.length() - 2;
        String content = (end > start) ? raw.substring(start, end) : "";

        String[] lines = content.split("\n", -1);
        StringBuilder descBuilder = new StringBuilder();
        Map<String, String> paramDocs = new HashMap<>();
        Map<String, String> paramTypes = new HashMap<>();
        Map<String, String> throwsDocs = new HashMap<>();
        List<String> templateParams = new ArrayList<>();
        boolean deprecated = false;
        String deprecatedMessage = "";
        String returnDoc = null;
        String returnType = null;

        String currentTag = null;
        String currentParamName = null;
        StringBuilder currentTagContent = new StringBuilder();

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("*")) {
                trimmed = trimmed.substring(1).trim();
            }

            if (trimmed.startsWith("@")) {
                flushTag(currentTag, currentParamName, currentTagContent.toString().trim(),
                        paramDocs, paramTypes);
                if ("returns".equals(currentTag)) {
                    returnDoc = currentTagContent.toString().trim();
                }
                currentTagContent.setLength(0);
                currentParamName = null;

                Matcher mParam = PAT_PARAM.matcher(trimmed);
                if (mParam.matches()) {
                    currentTag = "param";
                    String type = mParam.group(1);
                    String name = mParam.group(2);
                    String desc = mParam.group(3);
                    currentParamName = name;
                    if (type != null && !type.trim().isEmpty()) {
                        paramTypes.put(name, type.trim());
                    }
                    if (desc != null && !desc.trim().isEmpty()) {
                        currentTagContent.append(desc.trim());
                    }
                    continue;
                }

                Matcher mRet = PAT_RETURNS.matcher(trimmed);
                if (mRet.matches()) {
                    currentTag = "returns";
                    String type = mRet.group(1);
                    String desc = mRet.group(2);
                    if (type != null && !type.trim().isEmpty()) {
                        returnType = type.trim();
                    }
                    if (desc != null && !desc.trim().isEmpty()) {
                        currentTagContent.append(desc.trim());
                    }
                    continue;
                }

                Matcher mThrows = PAT_THROWS.matcher(trimmed);
                if (mThrows.matches()) {
                    currentTag = "throws";
                    String type = mThrows.group(1);
                    String desc = mThrows.group(2);
                    String tKey = (type != null && !type.trim().isEmpty()) ? type.trim() : "Error";
                    throwsDocs.put(tKey, desc != null ? desc.trim() : "");
                    continue;
                }

                if (trimmed.startsWith("@deprecated")) {
                    currentTag = "deprecated";
                    deprecated = true;
                    String msg = trimmed.substring("@deprecated".length()).trim();
                    if (!msg.isEmpty()) {
                        deprecatedMessage = msg;
                    }
                    continue;
                }

                if (trimmed.startsWith("@template") || trimmed.startsWith("@typeParam")) {
                    currentTag = "template";
                    int sp = trimmed.indexOf(' ');
                    if (sp > 0) {
                        String rest = trimmed.substring(sp + 1).trim();
                        for (String part : rest.split(",")) {
                            String p = part.trim();
                            int tpEnd = 0;
                            while (tpEnd < p.length() && (Character.isLetterOrDigit(p.charAt(tpEnd)) || p.charAt(tpEnd) == '_')) {
                                tpEnd++;
                            }
                            if (tpEnd > 0) {
                                templateParams.add(p.substring(0, tpEnd));
                            }
                        }
                    }
                    continue;
                }

                currentTag = "other";
                currentTagContent.append(trimmed);
            } else if (currentTag != null) {
                if (!trimmed.isEmpty()) {
                    if (currentTagContent.length() > 0) currentTagContent.append(" ");
                    currentTagContent.append(trimmed);
                }
            } else {
                if (!trimmed.isEmpty() || descBuilder.length() > 0) {
                    if (descBuilder.length() > 0) descBuilder.append("\n");
                    descBuilder.append(trimmed);
                }
            }
        }

        flushTag(currentTag, currentParamName, currentTagContent.toString().trim(),
                paramDocs, paramTypes);
        if ("returns".equals(currentTag) && returnDoc == null) {
            returnDoc = currentTagContent.toString().trim();
        }

        return new DocCommentInfo(
                descBuilder.toString().trim(),
                paramDocs,
                paramTypes,
                returnDoc,
                returnType,
                throwsDocs,
                deprecated,
                deprecatedMessage,
                templateParams,
                raw
        );
    }

    private static String formatInlineLinks(String text) {
        if (text == null || !text.contains("{@")) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int len = text.length();
        while (i < len) {
            int open = text.indexOf("{@", i);
            if (open < 0) {
                out.append(text, i, len);
                break;
            }
            int close = text.indexOf('}', open + 2);
            if (close < 0) {
                out.append(text, i, len);
                break;
            }
            out.append(text, i, open);
            String inside = text.substring(open + 2, close).trim();
            int sp = inside.indexOf(' ');
            if (sp > 0) {
                String tag = inside.substring(0, sp);
                String body = inside.substring(sp + 1).trim();
                if ("link".equals(tag) || "linkcode".equals(tag) || "linkplain".equals(tag) || "tutorial".equals(tag)) {
                    int pipe = body.indexOf('|');
                    String label = (pipe >= 0) ? body.substring(pipe + 1).trim() : body;
                    out.append('`').append(label).append('`');
                    i = close + 1;
                    continue;
                }
            }
            out.append(text, open, close + 1);
            i = close + 1;
        }
        return out.toString();
    }

    private static void flushTag(String tag, String paramName, String content,
                                 Map<String, String> paramDocs, Map<String, String> paramTypes) {
        if ("param".equals(tag) && paramName != null) {
            paramDocs.put(paramName, content);
        }
    }

    private static DocCommentInfo parsePrecedingLineComments(String text, int declOffset) {
        int lineStart = text.lastIndexOf('\n', declOffset - 1);
        int curLineEnd = (lineStart >= 0) ? lineStart : 0;

        List<String> commentLines = new ArrayList<>();
        while (curLineEnd > 0) {
            int prevLineStart = text.lastIndexOf('\n', curLineEnd - 1);
            int start = (prevLineStart >= 0) ? prevLineStart + 1 : 0;
            String line = text.substring(start, curLineEnd).trim();

            if (line.startsWith("//")) {
                String c = line.substring(2).trim();
                commentLines.add(0, c);
            } else {
                break;
            }
            curLineEnd = prevLineStart;
        }

        if (commentLines.isEmpty()) {
            return null;
        }

        String desc = String.join("\n", commentLines).trim();
        return new DocCommentInfo(desc, null, null, null, null, desc);
    }
}
