package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.ProblemCode;
import com.cocode.vcode.ide.core.diagnostic.analyzers.SyntaxMessageFormatter;
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.diagnostic.util.LinterUtils;
import com.cocode.vcode.ide.core.model.Problem;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AST-based linter for CSS.
 * Operates on {@link CssSyntaxTree} and {@link CssTokenStream} to validate
 * rules, selectors, properties, values, color formats, and syntax.
 */
public class CssLinter {

    private static final Set<String> CSS_SYSTEM_COLORS = new HashSet<>(java.util.Arrays.asList(
            "canvas", "canvastext", "linktext", "visitedtext", "activetext",
            "buttonface", "buttontext", "buttonborder", "field", "fieldtext",
            "highlight", "highlighttext", "selecteditem", "selecteditemtext",
            "mark", "marktext", "graytext", "accentcolor", "accentcolortext"
    ));

    private static final Set<String> CSS_GLOBAL_VALUES = new HashSet<>(java.util.Arrays.asList(
            "inherit", "initial", "unset", "revert", "revert-layer"
    ));

    private static final Set<String> BORDER_STYLES = new HashSet<>(java.util.Arrays.asList(
            "none", "hidden", "dotted", "dashed", "solid", "double", "groove", "ridge", "inset", "outset"
    ));

    public static List<String> splitParenAwareTokens(String s) {
        List<String> tokens = new ArrayList<>();
        if (s == null || s.isEmpty()) return tokens;
        int len = s.length();
        int start = 0;
        int parenDepth = 0;
        int bracketDepth = 0;
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < len) {
                i++; // skip escaped char
                continue;
            }
            if (c == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (c == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (!inSingleQuote && !inDoubleQuote) {
                if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                else if (Character.isWhitespace(c) && parenDepth == 0 && bracketDepth == 0) {
                    if (i > start) {
                        String token = s.substring(start, i).trim();
                        if (!token.isEmpty()) tokens.add(token);
                    }
                    start = i + 1;
                }
            }
        }
        if (start < len) {
            String token = s.substring(start).trim();
            if (!token.isEmpty()) tokens.add(token);
        }
        return tokens;
    }

