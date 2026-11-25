package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying interactive TextMate snippet completions for JavaScript member (dot) access.
 */
public class JsDotMemberSnippetTest extends BaseJsAstTest {

    private CompletionItem findItem(List<CompletionItem> items, String label) {
        if (items == null) return null;
        for (CompletionItem item : items) {
            if (label.equals(item.getLabel())) {
                return item;
            }
        }
        return null;
    }

    @Test
    public void testArrayPrototypeMethodSnippets() {
        String code = "const arr = [1, 2, 3]; arr.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertNotNull(items);

        // 1. map
        CompletionItem mapItem = findItem(items, "map");
        assertNotNull("Array.map should exist", mapItem);
        assertEquals(CompletionItem.Type.SNIPPET, mapItem.getType());
        assertEquals("map((${1:item}) => {\n\t$0\n})", mapItem.getInsertText());
        assertNotNull("map detail should be preserved", mapItem.getDetail());
        assertTrue("map doc should not be empty", mapItem.getDoc() != null && !mapItem.getDoc().isEmpty());

        // 2. filter
        CompletionItem filterItem = findItem(items, "filter");
        assertNotNull("Array.filter should exist", filterItem);
        assertEquals(CompletionItem.Type.SNIPPET, filterItem.getType());
        assertEquals("filter((${1:item}) => ${2:true})", filterItem.getInsertText());

        // 3. forEach
        CompletionItem forEachItem = findItem(items, "forEach");
        assertNotNull("Array.forEach should exist", forEachItem);
        assertEquals(CompletionItem.Type.SNIPPET, forEachItem.getType());
        assertEquals("forEach((${1:item}) => {\n\t$0\n})", forEachItem.getInsertText());

        // 4. reduce
        CompletionItem reduceItem = findItem(items, "reduce");
        assertNotNull("Array.reduce should exist", reduceItem);
        assertEquals(CompletionItem.Type.SNIPPET, reduceItem.getType());
        assertEquals("reduce((${1:accumulator}, ${2:currentValue}) => {\n\t$0\n}, ${3:initialValue})", reduceItem.getInsertText());

        // 5. find, some, every
        CompletionItem findItem = findItem(items, "find");
        assertNotNull("Array.find should exist", findItem);
        assertEquals(CompletionItem.Type.SNIPPET, findItem.getType());
        assertEquals("find((${1:item}) => ${2:true})", findItem.getInsertText());

        CompletionItem someItem = findItem(items, "some");
        assertNotNull("Array.some should exist", someItem);
        assertEquals(CompletionItem.Type.SNIPPET, someItem.getType());
        assertEquals("some((${1:item}) => ${2:condition})", someItem.getInsertText());

        CompletionItem everyItem = findItem(items, "every");
        assertNotNull("Array.every should exist", everyItem);
        assertEquals(CompletionItem.Type.SNIPPET, everyItem.getType());
        assertEquals("every((${1:item}) => ${2:condition})", everyItem.getInsertText());

        // 6. Property length should remain VALUE
        CompletionItem lenItem = findItem(items, "length");
        assertNotNull("Array.length should exist", lenItem);
        assertEquals(CompletionItem.Type.VALUE, lenItem.getType());
        assertEquals("length", lenItem.getInsertText());
    }

    @Test
    public void testEventTargetMethodSnippets() {
        String code = "document.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertNotNull(items);

        // addEventListener
        CompletionItem addListener = findItem(items, "addEventListener");
        assertNotNull("addEventListener should exist on document", addListener);
        assertEquals(CompletionItem.Type.SNIPPET, addListener.getType());
        assertEquals("addEventListener('${1|click,keydown,keyup,change,input,submit,mouseenter,mouseleave|}', (${2:event}) => {\n\t$0\n})",
                addListener.getInsertText());
        assertNotNull("detail should not be null", addListener.getDetail());

        // removeEventListener
        CompletionItem removeListener = findItem(items, "removeEventListener");
        assertNotNull("removeEventListener should exist on document", removeListener);
        assertEquals(CompletionItem.Type.SNIPPET, removeListener.getType());
        assertEquals("removeEventListener('${1:event}', ${2:handler})", removeListener.getInsertText());
    }

    @Test
    public void testPromiseMethodSnippets() {
        String code = "Promise.resolve(1).";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertNotNull(items);

        // then
        CompletionItem thenItem = findItem(items, "then");
        assertNotNull("Promise.then should exist", thenItem);
        assertEquals(CompletionItem.Type.SNIPPET, thenItem.getType());
        assertEquals("then((${1:result}) => {\n\t$0\n})", thenItem.getInsertText());

        // catch
        CompletionItem catchItem = findItem(items, "catch");
        assertNotNull("Promise.catch should exist", catchItem);
        assertEquals(CompletionItem.Type.SNIPPET, catchItem.getType());
        assertEquals("catch((${1:error}) => {\n\tconsole.error(${1:error});\n})", catchItem.getInsertText());

        // finally
        CompletionItem finallyItem = findItem(items, "finally");
        assertNotNull("Promise.finally should exist", finallyItem);
        assertEquals(CompletionItem.Type.SNIPPET, finallyItem.getType());
        assertEquals("finally(() => {\n\t$0\n})", finallyItem.getInsertText());
    }

    @Test
    public void testJsonMethodSnippets() {
        String code = "JSON.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertNotNull(items);

        // stringify
        CompletionItem strItem = findItem(items, "stringify");
        assertNotNull("JSON.stringify should exist", strItem);
        assertEquals(CompletionItem.Type.SNIPPET, strItem.getType());
        assertEquals("stringify(${1:value}, null, ${2:2})", strItem.getInsertText());

        // parse
        CompletionItem parseItem = findItem(items, "parse");
        assertNotNull("JSON.parse should exist", parseItem);
        assertEquals(CompletionItem.Type.SNIPPET, parseItem.getType());
        assertEquals("parse(${1:text})", parseItem.getInsertText());
    }

    @Test
    public void testStringMethodSnippets() {
        String code = "\"test\".";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertNotNull(items);

        // replace
        CompletionItem repItem = findItem(items, "replace");
        assertNotNull("String.replace should exist", repItem);
        assertEquals(CompletionItem.Type.SNIPPET, repItem.getType());
        assertEquals("replace('${1:search}', '${2:replacement}')", repItem.getInsertText());

        // replaceAll
        CompletionItem repAllItem = findItem(items, "replaceAll");
        assertNotNull("String.replaceAll should exist", repAllItem);
        assertEquals(CompletionItem.Type.SNIPPET, repAllItem.getType());
        assertEquals("replaceAll('${1:search}', '${2:replacement}')", repAllItem.getInsertText());
    }

    @Test
    public void testStaticConstantsAreValues() {
        String code = "Math.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertNotNull(items);

        // PI is constant -> VALUE
        CompletionItem piItem = findItem(items, "PI");
        assertNotNull("Math.PI should exist", piItem);
        assertEquals(CompletionItem.Type.VALUE, piItem.getType());
        assertEquals("PI", piItem.getInsertText());

        // floor is method -> SNIPPET
        CompletionItem floorItem = findItem(items, "floor");
        assertNotNull("Math.floor should exist", floorItem);
        assertEquals(CompletionItem.Type.SNIPPET, floorItem.getType());
        assertEquals("floor(${1:x})", floorItem.getInsertText());
    }
}

