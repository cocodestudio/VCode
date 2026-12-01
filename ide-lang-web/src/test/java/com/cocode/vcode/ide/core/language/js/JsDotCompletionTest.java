package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import org.junit.Test;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

public class JsDotCompletionTest extends BaseJsAstTest {

    @Test
    public void testObjectLiteralShapeResolution_C2() {
        String code = "const obj = { foo: 1, bar: 2 }; obj.";
        
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasFoo = false, hasBar = false;
        for (CompletionItem item : comps) {
            if ("foo".equals(item.getLabel())) hasFoo = true;
            if ("bar".equals(item.getLabel())) hasBar = true;
        }
        
        assertTrue("Expected 'foo' in completions", hasFoo);
        assertTrue("Expected 'bar' in completions", hasBar);
        assertEquals("Expected exactly two completions (foo, bar)", 2, comps.size());
    }

    @Test
    public void testOptionalChaining_C10() {
        String code = "const obj = { foo: 1, bar: 2 }; obj?.";
        
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasFoo = false, hasBar = false;
        for (CompletionItem item : comps) {
            if ("foo".equals(item.getLabel())) hasFoo = true;
            if ("bar".equals(item.getLabel())) hasBar = true;
        }
        
        assertTrue("Expected 'foo' in completions", hasFoo);
        assertTrue("Expected 'bar' in completions", hasBar);
        assertEquals("Expected exactly two completions (foo, bar)", 2, comps.size());
    }

    @Test
    public void testClassMemberRegistry_C3() {
        String code = "class User { name = ''; constructor() { this.age = 0; } greet() {} }\nconst u = new User(); u.";
        
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasName = false, hasAge = false, hasGreet = false;
        for (CompletionItem item : comps) {
            if ("name".equals(item.getLabel())) hasName = true;
            if ("age".equals(item.getLabel())) hasAge = true;
            if ("greet".equals(item.getLabel())) hasGreet = true;
        }
        
        assertTrue("Expected 'name' in completions", hasName);
        assertTrue("Expected 'age' in completions", hasAge);
        assertTrue("Expected 'greet' in completions", hasGreet);
    }

    @Test
    public void testClassInheritance_C4() {
        String code = "class A { foo() {} } class B extends A { bar() {} }\nconst b = new B(); b.";
        
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasFoo = false, hasBar = false;
        for (CompletionItem item : comps) {
            if ("foo".equals(item.getLabel())) hasFoo = true;
            if ("bar".equals(item.getLabel())) hasBar = true;
        }
        
        assertTrue("Expected 'foo' in completions (inherited)", hasFoo);
        assertTrue("Expected 'bar' in completions", hasBar);
    }

    @Test
    public void testThisCompletion_C5() {
        String code = "class A { name = ''; age = 0; foo() { this. } }";
        // Find position of 'this.'
        int pos = code.indexOf("this.") + 5;
        
        List<CompletionItem> comps = getCompletions(code, pos);
        
        boolean hasName = false, hasAge = false, hasFoo = false;
        for (CompletionItem item : comps) {
            if ("name".equals(item.getLabel())) hasName = true;
            if ("age".equals(item.getLabel())) hasAge = true;
            if ("foo".equals(item.getLabel())) hasFoo = true;
        }
        
        assertTrue("Expected 'name' in completions", hasName);
        assertTrue("Expected 'age' in completions", hasAge);
        assertTrue("Expected 'foo' in completions", hasFoo);
    }

    @Test
    public void testBaseTypeInference_C6() {
        String baseCode = "const a = []; const s = \"hi\"; const m = new Map(); ";
        
        List<CompletionItem> compsA = getCompletions(baseCode + "a.", baseCode.length() + 2);
        
        boolean hasMap = false, hasPush = false;
        for (CompletionItem item : compsA) {
            if ("map".equals(item.getLabel())) hasMap = true;
            if ("push".equals(item.getLabel())) hasPush = true;
        }
        assertTrue("Expected 'map' in Array completions", hasMap);
        assertTrue("Expected 'push' in Array completions", hasPush);

        List<CompletionItem> compsS = getCompletions(baseCode + "s.", baseCode.length() + 2);
        boolean hasSplit = false;
        for (CompletionItem item : compsS) {
            if ("split".equals(item.getLabel())) hasSplit = true;
        }
        assertTrue("Expected 'split' in String completions", hasSplit);
    }

    @Test
    public void testChainResolution_C7() {
        String code = "const arr = []; arr.map(x=>x).filter(x=>x).";
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasPush = false, hasJoin = false;
        for (CompletionItem item : comps) {
            if ("push".equals(item.getLabel())) hasPush = true;
            if ("join".equals(item.getLabel())) hasJoin = true;
        }
        
        assertTrue("Expected Array methods like 'push' after filter()", hasPush);
        assertTrue("Expected Array methods like 'join' after filter()", hasJoin);
    }

    @Test
    public void testLiteralStringDotCompletion() {
        String code = "\"Hello\".";
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasToUpperCase = false, hasSlice = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
            if ("slice".equals(item.getLabel())) hasSlice = true;
        }
        