    public static boolean isValidHexColor(String text) {
        if (text == null || !text.startsWith("#")) return false;
        int len = text.length();
        if (len != 4 && len != 5 && len != 7 && len != 9) return false;
        for (int i = 1; i < len; i++) {
            char c = text.charAt(i);
            boolean isHex = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!isHex) return false;
        }
        return true;
    }

    private static boolean isSingleColor(String lo) {
        if (lo == null || lo.isEmpty()) return false;
        if (CSS_GLOBAL_VALUES.contains(lo)) return true;
        if ("transparent".equals(lo) || "currentcolor".equals(lo)) return true;
        if (CSS_SYSTEM_COLORS.contains(lo)) return true;
        if (isValidHexColor(lo) || lo.startsWith("rgb(") || lo.startsWith("rgba(")
                || lo.startsWith("hsl(") || lo.startsWith("hsla(") || lo.startsWith("oklch(")
                || lo.startsWith("oklab(") || lo.startsWith("lch(") || lo.startsWith("lab(")
                || lo.startsWith("color(") || lo.startsWith("color-mix(") || lo.startsWith("var(")
                || lo.startsWith("light-dark(") || lo.startsWith("hwb(") || lo.startsWith("env(")) {
            return true;
        }
        return KnownElements.CSS_NAMED_COLORS.contains(lo);
    }

    private static boolean isValidColor(String v, String prop) {
        if (v == null || v.isEmpty()) return true;
        String lo = v.toLowerCase().trim();
        if (CSS_GLOBAL_VALUES.contains(lo)) return true;
        if ("outline-color".equals(prop) && ("invert".equals(lo) || "auto".equals(lo))) return true;
        if (("caret-color".equals(prop) || "accent-color".equals(prop)) && "auto".equals(lo))
            return true;
        if ("scrollbar-color".equals(prop)) {
            if ("auto".equals(lo) || "none".equals(lo)) return true;
            List<String> tokens = splitParenAwareTokens(lo);
            if (tokens.size() == 2) {
                return isSingleColor(tokens.get(0)) && isSingleColor(tokens.get(1));
            }
            return false;
        }
        if ("border-color".equals(prop)) {
            List<String> tokens = splitParenAwareTokens(lo);
            if (tokens.isEmpty() || tokens.size() > 4) return false;
            for (String token : tokens) {
                if (!isSingleColor(token)) return false;
            }
            return true;
        }
        return isSingleColor(lo);
    }

    private static boolean isBorderStyle(String token, String prop) {
        if (BORDER_STYLES.contains(token)) return true;
        return "outline".equals(prop) && "auto".equals(token);
    }

    private static boolean isBorderWidth(String token) {
        if ("thin".equals(token) || "medium".equals(token) || "thick".equals(token) || "0".equals(token))
            return true;
        if (token.startsWith("calc(") || token.startsWith("clamp(") || token.startsWith("min(") || token.startsWith("max("))
            return true;
        int i = 0;
        int len = token.length();
        while (i < len && (Character.isDigit(token.charAt(i)) || token.charAt(i) == '.')) {
            i++;
        }
        if (i > 0 && i < len) {
            String unit = token.substring(i);
            return "px".equals(unit) || "em".equals(unit) || "rem".equals(unit)
                    || "pt".equals(unit) || "vw".equals(unit) || "vh".equals(unit)
                    || "vmin".equals(unit) || "vmax".equals(unit) || "%".equals(unit)
                    || "ch".equals(unit) || "ex".equals(unit) || "cm".equals(unit)
                    || "mm".equals(unit) || "in".equals(unit) || "pc".equals(unit)
                    || "cqi".equals(unit) || "cqw".equals(unit);
        }
        return false;
    }

    private static boolean isBorderShorthandValid(String v, String prop) {
        if (v == null || v.isEmpty()) return true;
        String lo = v.toLowerCase().trim();
        if (CSS_GLOBAL_VALUES.contains(lo)) return true;
        if ("none".equals(lo) || "0".equals(lo) || "hidden".equals(lo)) return true;

        List<String> tokens = splitParenAwareTokens(lo);
        if (tokens.isEmpty() || tokens.size() > 3) return false;

        boolean hasWidth = false;
        boolean hasStyle = false;
        boolean hasColor = false;

        for (String token : tokens) {
            if (!hasStyle && isBorderStyle(token, prop)) {
                hasStyle = true;
            } else if (!hasWidth && isBorderWidth(token)) {
                hasWidth = true;
            } else if (!hasColor && isSingleColor(token)) {
                hasColor = true;
            } else {
                return false;
            }
        }
        return true;
    }

    private static Map<String, int[]> collectDeclaredCustomProperties(CssSyntaxTree tree, String text) {
        Map<String, int[]> map = new LinkedHashMap<>();
        if (tree == null) return map;
        int count = tree.nodeCount;
        for (int i = 1; i < count; i++) {
            if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY) {
                String name = tree.nodeName[i];
                if (name != null && name.startsWith("--")) {
                    int start = tree.nodeStart[i];
                    int line = LinterUtils.getLine(text, start);
                    int col = LinterUtils.getColumn(text, start);
                    map.put(name, new int[]{line, col});
                }
            }
        }
        return map;
    }


    public static List<Problem> analyze(File file, String text) {
        if (text == null || text.trim().isEmpty()) return new ArrayList<>();
        CssTokenStream tokens = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(tokens, text);
        return analyze(file, text, tree, tokens);
    }

    public static List<Problem> analyze(File file, String text, CssSyntaxTree tree, CssTokenStream tokens) {
        if (text == null || text.trim().isEmpty()) return new ArrayList<>();
        List<Problem> problems = new ArrayList<>();

        int mode = com.cocode.vcode.ide.core.language.base.ParseModeGate.selectByLineCount(text);
        if (mode == com.cocode.vcode.ide.core.language.js.ParseResult.MODE_TOKENIZE_ONLY) {
            return problems;
        }

        if (tree == null || tree.nodeCount <= 1) {
            return problems;
        }

        boolean pastFirstRule = false;
        Map<String, int[]> declaredVars = collectDeclaredCustomProperties(tree, text);
        Set<String> usedVars = new HashSet<>();

        int nodeCount = tree.nodeCount;
        for (int i = 1; i < nodeCount; i++) {
            int type = tree.nodeType[i];
            int start = tree.nodeStart[i];
            int end = tree.nodeEnd[i];
            int length = Math.max(1, end - start);

            if (type == CssSyntaxTree.N_ERROR) {
                int line = LinterUtils.getLine(text, start);
                int col = LinterUtils.getColumn(text, start);
                String msg = tree.nodeName[i];
                if (msg == null || msg.isEmpty() || msg.startsWith("Syntax error")) {
                    msg = SyntaxMessageFormatter.formatFromOffsets("css", text, start, end);
                }
                problems.add(new Problem(file, line, col, length, msg, Problem.Severity.ERROR, ProblemCode.SYNTAX_ERROR));
                continue;
            }

            if (type == CssSyntaxTree.N_RULE || type == CssSyntaxTree.N_AT_RULE) {
                int selectorChild = 0;
                int child = tree.nodeChild[i];
                int declCount = 0;
                int nestedRuleCount = 0;

                // Scan children to locate selector and count declarations/nested rules
                int childScanLoop = 0;
                while (child > 0 && child < tree.nodeCount && ++childScanLoop <= tree.nodeCount) {
                    int cType = tree.nodeType[child];
                    if (cType == CssSyntaxTree.N_SELECTOR && selectorChild == 0) {
                        selectorChild = child;
                    } else if (cType == CssSyntaxTree.N_DECLARATION) {
                        declCount++;
                    } else if (cType == CssSyntaxTree.N_RULE || cType == CssSyntaxTree.N_AT_RULE) {
                        nestedRuleCount++;
                    }
                    child = tree.nodeSibling[child];
                }

                String selector = selectorChild != 0 ? tree.nodeName[selectorChild] : null;
                if (selector != null) {
                    int selStart = tree.nodeStart[selectorChild];
                    int selLine = LinterUtils.getLine(text, selStart);
                    int selCol = LinterUtils.getColumn(text, selStart);
                    int selLen = Math.max(1, tree.nodeEnd[selectorChild] - selStart);

                    // @media breakpoint in px
                    if (selector.startsWith("@media") && hasPixelValue(selector)) {
                        problems.add(new Problem(file, selLine, selCol, selLen,
                                "'@media' breakpoint in 'px': consider 'em' or 'rem' for accessibility scaling",
                                Problem.Severity.INFO,
                                ProblemCode.CSS_MEDIA_PX_UNIT));
                    }

                    // ID selector check
                    if (selector.contains("#") && !selector.startsWith("@") && !isInsideSpecialAtRule(tree, i)) {
                        problems.add(new Problem(file, selLine, selCol, selLen,
                                "Avoid using ID selectors ('#id') for styling: prefer class selectors",
                                Problem.Severity.INFO,
                                ProblemCode.CSS_ID_SELECTOR));
                    }

                    // Overly specific selector
                    if (selectorSpecificityTooHigh(selector)) {
                        problems.add(new Problem(file, selLine, selCol, selLen,
                                "Overly specific selector '" + selector + "': hard to override, prefer simpler class selectors",
                                Problem.Severity.WARNING,
                                ProblemCode.SYNTAX_ERROR));
                    }

                    // @import order
                    if (selector.startsWith("@import")) {
                        if (pastFirstRule) {
                            problems.add(new Problem(file, selLine, selCol, selLen,
                                    "'@import' must appear before all other rules",
                                    Problem.Severity.ERROR,
                                    ProblemCode.SYNTAX_ERROR));
                        }
                    } else if (!selector.startsWith("@") && !selector.isEmpty()) {
                        pastFirstRule = true;
                    }

                    // Empty rule check
                    if (type == CssSyntaxTree.N_RULE && declCount == 0 && nestedRuleCount == 0 && !selector.isEmpty() && !selector.startsWith("@")) {
                        problems.add(new Problem(file, selLine, selCol, selLen,
                                "Empty rule for selector '" + selector + "': remove or add declarations",
                                Problem.Severity.WARNING,
                                ProblemCode.CSS_EMPTY_RULE));
                    }
                }

                // Per-block declaration tracking
                Map<String, Integer> propsInBlock = new LinkedHashMap<>();
                Map<String, Integer> propLineInBlock = new LinkedHashMap<>();
                Set<String> vendorPropsInBlock = new HashSet<>();
                boolean blockHasColor = false;
                boolean blockHasBgColor = false;
                boolean blockHasFlex = false;
                boolean blockHasGrid = false;
                boolean blockHasGap = false;
                boolean blockHasMarginLeftAuto = false;
                boolean blockHasMarginRightAuto = false;

                child = tree.nodeChild[i];
                int childDeclLoop = 0;
                while (child > 0 && child < tree.nodeCount && ++childDeclLoop <= tree.nodeCount) {
                    if (tree.nodeType[child] == CssSyntaxTree.N_DECLARATION) {
                        int declChild = tree.nodeChild[child];
                        int propNode = 0;
                        int valNode = 0;

                        int declLoop = 0;
                        while (declChild > 0 && declChild < tree.nodeCount && ++declLoop <= tree.nodeCount) {
                            if (tree.nodeType[declChild] == CssSyntaxTree.N_PROPERTY) {
                                propNode = declChild;
                            } else if (tree.nodeType[declChild] == CssSyntaxTree.N_VALUE) {
                                valNode = declChild;
                            }
                            declChild = tree.nodeSibling[declChild];
                        }

                        if (propNode != 0) {
                            String prop = tree.nodeName[propNode];
                            String value = valNode != 0 ? tree.nodeValue[valNode] : "";
                            int propStart = tree.nodeStart[propNode];
                            int propLine = LinterUtils.getLine(text, propStart);
                            int propCol = LinterUtils.getColumn(text, propStart);
                            int propLen = Math.max(1, tree.nodeEnd[propNode] - propStart);

                            int vStart = valNode != 0 ? tree.nodeStart[valNode] : -1;
                            int vEnd = valNode != 0 ? tree.nodeEnd[valNode] : -1;

                            processDeclaration(file, text, prop, value, propLine, propCol, propLen,
                                    vStart, vEnd,
                                    propsInBlock, propLineInBlock, vendorPropsInBlock,
                                    declaredVars, usedVars, problems);

                            // Update block flags
                            String pLo = prop != null ? prop.toLowerCase() : "";
                            String vLo = value != null ? value.toLowerCase() : "";

                            if ("color".equals(pLo)) blockHasColor = true;
                            if ("background-color".equals(pLo)) blockHasBgColor = true;
                            if ("display".equals(pLo) && vLo.contains("flex")) blockHasFlex = true;
                            if ("display".equals(pLo) && vLo.contains("grid")) blockHasGrid = true;
                            if ("gap".equals(pLo) || "row-gap".equals(pLo) || "column-gap".equals(pLo))
                                blockHasGap = true;
                            if ("margin-left".equals(pLo) && "auto".equals(vLo))
                                blockHasMarginLeftAuto = true;
                            if ("margin-right".equals(pLo) && "auto".equals(vLo))
                                blockHasMarginRightAuto = true;
                        }
                    }
                    child = tree.nodeSibling[child];
                }

                int ruleLine = LinterUtils.getLine(text, start);

                // Vendor prefix check
                for (Map.Entry<String, String> vpe : KnownElements.VENDOR_PREFIX_NEEDED.entrySet()) {
                    String prop = vpe.getKey();
                    String vendor = vpe.getValue();
                    if (propsInBlock.containsKey(prop) && !vendorPropsInBlock.contains(vendor)) {
                        int pline = propsInBlock.get(prop);
                        problems.add(new Problem(file, pline, 1, prop.length(),
                                "'" + prop + "' may need '" + vendor + "' for broader browser support",
                                Problem.Severity.INFO,
                                ProblemCode.CSS_VENDOR_PREFIX_NEEDED));
                    }
                }

                // Color without background-color and vice versa (scoped to root/body/html selectors)
                if (selector != null && (selector.equals("body") || selector.equals("html") || selector.equals(":root"))) {
                    if (blockHasColor && !blockHasBgColor) {
                        problems.add(new Problem(file, ruleLine, 1, 5,
                                "'color' is set without 'background-color': may cause readability issues on some themes",
                                Problem.Severity.INFO,
                                ProblemCode.CSS_MISSING_BG_OR_COLOR));
                    }
                    if (blockHasBgColor && !blockHasColor) {
                        problems.add(new Problem(file, ruleLine, 1, 16,
                                "'background-color' is set without 'color': may cause readability issues on some themes",
                                Problem.Severity.INFO,
                                ProblemCode.CSS_MISSING_BG_OR_COLOR));
                    }
                }

                // Flex/grid without gap
                if ((blockHasFlex || blockHasGrid) && !blockHasGap) {
                    problems.add(new Problem(file, ruleLine, 1, 7,
                            "No 'gap' property in flex/grid rule: consider 'gap' instead of margin-based spacing",
                            Problem.Severity.INFO,
                            ProblemCode.CSS_MISSING_GAP));
                }

                // Margin auto without shorthand
                if (blockHasMarginLeftAuto && blockHasMarginRightAuto) {
                    int targetLine = propLineInBlock.containsKey("margin-left")
                            ? propLineInBlock.get("margin-left")
                            : ruleLine;
                    problems.add(new Problem(file, targetLine, 1, 11,
                            "Consider 'margin: 0 auto' or flexbox centering instead of separate margin declarations",
                            Problem.Severity.INFO,
                            ProblemCode.CSS_MARGIN_AUTO_SHORTHAND));
                }
            }
        }

        // CSS variable unused check
        for (Map.Entry<String, int[]> entry : declaredVars.entrySet()) {
            String varName = entry.getKey();
            if (!usedVars.contains(varName)) {
                int[] loc = entry.getValue();
                problems.add(new Problem(file, loc[0], loc[1], varName.length(),
                        "CSS variable '" + varName + "' is declared but never used in this file",
                        Problem.Severity.INFO,
                        ProblemCode.CSS_VAR_UNUSED));
            }
        }

        // Shortenable hex colors check
        checkShortenableHexTokens(file, text, tree, problems);

        return problems;
    }

    private static void processDeclaration(File file, String text, String prop, String value,
                                           int propLine, int propCol, int propLen,
                                           int valStart, int valEnd,
                                           Map<String, Integer> propsInBlock, Map<String, Integer> propLineInBlock,
                                           Set<String> vendorPropsInBlock,
                                           Map<String, int[]> declaredVars, Set<String> usedVars,
                                           List<Problem> problems) {
        if (prop == null || prop.isEmpty()) return;
        String pLo = prop.toLowerCase();

        // Unknown property check
        if (!prop.startsWith("--") && !prop.startsWith("-webkit-") && !prop.startsWith("-moz-")
                && !prop.startsWith("-ms-") && !prop.startsWith("-o-")) {
            if ("clip".equals(pLo)) {
                problems.add(new Problem(file, propLine, propCol, propLen,
                        "'clip' is deprecated — use 'clip-path' instead",
                        Problem.Severity.WARNING,
                        ProblemCode.CSS_DEPRECATED_PROPERTY));
            } else if ("zoom".equals(pLo)) {
                problems.add(new Problem(file, propLine, propCol, propLen,
                        "'zoom' is deprecated — use 'transform: scale()' instead",
                        Problem.Severity.WARNING,
                        ProblemCode.CSS_DEPRECATED_PROPERTY));
            } else if (!KnownElements.VALID_CSS_PROPERTIES.contains(pLo) && StaticCompletionLoader.getCssProperty(prop) == null) {
                problems.add(new Problem(file, propLine, propCol, propLen,
                        "Unknown CSS property '" + prop + "': not a standard CSS property",
                        Problem.Severity.WARNING,
                        com.cocode.vcode.ide.core.diagnostic.ProblemCode.CSS_UNKNOWN_PROPERTY));
            }
        } else if (prop.startsWith("-")) {
            vendorPropsInBlock.add(prop);
        }

        // Duplicate property in same rule
        if (propsInBlock.containsKey(prop)) {
            int firstLine = propsInBlock.get(prop);
            problems.add(new Problem(file, propLine, propCol, propLen,
                    "Duplicate property '" + prop + "' in same rule (also on line " + firstLine + ")",
                    Problem.Severity.WARNING,
                    ProblemCode.CSS_DUPLICATE_PROPERTY));
        } else {
            propsInBlock.put(prop, propLine);
            propLineInBlock.put(prop, propLine);
        }

        if (value == null) return;
        String valTrimmed = value.trim();

        // Calculate value coordinates
        int valActualStart = valStart >= 0 ? valStart : 0;
        if (valStart >= 0 && valEnd > valStart && text != null) {
            while (valActualStart < valEnd && Character.isWhitespace(text.charAt(valActualStart))) {
                valActualStart++;
            }
        }
        int valLen = !valTrimmed.isEmpty() ? valTrimmed.length() : Math.max(1, valEnd - valStart);
        int valLine = (text != null && valStart >= 0) ? LinterUtils.getLine(text, valActualStart) : propLine;
        int valCol = (text != null && valStart >= 0) ? LinterUtils.getColumn(text, valActualStart) : propCol;

        // Track CSS variables
        if (prop.startsWith("--")) {
            if (!declaredVars.containsKey(prop)) {
                declaredVars.put(prop, new int[]{propLine, propCol});
            }
        }
        if (valTrimmed.contains("var(")) {
            extractVarUsages(valTrimmed, usedVars);
        }

        // !important warning
        if (valTrimmed.contains("!important")) {
            int impIdx = (text != null && valStart >= 0) ? text.indexOf("!important", valStart) : -1;
            int impLine = impIdx != -1 ? LinterUtils.getLine(text, impIdx) : valLine;
            int impCol = impIdx != -1 ? LinterUtils.getColumn(text, impIdx) : valCol;
            problems.add(new Problem(file, impLine, impCol, 10,
                    "'!important' on '" + prop + "': overrides cascade, makes maintenance difficult",
                    Problem.Severity.WARNING,
                    ProblemCode.CSS_IMPORTANT_USAGE));
        }

        // 0px warning
        if (hasZeroPx(valTrimmed)) {
            int zIdx = (text != null && valStart >= 0) ? findZeroPxOffset(text, valStart, valEnd) : -1;
            int zLine = zIdx != -1 ? LinterUtils.getLine(text, zIdx) : valLine;
            int zCol = zIdx != -1 ? LinterUtils.getColumn(text, zIdx) : valCol;
            problems.add(new Problem(file, zLine, zCol, 3,
                    "'0px' — units are unnecessary on zero values, use '0'",
                    Problem.Severity.INFO,
                    ProblemCode.CSS_ZERO_UNIT));
        }

        // pt unit warning
        if (hasPtUnit(valTrimmed)) {
            int ptIdx = (text != null && valStart >= 0) ? text.indexOf("pt", valStart) : -1;
            int numStart = ptIdx;
            if (text != null && ptIdx > 0) {
                while (numStart > valStart && (Character.isDigit(text.charAt(numStart - 1)) || text.charAt(numStart - 1) == '.')) {
                    numStart--;
                }
            }
            int ptLine = ptIdx != -1 ? LinterUtils.getLine(text, numStart) : valLine;
            int ptCol = ptIdx != -1 ? LinterUtils.getColumn(text, numStart) : valCol;
            int ptLen = ptIdx != -1 ? (ptIdx + 2 - numStart) : valLen;
            problems.add(new Problem(file, ptLine, ptCol, ptLen,
                    "Avoid using 'pt' units for screen layouts: prefer 'px', 'em', or 'rem'",
                    Problem.Severity.INFO,
                    ProblemCode.CSS_PT_UNIT));
        }

        // var() without fallback warning (only for variables not declared in stylesheet)
        if (hasVarWithoutFallback(valTrimmed, declaredVars.keySet())) {
            int varIdx = (text != null && valStart >= 0) ? text.indexOf("var(", valStart) : -1;
            int varEnd = (text != null && varIdx != -1) ? text.indexOf(")", varIdx) : -1;
            int varLine = varIdx != -1 ? LinterUtils.getLine(text, varIdx) : valLine;
            int varCol = varIdx != -1 ? LinterUtils.getColumn(text, varIdx) : valCol;
            int varLen = (varIdx != -1 && varEnd != -1) ? (varEnd + 1 - varIdx) : valLen;
            problems.add(new Problem(file, varLine, varCol, varLen,
                    "CSS variable in '" + prop + "' used without a fallback value",
                    Problem.Severity.INFO,
                    ProblemCode.CSS_VAR_NO_FALLBACK));
        }

        // Hex color & shorthand validation
        String valWithoutImportant = valTrimmed.replaceAll("(?i)\\s*!\\s*important\\s*$", "").trim();
        boolean hasInvalidHex = false;
        if (!valWithoutImportant.isEmpty()) {
            List<String> declTokens = splitParenAwareTokens(valWithoutImportant);
            for (String token : declTokens) {
                if (token.startsWith("#") && !isValidHexColor(token)) {
                    hasInvalidHex = true;
                    int hexIdx = (text != null && valStart >= 0) ? text.indexOf(token, valStart) : -1;
                    int line = hexIdx != -1 ? LinterUtils.getLine(text, hexIdx) : valLine;
                    int col = hexIdx != -1 ? LinterUtils.getColumn(text, hexIdx) : valCol;
                    problems.add(new Problem(file, line, col, token.length(),
                            "Invalid hexadecimal color '" + token + "'. Hex colors must have 3, 4, 6, or 8 hex digits.",
                            Problem.Severity.ERROR,
                            ProblemCode.CSS_INVALID_HEX_COLOR));
                }
            }
            if (!hasInvalidHex) {
                if (KnownElements.isPureColorProperty(pLo) || KnownElements.isMultiColorProperty(pLo)) {
                    if (!isValidColor(valWithoutImportant, pLo)) {
                        problems.add(new Problem(file, valLine, valCol, valWithoutImportant.length(),
                                "Invalid color value '" + valWithoutImportant + "' for '" + prop + "'",
                                Problem.Severity.ERROR,
                                ProblemCode.SYNTAX_ERROR));
                    }
                } else if (KnownElements.isBorderShorthandProperty(pLo)) {
                    if (!isBorderShorthandValid(valWithoutImportant, pLo)) {
                        problems.add(new Problem(file, valLine, valCol, valWithoutImportant.length(),
                                "Invalid border value '" + valWithoutImportant + "' for '" + prop + "'",
                                Problem.Severity.ERROR,
                                ProblemCode.SYNTAX_ERROR));
                    }
                }
            }
        }

        // Shorthand / longhand ordering (warn only if shorthand overrides an earlier longhand)
        for (Map.Entry<String, Set<String>> entry : KnownElements.CSS_SHORTHAND_LONGHANDS.entrySet()) {
            String shorthand = entry.getKey();
            Set<String> longhands = entry.getValue();
            if (shorthand.equals(pLo)) {
                for (String lh : longhands) {
                    if (propLineInBlock.containsKey(lh)) {
                        int lhLine = propLineInBlock.get(lh);
                        problems.add(new Problem(file, propLine, propCol, propLen,
                                "'" + shorthand + "' overrides previously set '" + lh + "' on line " + lhLine,
                                Problem.Severity.WARNING,
                                ProblemCode.SYNTAX_ERROR));
                    }
                }
            }
        }
    }

    private static boolean hasPixelValue(String s) {
        if (s == null) return false;
        int idx = s.indexOf("px");
        while (idx > 0) {
            if (Character.isDigit(s.charAt(idx - 1))) return true;
            idx = s.indexOf("px", idx + 2);
        }
        return false;
    }

    private static boolean hasZeroPx(String s) {
        if (s == null) return false;
        int idx = s.indexOf("0px");
        while (idx >= 0) {
            boolean startBound = (idx == 0) || !Character.isLetterOrDigit(s.charAt(idx - 1));
            boolean endBound = (idx + 3 >= s.length()) || !Character.isLetterOrDigit(s.charAt(idx + 3));
            if (startBound && endBound) {
                if (!isInsideMathFunction(s, idx)) {
                    return true;
                }
            }
            idx = s.indexOf("0px", idx + 3);
        }
        return false;
    }

    private static int findZeroPxOffset(String text, int start, int end) {
        if (text == null || start < 0) return -1;
        int limit = Math.min(text.length(), Math.max(start, end));
        int idx = text.indexOf("0px", start);
        while (idx >= 0 && idx < limit) {
            boolean startBound = (idx == 0) || !Character.isLetterOrDigit(text.charAt(idx - 1));
            boolean endBound = (idx + 3 >= text.length()) || !Character.isLetterOrDigit(text.charAt(idx + 3));
            if (startBound && endBound && !isInsideMathFunction(text, idx)) {
                return idx;
            }
            idx = text.indexOf("0px", idx + 3);
        }
        return -1;
    }

    private static boolean isInsideMathFunction(String s, int pos) {
        int parenDepth = 0;
        for (int i = pos; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == ')') parenDepth++;
            else if (c == '(') {
                if (parenDepth > 0) {
                    parenDepth--;
                } else {
                    int idEnd = i;
                    int idStart = idEnd - 1;
                    while (idStart >= 0 && Character.isLetter(s.charAt(idStart))) {
                        idStart--;
                    }
                    String fn = s.substring(idStart + 1, idEnd).toLowerCase();
                    if ("calc".equals(fn) || "min".equals(fn) || "max".equals(fn) || "clamp".equals(fn)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasPtUnit(String s) {
        if (s == null) return false;
        int idx = s.indexOf("pt");
        while (idx > 0) {
            boolean isNumBefore = Character.isDigit(s.charAt(idx - 1));
            boolean endBound = (idx + 2 >= s.length()) || !Character.isLetterOrDigit(s.charAt(idx + 2));
            if (isNumBefore && endBound) return true;
            idx = s.indexOf("pt", idx + 2);
        }
        return false;
    }

    private static int findMatchingParen(String s, int openParenIdx) {
        int depth = 0;
        for (int i = openParenIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean hasFallbackComma(String inner) {
        int parenDepth = 0;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '(') parenDepth++;
            else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
            } else if (c == ',' && parenDepth == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasVarWithoutFallback(String s, Set<String> declaredVars) {
        if (s == null) return false;
        int start = s.indexOf("var(");
        while (start >= 0) {
            int openParen = start + 3;
            int close = findMatchingParen(s, openParen);
            if (close > openParen) {
                String inner = s.substring(openParen + 1, close);
                if (!hasFallbackComma(inner)) {
                    String varName = inner.trim();
                    if (declaredVars != null && declaredVars.contains(varName)) {
                        start = s.indexOf("var(", start + 4);
                        continue;
                    }
                    return true;
                }
            }
            start = s.indexOf("var(", start + 4);
        }
        return false;
    }

    private static void extractVarUsages(String s, Set<String> usedVars) {
        int start = s.indexOf("var(");
        while (start >= 0) {
            int openParen = start + 3;
            int close = findMatchingParen(s, openParen);
            if (close > openParen) {
                String inner = s.substring(openParen + 1, close).trim();
                int comma = -1;
                int parenDepth = 0;
                for (int i = 0; i < inner.length(); i++) {
                    char c = inner.charAt(i);
                    if (c == '(') parenDepth++;
                    else if (c == ')') {
                        if (parenDepth > 0) parenDepth--;
                    } else if (c == ',' && parenDepth == 0) {
                        comma = i;
                        break;
                    }
                }
                String varName = comma >= 0 ? inner.substring(0, comma).trim() : inner;
                if (varName.startsWith("--")) {
                    usedVars.add(varName);
                }
            }
            start = s.indexOf("var(", start + 4);
        }
    }

    private static boolean selectorSpecificityTooHigh(String selector) {
        if (selector == null || selector.isEmpty() || selector.startsWith("@")) return false;
        for (String group : selector.split(",")) {
            String cleaned = group.replaceAll("[>+~|]+", " ").trim();
            if (cleaned.isEmpty()) continue;
            String[] parts = cleaned.split("\\s+");
            if (parts.length > 3) return true;
        }
        return false;
    }

    private static boolean isInsideSpecialAtRule(CssSyntaxTree tree, int node) {
        int parent = tree.nodeParent[node];
        while (parent > 0 && parent < tree.nodeCount) {
            if (tree.nodeType[parent] == CssSyntaxTree.N_AT_RULE) {
                int child = tree.nodeChild[parent];
                int loop = 0;
                while (child > 0 && child < tree.nodeCount && ++loop <= tree.nodeCount) {
                    if (tree.nodeType[child] == CssSyntaxTree.N_SELECTOR) {
                        String sel = tree.nodeName[child];
                        if (sel != null && (sel.startsWith("@keyframes") || sel.startsWith("@font-face") || sel.startsWith("@-webkit-keyframes"))) {
                            return true;
                        }
                    }
                    child = tree.nodeSibling[child];
                }
            }
            parent = tree.nodeParent[parent];
        }
        return false;
    }

    private static void checkShortenableHexTokens(File file, String text, CssSyntaxTree tree, List<Problem> problems) {
        int nodeCount = tree.nodeCount;
        for (int i = 1; i < nodeCount; i++) {
            if (tree.nodeType[i] == CssSyntaxTree.N_VALUE) {
                String val = tree.nodeValue[i];
                if (val != null && val.contains("#")) {
                    int valStart = tree.nodeStart[i];
                    int hexIdx = val.indexOf('#');
                    while (hexIdx >= 0 && hexIdx + 6 < val.length()) {
                        String hex = val.substring(hexIdx + 1, hexIdx + 7);
                        if (isHex6(hex)) {
                            char r1 = hex.charAt(0), r2 = hex.charAt(1);
                            char g1 = hex.charAt(2), g2 = hex.charAt(3);
                            char b1 = hex.charAt(4), b2 = hex.charAt(5);
                            if (r1 == r2 && g1 == g2 && b1 == b2) {
                                String full = "#" + hex;
                                String shortHex = "#" + r1 + g1 + b1;
                                int absOffset = valStart + hexIdx;
                                int line = LinterUtils.getLine(text, absOffset);
                                int col = LinterUtils.getColumn(text, absOffset);
                                problems.add(new Problem(file, line, col, full.length(),
                                        "Color '" + full + "' can be shortened to '" + shortHex + "'",
                                        Problem.Severity.INFO,
                                        ProblemCode.CSS_HEX_SHORTENABLE));
                            }
                        }
                        hexIdx = val.indexOf('#', hexIdx + 7);
                    }
                }
            }
        }
    }

    private static boolean isHex6(String s) {
        if (s == null || s.length() != 6) return false;
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            boolean isHexChar = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!isHexChar) return false;
        }
        return true;
    }
}
