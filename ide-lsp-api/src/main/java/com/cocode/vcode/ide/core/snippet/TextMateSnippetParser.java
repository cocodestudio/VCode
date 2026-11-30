package com.cocode.vcode.ide.core.snippet;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.snippet.ast.ChoiceNode;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import com.cocode.vcode.ide.core.snippet.ast.PlaceholderNode;
import com.cocode.vcode.ide.core.snippet.ast.SnippetNode;
import com.cocode.vcode.ide.core.snippet.ast.TabstopNode;
import com.cocode.vcode.ide.core.snippet.ast.TextNode;
import com.cocode.vcode.ide.core.snippet.ast.VariableNode;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure Java recursive descent parser for TextMate and VS Code code snippets.
 * Tokenizes tabstops ($1, $0), default placeholders (${1:default}), nested
 * placeholders (${1:fn(${2:param})}), choices (${1|a,b,c|}), and variables ($TM_FILENAME).
 */
public class TextMateSnippetParser {

    /**
     * Checks whether the supplied text contains TextMate snippet syntax (e.g. $0, $1, ${1:...}, or variables).
     */
    public static boolean containsSnippetSyntax(@Nullable String text) {
        if (text == null) return false;
        int len = text.length();
        for (int i = 0; i < len - 1; i++) {
            if (text.charAt(i) != '$') continue;
            int backslashes = 0;
            for (int b = i - 1; b >= 0 && text.charAt(b) == '\\'; b--) {
                backslashes++;
            }
            if ((backslashes & 1) != 0) continue;

            char next = text.charAt(i + 1);
            if ((next >= '0' && next <= '9') || next == '{') {
                return true;
            }
            if (text.startsWith("TM_", i + 1)
                    || text.startsWith("CURRENT_", i + 1)
                    || text.startsWith("WORKSPACE_", i + 1)
                    || text.startsWith("RELATIVE_FILEPATH", i + 1)
                    || text.startsWith("RANDOM", i + 1)
                    || text.startsWith("UUID", i + 1)
                    || text.startsWith("CLIPBOARD", i + 1)
                    || text.startsWith("LINE_COMMENT", i + 1)
                    || text.startsWith("BLOCK_COMMENT_", i + 1)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses the snippet template into an indexed {@link ParsedSnippet} AST.
     * Never throws parsing exceptions; gracefully falls back to plain text on malformed syntax.
     */
    @NonNull
    public static ParsedSnippet parse(@Nullable String snippetTemplate) {
        return parse(snippetTemplate, null);
    }

    /**
     * Parses the snippet template and immediately resolves context variables using the supplied resolver.
     */
    @NonNull
    public static ParsedSnippet parse(@Nullable String snippetTemplate, @Nullable SnippetVariableResolver resolver) {
        if (snippetTemplate == null || snippetTemplate.isEmpty()) {
            return new ParsedSnippet(new ArrayList<>());
        }

        TextMateSnippetParser parser = new TextMateSnippetParser(snippetTemplate);
        ParsedSnippet parsed = parser.parseInternal();
        if (resolver != null) {
            return parsed.resolveVariables(resolver);
        }
        return parsed;
    }

    /**
     * Convenience method to parse and convert a snippet directly to plain text.
     */
    @NonNull
    public static String toPlainText(@Nullable String snippetTemplate) {
        return parse(snippetTemplate).toPlainText();
    }

    /**
     * Converts a snippet template to plain text, stripping cursor markers and choice options.
     */
    public static String renderPlain(@Nullable String snippetTemplate) {
        if (snippetTemplate == null || snippetTemplate.isEmpty()) {
            return "";
        }
        if (snippetTemplate.contains("|") && !snippetTemplate.contains("$")) {
            return snippetTemplate.replace("|", "");
        }
        return parse(snippetTemplate).toPlainText();
    }

    /**
     * Convenience method to parse, resolve variables, and convert a snippet to plain text.
     */
    @NonNull
    public static String toPlainText(@Nullable String snippetTemplate, @Nullable SnippetVariableResolver resolver) {
        return parse(snippetTemplate, resolver).toPlainText();
    }

    // --- Parser Engine Implementation ---

    private final Scanner scanner;
    private Token currentToken;

    private TextMateSnippetParser(@NonNull String template) {
        this.scanner = new Scanner(template);
        this.currentToken = scanner.next();
    }

    @NonNull
    private ParsedSnippet parseInternal() {
        List<SnippetNode> rootNodes = new ArrayList<>();
        while (currentToken.type != TokenType.EOF) {
            parseAny(rootNodes);
        }
        return new ParsedSnippet(rootNodes);
    }

    private void parseAny(@NonNull List<SnippetNode> parent) {
        if (currentToken.type == TokenType.Dollar) {
            parseDollar(parent);
        } else if (currentToken.type == TokenType.CurlyClose) {
            addText(parent, "}");
            nextToken();
        } else {
            addText(parent, currentToken.rawText);
            nextToken();
        }
    }

    private void parseDollar(@NonNull List<SnippetNode> parent) {
        // Consume the leading '$'
        nextToken();

        switch (currentToken.type) {
            case Int: {
                int index = currentToken.intValue;
                parent.add(new TabstopNode(index));
                nextToken();
                break;
            }
            case VariableName: {
                String varName = currentToken.rawText;
                parent.add(new VariableNode(varName));
                nextToken();
                break;
            }
            case CurlyOpen: {
                // Consume '{'
                nextToken();
                parseBracedConstruct(parent);
                break;
            }
            default: {
                // Lone '$' character
                addText(parent, "$");
                break;
            }
        }
    }

    private void parseBracedConstruct(@NonNull List<SnippetNode> parent) {
        if (currentToken.type == TokenType.Int) {
            int index = currentToken.intValue;
            nextToken();

            if (currentToken.type == TokenType.CurlyClose) {
                // ${1}
                parent.add(new TabstopNode(index));
                nextToken();
            } else if (currentToken.type == TokenType.Colon) {
                // ${1:placeholder}
                nextToken();
                PlaceholderNode placeholder = new PlaceholderNode(index);
                List<SnippetNode> children = new ArrayList<>();
                parseNestedUntilCurlyClose(children);
                if (currentToken.type == TokenType.CurlyClose) {
                    nextToken();
                }
                for (SnippetNode child : children) {
                    placeholder.addChild(child);
                }
                parent.add(placeholder);
            } else if (currentToken.type == TokenType.Pipe) {
                // ${1|one,two,three|}
                scanner.setInChoice(true);
                nextToken();
                ChoiceNode choice = parseChoice(index);
                parent.add(choice);
            } else {
                // Malformed tabstop ${1...
                addText(parent, "${" + index);
            }
        } else if (currentToken.type == TokenType.VariableName) {
            String varName = currentToken.rawText;
            nextToken();

            if (currentToken.type == TokenType.CurlyClose) {
                // ${VAR}
                parent.add(new VariableNode(varName));
                nextToken();
            } else if (currentToken.type == TokenType.Colon) {
                // ${VAR:default}
                nextToken();
                VariableNode varNode = new VariableNode(varName);
                List<SnippetNode> children = new ArrayList<>();
                parseNestedUntilCurlyClose(children);
                if (currentToken.type == TokenType.CurlyClose) {
                    nextToken();
                }
                for (SnippetNode child : children) {
                    varNode.addChild(child);
                }
                parent.add(varNode);
            } else {
                // Malformed variable ${VAR...
                addText(parent, "${" + varName);
            }
        } else {
            // Malformed bracketed construct e.g. ${...
            addText(parent, "${");
        }
    }

    private void parseNestedUntilCurlyClose(@NonNull List<SnippetNode> children) {
        while (currentToken.type != TokenType.CurlyClose && currentToken.type != TokenType.EOF) {
            if (currentToken.type == TokenType.Dollar) {
                parseDollar(children);
            } else {
                addText(children, currentToken.rawText);
                nextToken();
            }
        }
    }

    @NonNull
    private ChoiceNode parseChoice(int index) {
        scanner.setInChoice(true);
        List<String> choices = new ArrayList<>();
        StringBuilder currentChoice = new StringBuilder();

        while (currentToken.type != TokenType.EOF) {
            if (currentToken.type == TokenType.Pipe) {
                Token next = scanner.next();
                if (next.type == TokenType.CurlyClose) {
                    choices.add(unescapeChoice(currentChoice.toString()));
                    scanner.setInChoice(false);
                    currentToken = scanner.next(); // advance past '}'
                    return new ChoiceNode(index, choices);
                } else {
                    currentChoice.append('|');
                    currentToken = next;
                    continue;
                }
            } else if (currentToken.type == TokenType.Comma) {
                choices.add(unescapeChoice(currentChoice.toString()));
                currentChoice.setLength(0);
                nextToken();
            } else {
                currentChoice.append(currentToken.rawText);
                nextToken();
            }
        }

        choices.add(unescapeChoice(currentChoice.toString()));
        scanner.setInChoice(false);
        return new ChoiceNode(index, choices);
    }

    @NonNull
    private static String unescapeChoice(@NonNull String text) {
        if (text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == ',' || next == '|' || next == '\\') {
                    sb.append(next);
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private void addText(@NonNull List<SnippetNode> nodes, @NonNull String text) {
        if (text.isEmpty()) return;
        if (!nodes.isEmpty()) {
            SnippetNode last = nodes.get(nodes.size() - 1);
            if (last instanceof TextNode) {
                TextNode merged = new TextNode(((TextNode) last).getText() + text);
                nodes.set(nodes.size() - 1, merged);
                return;
            }
        }
        nodes.add(new TextNode(text));
    }

    private void nextToken() {
        this.currentToken = scanner.next();
    }

    // --- Tokenizer / Scanner ---

    private enum TokenType {
        Dollar,
        Colon,
        Comma,
        CurlyOpen,
        CurlyClose,
        Pipe,
        Int,
        VariableName,
        Text,
        EOF
    }

    private static class Token {
        final TokenType type;
        final String rawText;
        final int intValue;

        Token(TokenType type, String rawText) {
            this(type, rawText, 0);
        }

        Token(TokenType type, String rawText, int intValue) {
            this.type = type;
            this.rawText = rawText;
            this.intValue = intValue;
        }

        @NonNull
        @Override
        public String toString() {
            return type + "(" + rawText + ")";
        }
    }

    private static class Scanner {
        private final String value;
        private final int len;
        private int pos = 0;
        private boolean inChoice = false;

        Scanner(@NonNull String value) {
            this.value = value;
            this.len = value.length();
        }

        void setInChoice(boolean inChoice) {
            this.inChoice = inChoice;
        }

        @NonNull
        Token next() {
            if (pos >= len) {
                return new Token(TokenType.EOF, "");
            }

            char ch = value.charAt(pos);

            // Escaped character sequence: \
            if (ch == '\\') {
                if (pos + 1 < len) {
                    char nextChar = value.charAt(pos + 1);
                    if (inChoice) {
                        if (nextChar == '\\' || nextChar == '|' || nextChar == ',') {
                            pos += 2;
                            return new Token(TokenType.Text, String.valueOf(nextChar));
                        }
                    } else {
                        if (nextChar == '\\' || nextChar == '$' || nextChar == '}' || nextChar == '{') {
                            pos += 2;
                            return new Token(TokenType.Text, String.valueOf(nextChar));
                        }
                    }
                }
                pos++;
                return new Token(TokenType.Text, "\\");
            }

            if (ch == '$') {
                pos++;
                return new Token(TokenType.Dollar, "$");
            }

            if (ch == '{') {
                pos++;
                return new Token(TokenType.CurlyOpen, "{");
            }

            if (ch == '}') {
                pos++;
                return new Token(TokenType.CurlyClose, "}");
            }

            if (ch == ':') {
                pos++;
                return new Token(TokenType.Colon, ":");
            }

            if (ch == ',') {
                pos++;
                return new Token(TokenType.Comma, ",");
            }

            if (ch == '|') {
                pos++;
                return new Token(TokenType.Pipe, "|");
            }

            // Numeric integer
            if (isDigit(ch)) {
                int start = pos;
                while (pos < len && isDigit(value.charAt(pos))) {
                    pos++;
                }
                String numStr = value.substring(start, pos);
                int intVal = 0;
                try {
                    intVal = Integer.parseInt(numStr);
                } catch (NumberFormatException ignored) {
                }
                return new Token(TokenType.Int, numStr, intVal);
            }

            // Identifier / Variable name: [a-zA-Z_][a-zA-Z0-9_]*
            if (isVariableStart(ch)) {
                int start = pos;
                while (pos < len && isVariablePart(value.charAt(pos))) {
                    pos++;
                }
                return new Token(TokenType.VariableName, value.substring(start, pos));
            }

            // Plain text accumulator
            int start = pos;
            while (pos < len) {
                char c = value.charAt(pos);
                if (c == '\\' || c == '$' || c == '{' || c == '}' || c == ':' || c == ',' || c == '|'
                        || isDigit(c) || isVariableStart(c)) {
                    break;
                }
                pos++;
            }
            return new Token(TokenType.Text, value.substring(start, pos));
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private static boolean isVariableStart(char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
        }

        private static boolean isVariablePart(char c) {
            return isVariableStart(c) || isDigit(c);
        }
    }
}