        assertTrue("Expected 'toUpperCase' on string literal", hasToUpperCase);
        assertTrue("Expected 'slice' on string literal", hasSlice);
    }

    @Test
    public void testLiteralArrayDotCompletion() {
        String code = "[1, 2, 3].";
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasMap = false, hasFilter = false;
        for (CompletionItem item : comps) {
            if ("map".equals(item.getLabel())) hasMap = true;
            if ("filter".equals(item.getLabel())) hasFilter = true;
        }
        
        assertTrue("Expected 'map' on array literal", hasMap);
        assertTrue("Expected 'filter' on array literal", hasFilter);
    }

    @Test
    public void testNestedObjectAndMethodReturnChaining() {
        String code = "const user = { profile: { address: '123 Main' } }; user.profile.address.toUpperCase().";
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasToLowerCase = false, hasTrim = false;
        for (CompletionItem item : comps) {
            if ("toLowerCase".equals(item.getLabel())) hasToLowerCase = true;
            if ("trim".equals(item.getLabel())) hasTrim = true;
        }
        
        assertTrue("Expected 'toLowerCase' on chained string method return", hasToLowerCase);
        assertTrue("Expected 'trim' on chained string method return", hasTrim);
    }

    @Test
    public void testNestedObjectPropertyCompletion() {
        String code = "const user = { address: { city: 'NYC', zip: 10001 } }; user.address.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        
        boolean hasCity = false, hasZip = false;
        for (CompletionItem item : comps) {
            if ("city".equals(item.getLabel())) hasCity = true;
            if ("zip".equals(item.getLabel())) hasZip = true;
        }
        
        assertTrue("Expected 'city' on nested object", hasCity);
        assertTrue("Expected 'zip' on nested object", hasZip);
    }

    @Test
    public void testClassMemberDotCompletion_UserScenario() {
        String code = "class MyClass {\n" +
                "  const x = 1;\n" +
                "  constructor() {\n" +
                "    this.x = 1;\n" +
                "  }\n" +
                "  \n" +
                "  getVal() {\n" +
                "    return x;\n" +
                "  }\n" +
                "}\n" +
                "\n" +
                "const myClass = new MyClass();\n" +
                "myClass.";

        List<CompletionItem> comps = getCompletions(code, code.length());

        int getValCount = 0;
        int xCount = 0;
        boolean hasConst = false;
        boolean hasConstructor = false;
        CompletionItem getValItem = null;
        CompletionItem xItem = null;

        for (CompletionItem item : comps) {
            String label = item.getLabel();
            if ("getVal".equals(label)) {
                getValCount++;
                getValItem = item;
            } else if ("x".equals(label)) {
                xCount++;
                xItem = item;
            } else if ("const".equals(label)) {
                hasConst = true;
            } else if ("constructor".equals(label)) {
                hasConstructor = true;
            }
        }

        assertEquals("getVal should appear exactly once", 1, getValCount);
        org.junit.Assert.assertNotNull("getVal item should exist", getValItem);
        assertEquals("getVal detail should be 'MyClass'", "MyClass", getValItem.getDetail());
        assertEquals("()", getValItem.getLabelDetails().detail);
        assertEquals("getVal type should be FUNCTION", CompletionItem.Type.FUNCTION, getValItem.getType());

        assertEquals("x should appear exactly once", 1, xCount);
        org.junit.Assert.assertNotNull("x item should exist", xItem);
        assertEquals("x detail should be 'MyClass'", "MyClass", xItem.getDetail());
        assertEquals("x type should be VALUE", CompletionItem.Type.VALUE, xItem.getType());

        org.junit.Assert.assertFalse("'const' should NOT appear in completions", hasConst);
        org.junit.Assert.assertFalse("'constructor' should NOT appear in completions", hasConstructor);
    }

    @Test
    public void testClassMemberDotCompletion_FunctionKeywordMethod() {
        String code = "class MyClass {\n" +
                "  const x = 1;\n" +
                "  constructor() {\n" +
                "    this.x = 1;\n" +
                "  }\n" +
                "  \n" +
                " function getVal() {\n" +
                "    return x;\n" +
                "  }\n" +
                "\n" +
                "}\n" +
                "\n" +
                "const myClass = new MyClass();\n" +
                "\n" +
                "myClass.";

        List<CompletionItem> comps = getCompletions(code, code.length());

        int getValCount = 0;
        int xCount = 0;
        boolean hasFunction = false;
        boolean hasConst = false;
        boolean hasConstructor = false;
        CompletionItem getValItem = null;
        CompletionItem xItem = null;

        for (CompletionItem item : comps) {
            String label = item.getLabel();
            if ("getVal".equals(label)) {
                getValCount++;
                getValItem = item;
            } else if ("x".equals(label)) {
                xCount++;
                xItem = item;
            } else if ("function".equals(label)) {
                hasFunction = true;
            } else if ("const".equals(label)) {
                hasConst = true;
            } else if ("constructor".equals(label)) {
                hasConstructor = true;
            }
        }

        org.junit.Assert.assertFalse("'function' should NOT appear in completions", hasFunction);
        org.junit.Assert.assertFalse("'const' should NOT appear in completions", hasConst);
        org.junit.Assert.assertFalse("'constructor' should NOT appear in completions", hasConstructor);

        assertEquals("getVal should appear exactly once", 1, getValCount);
        org.junit.Assert.assertNotNull("getVal item should exist", getValItem);
        assertEquals("getVal detail should be 'MyClass'", "MyClass", getValItem.getDetail());
        assertEquals("()", getValItem.getLabelDetails().detail);
        assertEquals("getVal type should be FUNCTION", CompletionItem.Type.FUNCTION, getValItem.getType());

        assertEquals("x should appear exactly once", 1, xCount);
        org.junit.Assert.assertNotNull("x item should exist", xItem);
        assertEquals("x detail should be 'MyClass'", "MyClass", xItem.getDetail());
        assertEquals("x type should be VALUE", CompletionItem.Type.VALUE, xItem.getType());
    }

    @Test
    public void testNamespaceAndTopLevelBlockDoNotTriggerObjectLiteralKeyCompletions() {
        String code = "const config = { apiKey: '123', timeout: 5000 };\n" +
                      "namespace Service {\n" +
                      "    {\n" +
                      "";
        List<CompletionItem> comps = getCompletions(code, code.length());
        for (CompletionItem item : comps) {
            org.junit.Assert.assertNotEquals("Should not suggest 'prop' inside namespace or block",
                    "prop", item.getDetail());
        }
    }

    @Test
    public void testForOfLoopArrayElementInference() {
        String code = "const fruits = ['Apple', 'Banana', 'Cherry'];\n" +
                      "for (const fruit of fruits) {\n" +
                      "  fruit.\n" +
                      "}\n";
        int pos = code.indexOf("fruit.") + "fruit.".length();
        List<CompletionItem> comps = getCompletions(code, pos);
        boolean hasToUpperCase = false, hasTrim = false, hasCharAt = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
            if ("trim".equals(item.getLabel())) hasTrim = true;
            if ("charAt".equals(item.getLabel())) hasCharAt = true;
        }
        assertTrue("Expected 'toUpperCase' for fruit.", hasToUpperCase);
        assertTrue("Expected 'trim' for fruit.", hasTrim);
        assertTrue("Expected 'charAt' for fruit.", hasCharAt);
    }

    @Test
    public void testForInLoopKeyInference() {
        String code = "const user = { name: 'Alice', age: 25, role: 'Developer' };\n" +
                      "for (const key in user) {\n" +
                      "  key.\n" +
                      "}\n";
        int pos = code.indexOf("key.") + "key.".length();
        List<CompletionItem> comps = getCompletions(code, pos);
        boolean hasToUpperCase = false, hasTrim = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
            if ("trim".equals(item.getLabel())) hasTrim = true;
        }
        assertTrue("Expected 'toUpperCase' for key.", hasToUpperCase);
        assertTrue("Expected 'trim' for key.", hasTrim);
    }

    @Test
    public void testBracketDynamicIndexing_UnionCompletions_NotObjectKeys() {
        String code = "const user = { name: 'Alice', age: 25, role: 'Developer' };\n" +
                      "for (const key in user) {\n" +
                      "  user[key].\n" +
                      "}\n";
        int pos = code.indexOf("user[key].") + "user[key].".length();
        List<CompletionItem> comps = getCompletions(code, pos);
        boolean hasToUpperCase = false, hasToFixed = false, hasName = false, hasAge = false, hasRole = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
            if ("toFixed".equals(item.getLabel())) hasToFixed = true;
            if ("name".equals(item.getLabel())) hasName = true;
            if ("age".equals(item.getLabel())) hasAge = true;
            if ("role".equals(item.getLabel())) hasRole = true;
        }
        assertTrue("Expected string methods like 'toUpperCase' for user[key].", hasToUpperCase);
        assertTrue("Expected number methods like 'toFixed' for user[key].", hasToFixed);
        org.junit.Assert.assertFalse("Should NOT suggest object property 'name' on user[key].", hasName);
        org.junit.Assert.assertFalse("Should NOT suggest object property 'age' on user[key].", hasAge);
        org.junit.Assert.assertFalse("Should NOT suggest object property 'role' on user[key].", hasRole);
    }

    @Test
    public void testBracketLiteralIndexing_SpecificType() {
        String code = "const user = { name: 'Alice', age: 25 };\n" +
                      "user['name'].\n" +
                      "user['age'].\n";
        int posName = code.indexOf("user['name'].") + "user['name'].".length();
        List<CompletionItem> nameComps = getCompletions(code, posName);
        boolean nameHasToUpperCase = false, nameHasToFixed = false;
        for (CompletionItem item : nameComps) {
            if ("toUpperCase".equals(item.getLabel())) nameHasToUpperCase = true;
            if ("toFixed".equals(item.getLabel())) nameHasToFixed = true;
        }
        assertTrue("Expected 'toUpperCase' for user['name'].", nameHasToUpperCase);
        org.junit.Assert.assertFalse("Should NOT suggest 'toFixed' for user['name'].", nameHasToFixed);

        int posAge = code.indexOf("user['age'].") + "user['age'].".length();
        List<CompletionItem> ageComps = getCompletions(code, posAge);
        boolean ageHasToFixed = false, ageHasToUpperCase = false;
        for (CompletionItem item : ageComps) {
            if ("toFixed".equals(item.getLabel())) ageHasToFixed = true;
            if ("toUpperCase".equals(item.getLabel())) ageHasToUpperCase = true;
        }
        assertTrue("Expected 'toFixed' for user['age'].", ageHasToFixed);
        org.junit.Assert.assertFalse("Should NOT suggest 'toUpperCase' for user['age'].", ageHasToUpperCase);
    }

    @Test
    public void testForEachCallbackParamsInference() {
        String code = "const numbers = [10, 20, 30];\n" +
                      "numbers.forEach((num, index) => {\n" +
                      "  num.\n" +
                      "  index.\n" +
                      "});\n";
        int posNum = code.indexOf("num.") + "num.".length();
        List<CompletionItem> numComps = getCompletions(code, posNum);
        boolean numHasToFixed = false;
        for (CompletionItem item : numComps) {
            if ("toFixed".equals(item.getLabel())) numHasToFixed = true;
        }
        assertTrue("Expected 'toFixed' for num. in forEach callback", numHasToFixed);

        int posIndex = code.indexOf("index.") + "index.".length();
        List<CompletionItem> indexComps = getCompletions(code, posIndex);
        boolean indexHasToFixed = false;
        for (CompletionItem item : indexComps) {
            if ("toFixed".equals(item.getLabel())) indexHasToFixed = true;
        }
        assertTrue("Expected 'toFixed' for index. in forEach callback", indexHasToFixed);
    }

    @Test
    public void testForAwaitOfPromiseArray() {
        String code = "async function demonstrateAsyncLoop() {\n" +
                      "  const asyncTasks = [\n" +
                      "    Promise.resolve('Task 1 complete'),\n" +
                      "    Promise.resolve('Task 2 complete'),\n" +
                      "    Promise.resolve('Task 3 complete')\n" +
                      "  ];\n" +
                      "  for await (const result of asyncTasks) {\n" +
                      "    result.\n" +
                      "  }\n" +
                      "}\n";
        int pos = code.indexOf("result.") + "result.".length();
        List<CompletionItem> comps = getCompletions(code, pos);
        boolean hasToUpperCase = false, hasTrim = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
            if ("trim".equals(item.getLabel())) hasTrim = true;
        }
        assertTrue("Expected 'toUpperCase' for result. in for await loop", hasToUpperCase);
        assertTrue("Expected 'trim' for result. in for await loop", hasTrim);
    }

    @Test
    public void testTypeScriptLoopAndCallbackInference() {
        String code = "const fruits: string[] = ['Apple', 'Banana'];\n" +
                      "for (const fruit of fruits) {\n" +
                      "  fruit.\n" +
                      "}\n";
        int pos = code.indexOf("fruit.") + "fruit.".length();
        com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine tsEngine =
                new com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine(null);
        List<CompletionItem> comps = tsEngine.getSuggestions(code, pos);
        boolean hasToUpperCase = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
        }
        assertTrue("Expected 'toUpperCase' for TypeScript fruit.", hasToUpperCase);
    }

    @Test
    public void testParenthesizedArithmeticInference() {
        String code = "let result = ((10 - 6) * 3); result.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toFixed' for result.", hasCompletion(comps, "toFixed"));
        assertTrue("Expected 'toPrecision' for result.", hasCompletion(comps, "toPrecision"));
        assertTrue("Expected 'toExponential' for result.", hasCompletion(comps, "toExponential"));
    }

    @Test
    public void testBinarySubtractionInference() {
        String code = "let diff = a - b; diff.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toFixed' for diff.", hasCompletion(comps, "toFixed"));
    }

    @Test
    public void testUnaryPlusInference() {
        String code = "let n = +str; n.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toFixed' for n.", hasCompletion(comps, "toFixed"));
    }

    @Test
    public void testRelationalOperatorBooleanInference() {
        String code = "let flag = count > 0; flag.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'valueOf' for flag.", hasCompletion(comps, "valueOf"));
        assertTrue("Expected 'toString' for flag.", hasCompletion(comps, "toString"));
    }

    @Test
    public void testTemplateLiteralStringInference() {
        String code = "let msg = `Hello ${name}`; msg.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toUpperCase' for msg.", hasCompletion(comps, "toUpperCase"));
        assertTrue("Expected 'trim' for msg.", hasCompletion(comps, "trim"));
        assertTrue("Expected 'slice' for msg.", hasCompletion(comps, "slice"));
    }

    @Test
    public void testRegexLiteralInference() {
        String code = "let re = /^[a-z]+$/; re.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'test' for re.", hasCompletion(comps, "test"));
        assertTrue("Expected 'exec' for re.", hasCompletion(comps, "exec"));
    }

    @Test
    public void testMathBuiltinCallInference() {
        String code = "let rounded = Math.round(x); rounded.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toFixed' for rounded.", hasCompletion(comps, "toFixed"));
    }

    @Test
    public void testDateConstructorInference() {
        String code = "let d = new Date(); d.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'getTime' for d.", hasCompletion(comps, "getTime"));
        assertTrue("Expected 'getFullYear' for d.", hasCompletion(comps, "getFullYear"));
    }

    @Test
    public void testVariableAliasingInference() {
        String code = "let a = 10; let b = a; b.";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toFixed' for b.", hasCompletion(comps, "toFixed"));
    }

    @Test
    public void testDirectParenthesizedArithmeticDotAccess() {
        String code = "((10 - 6) * 3).";
        List<CompletionItem> comps = getCompletions(code, code.length());
        assertTrue("Expected 'toFixed' for ((10 - 6) * 3).", hasCompletion(comps, "toFixed"));
    }

    @Test
    public void testMultilineDotChaining_LeadingDots() {
        String code = "let result = 10;\nresult\n    .toFixed(2)\n    .";
        List<CompletionItem> comps = getCompletions(code, code.length());
        boolean hasToUpperCase = false, hasCharAt = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
            if ("charAt".equals(item.getLabel())) hasCharAt = true;
        }
        assertTrue("Expected toUpperCase in string completions", hasToUpperCase);
        assertTrue("Expected charAt in string completions", hasCharAt);
    }

    @Test
    public void testMultilineDotChaining_3Level() {
        String code = "let result = 10;\nresult\n    .toFixed(2)\n    .charAt(0)\n    .";
        List<CompletionItem> comps = getCompletions(code, code.length());
        boolean hasToUpperCase = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
        }
        assertTrue("Expected toUpperCase after 3-level chain", hasToUpperCase);
    }

    @Test
    public void testMultilineDotChaining_TrailingDots() {
        String code = "let result = 10;\nresult.\n    toFixed(2).\n    ";
        List<CompletionItem> comps = getCompletions(code, code.length());
        boolean hasToUpperCase = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
        }
        assertTrue("Expected toUpperCase with trailing dots", hasToUpperCase);
    }

    @Test
    public void testMultilineDotChaining_WithComments() {
        String code = "let result = 10;\nresult\n    // format decimal\n    .toFixed(2)\n    /* get char */\n    .";
        List<CompletionItem> comps = getCompletions(code, code.length());
        boolean hasToUpperCase = false;
        for (CompletionItem item : comps) {
            if ("toUpperCase".equals(item.getLabel())) hasToUpperCase = true;
        }
        assertTrue("Expected toUpperCase with comments in chain", hasToUpperCase);
    }

    @Test
    public void testVariableNamedTextDoesNotSuggestPromiseMethods() {
        String code = "const text = 'hello world';\ntext.";
        List<CompletionItem> comps = getCompletions(code, code.length());

        assertTrue("Expected 'toUpperCase' for string variable 'text'", hasCompletion(comps, "toUpperCase"));
        assertTrue("Expected 'charAt' for string variable 'text'", hasCompletion(comps, "charAt"));
        assertTrue("Expected 'slice' for string variable 'text'", hasCompletion(comps, "slice"));

        assertFalse("Promise 'then' must not appear on string variable 'text'", hasCompletion(comps, "then"));
        assertFalse("Promise 'catch' must not appear on string variable 'text'", hasCompletion(comps, "catch"));
        assertFalse("Promise 'finally' must not appear on string variable 'text'", hasCompletion(comps, "finally"));
    }

    @Test
    public void testUndeclaredTextVariableDoesNotSuggestPromiseMethods() {
        String code = "text.";
        List<CompletionItem> comps = getCompletions(code, code.length());

        assertFalse("Undeclared 'text' must not suggest 'then'", hasCompletion(comps, "then"));
        assertFalse("Undeclared 'text' must not suggest 'catch'", hasCompletion(comps, "catch"));
        assertFalse("Undeclared 'text' must not suggest 'finally'", hasCompletion(comps, "finally"));
    }

    @Test
    public void testInvokedTextFunctionSuggestsPromiseMethods() {
        String code = "text().";
        List<CompletionItem> comps = getCompletions(code, code.length());

        assertTrue("Invoked text() must suggest 'then'", hasCompletion(comps, "then"));
        assertTrue("Invoked text() must suggest 'catch'", hasCompletion(comps, "catch"));
        assertTrue("Invoked text() must suggest 'finally'", hasCompletion(comps, "finally"));
    }

    @Test
    public void testVariableNamedFilterDoesNotSuggestArrayMethods() {
        String code = "const filter = 'active';\nfilter.";
        List<CompletionItem> comps = getCompletions(code, code.length());

        assertTrue("Expected 'toUpperCase' for string variable 'filter'", hasCompletion(comps, "toUpperCase"));
        assertFalse("Array 'map' must not appear on string variable 'filter'", hasCompletion(comps, "map"));
        assertFalse("Array 'reduce' must not appear on string variable 'filter'", hasCompletion(comps, "reduce"));
    }

    @Test
    public void testNewlyDeclaredVariableAppearsInCompletionsImmediately() {
        String code = "const mySuperVariable = 123;\nmySup";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Newly created variable must appear immediately in code completions",
                hasCompletion(items, "mySuperVariable"));
    }

    @Test
    public void testShortVariableNamesAppearInCompletions() {
        String code = "const db = openDb();\nd";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Short 2-char variable 'db' must appear in completions",
                hasCompletion(items, "db"));
    }

    @Test
    public void testRealtimeObjectLiteralDotMembers() {
        String code = "const config = {\n  host: 'localhost',\n  port: 8080\n};\nconfig.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Expected 'host' property in dot completions", hasCompletion(items, "host"));
        assertTrue("Expected 'port' property in dot completions", hasPort(items, "port"));
    }

    @Test
    public void testNestedObjectDotIsolation_Store() {
        String code = "const store = {\n" +
                "  storeId: 'ST-01',\n" +
                "  storeName: 'Downtown',\n" +
                "  inventory: {\n" +
                "    stockCount: 150,\n" +
                "    warehouseCode: 'WH-EAST',\n" +
                "    checkStock() { return true; }\n" +
                "  }\n" +
                "};\n" +
                "store.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Expected 'storeId' on store", hasCompletion(items, "storeId"));
        assertTrue("Expected 'storeName' on store", hasCompletion(items, "storeName"));
        assertTrue("Expected 'inventory' on store", hasCompletion(items, "inventory"));
        assertFalse("Inner property 'stockCount' must NOT leak into store", hasCompletion(items, "stockCount"));
        assertFalse("Inner property 'warehouseCode' must NOT leak into store", hasCompletion(items, "warehouseCode"));
        assertFalse("Inner method 'checkStock' must NOT leak into store", hasCompletion(items, "checkStock"));
    }

    @Test
    public void testNestedObjectDotIsolation_StoreInventory() {
        String code = "const store = {\n" +
                "  storeId: 'ST-01',\n" +
                "  storeName: 'Downtown',\n" +
                "  inventory: {\n" +
                "    stockCount: 150,\n" +
                "    warehouseCode: 'WH-EAST',\n" +
                "    checkStock() { return true; }\n" +
                "  }\n" +
                "};\n" +
                "store.inventory.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Expected 'stockCount' on store.inventory", hasCompletion(items, "stockCount"));
        assertTrue("Expected 'warehouseCode' on store.inventory", hasCompletion(items, "warehouseCode"));
        assertTrue("Expected 'checkStock' on store.inventory", hasCompletion(items, "checkStock"));
        assertFalse("Outer property 'storeId' must NOT appear on store.inventory", hasCompletion(items, "storeId"));
        assertFalse("Outer property 'storeName' must NOT appear on store.inventory", hasCompletion(items, "storeName"));
        assertFalse("Outer property 'inventory' must NOT appear on store.inventory", hasCompletion(items, "inventory"));
    }

    @Test
    public void testDeepNestedObjectDotChain() {
        String code = "const workspace = {\n" +
                "  config: {\n" +
                "    network: {\n" +
                "      retryPolicy: {\n" +
                "        maxAttempts: 5,\n" +
                "        backoffMs: 1000,\n" +
                "        computeDelay() { return 100; }\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "};\n" +
                "workspace.config.network.retryPolicy.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Expected 'maxAttempts' on retryPolicy", hasCompletion(items, "maxAttempts"));
        assertTrue("Expected 'backoffMs' on retryPolicy", hasCompletion(items, "backoffMs"));
        assertTrue("Expected 'computeDelay' on retryPolicy", hasCompletion(items, "computeDelay"));
        assertFalse("Ancestor 'network' must not appear on retryPolicy", hasCompletion(items, "network"));
        assertFalse("Ancestor 'config' must not appear on retryPolicy", hasCompletion(items, "config"));
    }

    @Test
    public void testDestructuringDotCompletion_DirectAndAliased() {
        String code1 = "const workspace = {\n" +
                "  config: {\n" +
                "    network: {\n" +
                "      retryPolicy: {\n" +
                "        maxAttempts: 5,\n" +
                "        backoffMs: 1000,\n" +
                "        computeDelay() { return 100; }\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "};\n" +
                "const { retryPolicy } = workspace.config.network;\n" +
                "retryPolicy.";
        List<CompletionItem> items1 = getCompletions(code1, code1.length());
        assertTrue("Expected 'maxAttempts' on destructured retryPolicy", hasCompletion(items1, "maxAttempts"));
        assertTrue("Expected 'backoffMs' on destructured retryPolicy", hasCompletion(items1, "backoffMs"));
        assertTrue("Expected 'computeDelay' on destructured retryPolicy", hasCompletion(items1, "computeDelay"));

        String code2 = "const workspace = {\n" +
                "  config: {\n" +
                "    network: {\n" +
                "      retryPolicy: {\n" +
                "        maxAttempts: 5,\n" +
                "        backoffMs: 1000,\n" +
                "        computeDelay() { return 100; }\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "};\n" +
                "const { retryPolicy: rp } = workspace.config.network;\n" +
                "rp.";
        List<CompletionItem> items2 = getCompletions(code2, code2.length());
        assertTrue("Expected 'maxAttempts' on aliased destructured rp", hasCompletion(items2, "maxAttempts"));
        assertTrue("Expected 'backoffMs' on aliased destructured rp", hasCompletion(items2, "backoffMs"));
        assertTrue("Expected 'computeDelay' on aliased destructured rp", hasCompletion(items2, "computeDelay"));
    }

    @Test
    public void testNestedDestructuringDotCompletion() {
        String code = "const workspace = {\n" +
                "  config: {\n" +
                "    network: {\n" +
                "      retryPolicy: {\n" +
                "        maxAttempts: 5,\n" +
                "        backoffMs: 1000,\n" +
                "        computeDelay() { return 100; }\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "};\n" +
                "const { network: { retryPolicy } } = workspace.config;\n" +
                "retryPolicy.";
        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Expected 'maxAttempts' on nested destructured retryPolicy", hasCompletion(items, "maxAttempts"));
        assertTrue("Expected 'backoffMs' on nested destructured retryPolicy", hasCompletion(items, "backoffMs"));
        assertTrue("Expected 'computeDelay' on nested destructured retryPolicy", hasCompletion(items, "computeDelay"));
    }

    @Test
    public void testClassInstanceInheritanceAndConstructorProperties() {
        String code = "class BaseEntity {\n" +
                "  constructor(id) { this.entityId = id; }\n" +
                "  serialize() { return JSON.stringify(this); }\n" +
                "  static fromJson(raw) { return new BaseEntity(JSON.parse(raw).id); }\n" +
                "}\n" +
                "class OrderService extends BaseEntity {\n" +
                "  constructor(id, taxRate) {\n" +
                "    super(id);\n" +
                "    this.taxRate = taxRate;\n" +
                "    this.items = [];\n" +
                "  }\n" +
                "  addItem(name, price) { this.items.push({ name, price }); return this; }\n" +
                "  calculateGrandTotal() { return this.items.reduce((s, i) => s + i.price, 0); }\n" +
                "  static defaultCurrency() { return \"INR\"; }\n" +
                "}\n" +
                "const orderSvc = new OrderService(\"ord_1\", 0.18);\n" +
                "orderSvc.";

        List<CompletionItem> items = getCompletions(code, code.length());

        // Instance methods (own + inherited)
        assertTrue("Expected 'addItem' on orderSvc", hasCompletion(items, "addItem"));
        assertTrue("Expected 'calculateGrandTotal' on orderSvc", hasCompletion(items, "calculateGrandTotal"));
        assertTrue("Expected 'serialize' (inherited) on orderSvc", hasCompletion(items, "serialize"));

        // Instance fields from constructor this.<prop> assignments
        assertTrue("Expected 'taxRate' constructor field on orderSvc", hasCompletion(items, "taxRate"));
        assertTrue("Expected 'items' constructor field on orderSvc", hasCompletion(items, "items"));
        assertTrue("Expected 'entityId' inherited constructor field on orderSvc", hasCompletion(items, "entityId"));

        // Static methods and constructor must NEVER leak onto instance completions
        assertFalse("Static method 'defaultCurrency' must not appear on instance", hasCompletion(items, "defaultCurrency"));
        assertFalse("Static method 'fromJson' must not appear on instance", hasCompletion(items, "fromJson"));
        assertFalse("Constructor function must not appear on instance dot completion", hasCompletion(items, "constructor"));
    }

    @Test
    public void testClassStaticMembersSeparation() {
        String code = "class BaseEntity {\n" +
                "  constructor(id) { this.entityId = id; }\n" +
                "  serialize() { return JSON.stringify(this); }\n" +
                "  static fromJson(raw) { return new BaseEntity(JSON.parse(raw).id); }\n" +
                "}\n" +
                "class OrderService extends BaseEntity {\n" +
                "  constructor(id, taxRate) {\n" +
                "    super(id);\n" +
                "    this.taxRate = taxRate;\n" +
                "    this.items = [];\n" +
                "  }\n" +
                "  addItem(name, price) { this.items.push({ name, price }); return this; }\n" +
                "  calculateGrandTotal() { return this.items.reduce((s, i) => s + i.price, 0); }\n" +
                "  static defaultCurrency() { return \"INR\"; }\n" +
                "}\n" +
                "OrderService.";

        List<CompletionItem> items = getCompletions(code, code.length());

        // Own static method and inherited static method
        assertTrue("Expected 'defaultCurrency' static method on OrderService", hasCompletion(items, "defaultCurrency"));
        assertTrue("Expected 'fromJson' inherited static method on OrderService", hasCompletion(items, "fromJson"));

        // Instance methods, constructor properties, and constructor must NEVER leak onto static class identifier
        assertFalse("Instance method 'addItem' must not appear on static class", hasCompletion(items, "addItem"));
        assertFalse("Instance method 'calculateGrandTotal' must not appear on static class", hasCompletion(items, "calculateGrandTotal"));
        assertFalse("Instance method 'serialize' must not appear on static class", hasCompletion(items, "serialize"));
        assertFalse("Constructor field 'taxRate' must not appear on static class", hasCompletion(items, "taxRate"));
        assertFalse("Constructor field 'items' must not appear on static class", hasCompletion(items, "items"));
        assertFalse("Inherited field 'entityId' must not appear on static class", hasCompletion(items, "entityId"));
        assertFalse("Constructor must not appear on static dot completion", hasCompletion(items, "constructor"));
    }

    @Test
    public void testThisInsideClassMethodAndChainedArrayProperties() {
        String code = "class BaseEntity {\n" +
                "  constructor(id) { this.entityId = id; }\n" +
                "  serialize() { return JSON.stringify(this); }\n" +
                "  static fromJson(raw) { return new BaseEntity(JSON.parse(raw).id); }\n" +
                "}\n" +
                "class OrderService extends BaseEntity {\n" +
                "  constructor(id, taxRate) {\n" +
                "    super(id);\n" +
                "    this.taxRate = taxRate;\n" +
                "    this.items = [];\n" +
                "  }\n" +
                "  calculateGrandTotal() {\n" +
                "    this.\n" +
                "  }\n" +
                "  static defaultCurrency() { return \"INR\"; }\n" +
                "}\n";

        int thisDotPos = code.indexOf("this.", code.indexOf("calculateGrandTotal")) + 5;
        List<CompletionItem> thisComps = getCompletions(code, thisDotPos);

        assertTrue("Expected 'taxRate' on this.", hasCompletion(thisComps, "taxRate"));
        assertTrue("Expected 'items' on this.", hasCompletion(thisComps, "items"));
        assertTrue("Expected 'entityId' on this.", hasCompletion(thisComps, "entityId"));
        assertTrue("Expected 'serialize' on this.", hasCompletion(thisComps, "serialize"));
        assertTrue("Expected 'calculateGrandTotal' on this.", hasCompletion(thisComps, "calculateGrandTotal"));
        assertFalse("Static method 'defaultCurrency' must not appear on this.", hasCompletion(thisComps, "defaultCurrency"));

        // Chained dot completion on array property: orderSvc.items.
        String chainCode = code + "const orderSvc = new OrderService(\"ord_1\", 0.18);\norderSvc.items.";
        List<CompletionItem> itemComps = getCompletions(chainCode, chainCode.length());
        assertTrue("Expected 'push' on orderSvc.items.", hasCompletion(itemComps, "push"));
        assertTrue("Expected 'map' on orderSvc.items.", hasCompletion(itemComps, "map"));
        assertTrue("Expected 'filter' on orderSvc.items.", hasCompletion(itemComps, "filter"));
        assertTrue("Expected 'reduce' on orderSvc.items.", hasCompletion(itemComps, "reduce"));
    }

    @Test
    public void testCyclicClassInheritanceTermination() {
        String code = "class A extends B {\n" +
                "  methodA() {}\n" +
                "}\n" +
                "class B extends A {\n" +
                "  methodB() {}\n" +
                "}\n" +
                "const a = new A();\n" +
                "a.";

        List<CompletionItem> items = getCompletions(code, code.length());
        assertTrue("Expected 'methodA' on cyclic class instance", hasCompletion(items, "methodA"));
        assertTrue("Expected 'methodB' on cyclic class instance", hasCompletion(items, "methodB"));

        String staticCode = code + "\nA.";
        List<CompletionItem> staticItems = getCompletions(staticCode, staticCode.length());
        assertNotNull("Static query on cyclic class must terminate cleanly", staticItems);
    }

    @Test
    public void testDeeplyNestedObjectChainIsolation() {
        String nestedDecl = "const workspace = {\n" +
                "  config: {\n" +
                "    network: {\n" +
                "      retryPolicy: {\n" +
                "        maxAttempts: 3,\n" +
                "        backoffMs: 250,\n" +
                "        computeDelay(attempt, jitter) { return attempt * this.backoffMs + jitter; }\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "};\n";
        String wsCode = nestedDecl + "workspace.config.network.retryPolicy.\n";
        List<CompletionItem> policyItems = getCompletions(wsCode, wsCode.lastIndexOf('.') + 1);
        assertTrue("Expected maxAttempts", hasCompletion(policyItems, "maxAttempts"));
        assertTrue("Expected backoffMs", hasCompletion(policyItems, "backoffMs"));
        assertTrue("Expected computeDelay", hasCompletion(policyItems, "computeDelay"));
        assertFalse("Must not fall back to outer 'config'", hasCompletion(policyItems, "config"));

        String storeDecl = "const store = {\n" +
                "  storeId: 'store_001',\n" +
                "  storeName: 'VCode Shop',\n" +
                "  inventory: {\n" +
                "    stockCount: 150,\n" +
                "    warehouseCode: 'WH_A',\n" +
                "    checkStock() { return this.stockCount; }\n" +
                "  }\n" +
                "};\n";
        String invCode = storeDecl + "store.inventory.\n";
        List<CompletionItem> invItems = getCompletions(invCode, invCode.lastIndexOf('.') + 1);
        assertTrue("Expected stockCount", hasCompletion(invItems, "stockCount"));
        assertTrue("Expected warehouseCode", hasCompletion(invItems, "warehouseCode"));
        assertTrue("Expected checkStock", hasCompletion(invItems, "checkStock"));
        assertFalse("Must not leak outer storeId", hasCompletion(invItems, "storeId"));
    }

    @Test
    public void testNestedObjectMethodThisCompletion() {
        String code = "const store = {\n" +
                "  storeId: 'store_001',\n" +
                "  storeName: 'VCode Shop',\n" +
                "  inventory: {\n" +
                "    stockCount: 150,\n" +
                "    warehouseCode: 'WH_A',\n" +
                "    checkStock() {\n" +
                "      this.\n" +
                "    }\n" +
                "  }\n" +
                "};\n";
        int pos = code.indexOf("this.") + 5;
        List<CompletionItem> items = getCompletions(code, pos);
        assertTrue("Expected stockCount on nested this.", hasCompletion(items, "stockCount"));
        assertTrue("Expected warehouseCode on nested this.", hasCompletion(items, "warehouseCode"));
        assertTrue("Expected checkStock on nested this.", hasCompletion(items, "checkStock"));
        assertFalse("Nested this. must not leak outer storeId", hasCompletion(items, "storeId"));
    }

    @Test
    public void testStringLiteralDotCompletionSuppressed() {
        String closed = "const s = \"Math.r\";\n";
        List<CompletionItem> closedItems = getCompletions(closed, closed.indexOf("Math.r") + 6);
        assertTrue("Dot inside closed string literal must produce no completions", closedItems.isEmpty());

        String unclosed = "const s = \"Math.r";
        List<CompletionItem> unclosedItems = getCompletions(unclosed, unclosed.length());
        assertTrue("Dot inside unclosed string literal must produce no completions", unclosedItems.isEmpty());
    }

    @Test
    public void testDomEventTargetStyleChaining() {
        String code = "document.addEventListener('click', (ev) => {\n  ev.target.style.\n});\n";
        int pos = code.indexOf("ev.target.style.") + "ev.target.style.".length();
        List<CompletionItem> items = getCompletions(code, pos);
        assertTrue("Expected backgroundColor on ev.target.style.", hasCompletion(items, "backgroundColor"));
        assertTrue("Expected setProperty on ev.target.style.", hasCompletion(items, "setProperty"));
    }

    @Test
    public void testLowercaseSetVariableNotShadowedByStaticSet() {
        String code = "const set = new Set();\nset.\n";
        int pos = code.indexOf("set.") + 4;
        List<CompletionItem> items = getCompletions(code, pos);
        assertTrue("Expected Set.prototype.add on `set = new Set()`", hasCompletion(items, "add"));
        assertTrue("Expected Set.prototype.has on `set = new Set()`", hasCompletion(items, "has"));
        assertTrue("Expected Set.prototype.size on `set = new Set()`", hasCompletion(items, "size"));
    }

    @Test
    public void testAsyncAwaitAndThenPromiseUnwrapping() {
        String awaitCode = "async function fetchSession() { return { token: 'xyz', expiresIn: 3600 }; }\n"
                + "async function init() {\n  const s = await fetchSession();\n  s.\n}\n";
        int awaitPos = awaitCode.indexOf("s.") + 2;
        List<CompletionItem> awaitItems = getCompletions(awaitCode, awaitPos);
        assertTrue("Expected token on `const s = await fetchSession()`", hasCompletion(awaitItems, "token"));
        assertTrue("Expected expiresIn on `const s = await fetchSession()`", hasCompletion(awaitItems, "expiresIn"));

        String thenCode = "async function fetchSession() { return { token: 'xyz', expiresIn: 3600 }; }\n"
                + "fetchSession().then(res => res.);\n";
        int thenPos = thenCode.indexOf("res.") + 4;
        List<CompletionItem> thenItems = getCompletions(thenCode, thenPos);
        assertTrue("Expected token inside fetchSession().then(res => res.)", hasCompletion(thenItems, "token"));
        assertTrue("Expected expiresIn inside fetchSession().then(res => res.)", hasCompletion(thenItems, "expiresIn"));
    }

    @Test
    public void testTypeScriptTupleIndexingPreservesPerSlotType() {
        String code = "const pair: [string, number] = ['a', 1];\npair[1].\n";
        int pos = code.indexOf("pair[1].") + 8;
        JsAutoCompleteEngine tsEngine = new JsAutoCompleteEngine(null);
        tsEngine.setCurrentFile(new File("tuple_test.ts"));
        List<CompletionItem> items = tsEngine.getSuggestions(code, pos);
        assertTrue("Expected Number.prototype.toFixed on tuple index 1", hasCompletion(items, "toFixed"));
        assertFalse("Must not leak String.prototype.charAt onto tuple index 1 (number)", hasCompletion(items, "charAt"));
    }

    private boolean hasPort(List<CompletionItem> items, String label) {
        return hasCompletion(items, label);
    }

    private boolean hasCompletion(List<CompletionItem> items, String label) {
        if (items == null) return false;
        for (CompletionItem ci : items) {
            if (label.equals(ci.getLabel())) return true;
        }
        return false;
    }
}
