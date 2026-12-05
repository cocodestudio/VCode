package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.cocode.vcode.ide.core.service.TextSnapshot;

public class SymbolExtractorTest {

    @Test
    public void testExtractJsSymbols() {
        String js = "function myFunc(a, b) { }\n" +
                    "class MyClass { constructor() {} myMethod() {} }\n" +
                    "const myVar = 10;\n" +
                    "const myArrow = async (c) => {}";
                    
        TextSnapshot doc = new TextSnapshot("/test.js", 1, "javascript", js);
        List<SymbolEntry> symbols = SymbolExtractor.extractSymbols(doc);
        
        // We expect at least: myFunc, MyClass, myMethod, myVar, myArrow
        boolean foundFunc = false;
        boolean foundClass = false;
        boolean foundMethod = false;
        boolean foundVar = false;
        boolean foundArrow = false;
        
        for (SymbolEntry se : symbols) {
            if ("myFunc".equals(se.name)) foundFunc = true;
            if ("MyClass".equals(se.name)) foundClass = true;
            if ("myMethod".equals(se.name)) foundMethod = true;
            if ("myVar".equals(se.name)) foundVar = true;
            if ("myArrow".equals(se.name)) foundArrow = true;
        }
        
        assertTrue("Should extract myFunc", foundFunc);
        assertTrue("Should extract MyClass", foundClass);
        assertTrue("Should extract myMethod", foundMethod);
        assertTrue("Should extract myVar", foundVar);
        assertTrue("Should extract myArrow", foundArrow);
    }

    @Test
    public void testExtractCssSymbols() {
        String css = ".my-class { color: red; }\n#my-id { width: 100px; }";
        TextSnapshot doc = new TextSnapshot("/test.css", 1, "css", css);
        List<SymbolEntry> symbols = SymbolExtractor.extractSymbols(doc);
        
        boolean foundClass = false;
        boolean foundId = false;
        
        for (SymbolEntry se : symbols) {
            if (".my-class".equals(se.name) && se.kind == SymbolEntry.KIND_CSS_CLASS) foundClass = true;
            if ("#my-id".equals(se.name) && se.kind == SymbolEntry.KIND_CSS_ID) foundId = true;
        }
        
        assertTrue("Should extract .my-class", foundClass);
        assertTrue("Should extract #my-id", foundId);
    }

    @Test
    public void testExtractHtmlSymbols() {
        String html = "<div id=\"container\" class=\"wrapper main\"></div>";
        TextSnapshot doc = new TextSnapshot("/test.html", 1, "html", html);
        List<SymbolEntry> symbols = SymbolExtractor.extractSymbols(doc);
        
        boolean foundId = false;
        boolean foundWrapper = false;
        boolean foundMain = false;
        
        for (SymbolEntry se : symbols) {
            if ("container".equals(se.name) && se.kind == SymbolEntry.KIND_HTML_ID) foundId = true;
            if ("wrapper".equals(se.name) && se.kind == SymbolEntry.KIND_CSS_CLASS) foundWrapper = true;
            if ("main".equals(se.name) && se.kind == SymbolEntry.KIND_CSS_CLASS) foundMain = true;
        }
        
        assertTrue("Should extract id container", foundId);
        assertTrue("Should extract class wrapper", foundWrapper);
        assertTrue("Should extract class main", foundMain);
    }

    @Test
    public void testExtractIndexEntriesForJsTsAndHtmlScripts() {
        String js = "export function exportedFn() {}\n" +
                "export const EXPORTED_CONST = 42;\n" +
                "function rootHelper() { const localOnly = 1; }\n" +
                "class RootService {}\n" +
                "const ROOT_CONST = 'a';\n" +
                "let rootLet = 'b';\n" +
                "var rootVar = 'c';\n" +
                "module.exports = { commonJsExport };\n";

        List<IndexSymbolEntry> jsEntries = SymbolExtractor.extractIndexEntries("src/app.js", js, "src/app.js", 1);
        Set<String> jsKeys = new HashSet<>();
        for (IndexSymbolEntry entry : jsEntries) {
            jsKeys.add(entry.getKey());
        }

        assertTrue(jsKeys.contains("js:export:exportedfn#src/app.js"));
        assertTrue(jsKeys.contains("js:export:exported_const#src/app.js"));
        assertTrue(jsKeys.contains("js:export:commonjsexport#src/app.js"));
        assertTrue(jsKeys.contains("js:sym:roothelper#src/app.js"));
        assertTrue(jsKeys.contains("js:sym:rootservice#src/app.js"));
        assertTrue(jsKeys.contains("js:sym:root_const#src/app.js"));
        assertTrue(jsKeys.contains("js:sym:rootlet#src/app.js"));
        assertTrue(jsKeys.contains("js:sym:rootvar#src/app.js"));
        assertFalse("Function-local variables must not be extracted as root globals",
                jsKeys.contains("js:sym:localonly#src/app.js"));

        // TypeScript top-level declarations
        String ts = "export function buildClient(): void {}\n" +
                "const TS_VERSION = 5;\n" +
                "class TsWorker {}\n";
        List<IndexSymbolEntry> tsEntries = SymbolExtractor.extractIndexEntries("src/client.ts", ts, "src/client.ts", 2);
        Set<String> tsKeys = new HashSet<>();
        for (IndexSymbolEntry entry : tsEntries) {
            tsKeys.add(entry.getKey());
        }
        assertTrue(tsKeys.contains("js:export:buildclient#src/client.ts"));
        assertTrue(tsKeys.contains("js:sym:ts_version#src/client.ts"));
        assertTrue(tsKeys.contains("js:sym:tsworker#src/client.ts"));

        // HTML IDs, CSS classes, and inline <script> blocks
        String html = "<!DOCTYPE html>\n" +
                "<html><body>\n" +
                "<div id=\"hero-banner\" class=\"card featured\"></div>\n" +
                "<script>\n" +
                "  function initPage() {}\n" +
                "  const PAGE_READY = true;\n" +
                "</script>\n" +
                "</body></html>";

        List<IndexSymbolEntry> htmlEntries = SymbolExtractor.extractIndexEntries("index.html", html, "index.html", 3);
        Set<String> htmlKeys = new HashSet<>();
        for (IndexSymbolEntry entry : htmlEntries) {
            htmlKeys.add(entry.getKey());
        }
        assertTrue(htmlKeys.contains("html:id:hero-banner#index.html"));
        assertTrue(htmlKeys.contains("css:class:card#index.html"));
        assertTrue(htmlKeys.contains("css:class:featured#index.html"));
        assertTrue(htmlKeys.contains("js:sym:initpage#index.html"));
        assertTrue(htmlKeys.contains("js:sym:page_ready#index.html"));

        List<SymbolEntry> htmlDocSymbols = SymbolExtractor.extractSymbols(new TextSnapshot("file:///index.html", 1, "html", html));
        boolean foundInlineScriptFn = false;
        for (SymbolEntry s : htmlDocSymbols) {
            if ("initPage".equals(s.name)) {
                foundInlineScriptFn = true;
                break;
            }
        }
        assertTrue("extractSymbols should also extract inline <script> declarations", foundInlineScriptFn);

        String css = ".btn-primary { color: #fff; }\n#main-header { display: flex; }";
        List<IndexSymbolEntry> cssEntries = SymbolExtractor.extractIndexEntries("styles/main.css", css, "styles/main.css", 4);
        Set<String> cssKeys = new HashSet<>();
        for (IndexSymbolEntry entry : cssEntries) {
            cssKeys.add(entry.getKey());
        }
        assertTrue(cssKeys.contains("css:class:btn-primary#styles/main.css"));
    }
}
