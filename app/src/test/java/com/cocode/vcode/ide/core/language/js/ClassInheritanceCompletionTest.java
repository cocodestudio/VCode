package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying class and object literal member completions, inheritance resolution,
 * super keyword completions, cross-file base class lookups, and private/static visibility isolation.
 */
public class ClassInheritanceCompletionTest extends BaseJsAstTest {

    @After
    public void tearDown() {
        ProjectSymbolIndex.getInstance().clearInMemorySymbols();
    }

    @Test
    public void testThisInObjectLiteralSuggestsSiblingProperties() {
        String code = "const config = {\n"
                + "    host: 'localhost',\n"
                + "    port: 8080,\n"
                + "    getUrl() {\n"
                + "        return this.\n"
                + "    }\n"
                + "};";

        int offset = code.indexOf("this.") + 5;
        List<CompletionItem> items = getCompletions(code, offset);

        boolean hasHost = false;
        boolean hasPort = false;
        boolean hasGetUrl = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("host".equals(label)) hasHost = true;
            else if ("port".equals(label)) hasPort = true;
            else if ("getUrl".equals(label)) hasGetUrl = true;
        }

        assertTrue("Expected sibling property 'host' for this. inside object literal", hasHost);
        assertTrue("Expected sibling property 'port' for this. inside object literal", hasPort);
        assertTrue("Expected sibling method 'getUrl' for this. inside object literal", hasGetUrl);
    }

    @Test
    public void testThisInClassInstanceMethodSuggestsClassMembersAndPrivateFields() {
        String code = "class UserAccount {\n"
                + "    #secretKey = 'xyz';\n"
                + "    displayName = 'Guest';\n"
                + "    authenticate() {\n"
                + "        this.\n"
                + "    }\n"
                + "}";

        int offset = code.indexOf("this.") + 5;
        List<CompletionItem> items = getCompletions(code, offset);

        boolean hasSecretKey = false;
        boolean hasDisplayName = false;
        boolean hasAuthenticate = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("#secretKey".equals(label)) hasSecretKey = true;
            else if ("displayName".equals(label)) hasDisplayName = true;
            else if ("authenticate".equals(label)) hasAuthenticate = true;
        }

        assertTrue("Expected private '#secretKey' on this. inside declaring class body", hasSecretKey);
        assertTrue("Expected 'displayName' property on this. inside class", hasDisplayName);
        assertTrue("Expected 'authenticate' method on this. inside class", hasAuthenticate);
    }

    @Test
    public void testSuperKeywordCompletionInDerivedClass() {
        String code = "class Animal {\n"
                + "    eat() {}\n"
                + "    sleep() {}\n"
                + "}\n"
                + "class Dog extends Animal {\n"
                + "    bark() {\n"
                + "        super.\n"
                + "    }\n"
                + "}";

        int offset = code.indexOf("super.") + 6;
        List<CompletionItem> items = getCompletions(code, offset);

        boolean hasEat = false;
        boolean hasSleep = false;
        boolean hasConstructor = false;
        boolean hasBark = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("eat".equals(label)) hasEat = true;
            else if ("sleep".equals(label)) hasSleep = true;
            else if ("constructor".equals(label)) hasConstructor = true;
            else if ("bark".equals(label)) hasBark = true;
        }

        assertTrue("Expected base class method 'eat' on super.", hasEat);
        assertTrue("Expected base class method 'sleep' on super.", hasSleep);
        assertFalse("Constructor must not appear on super.", hasConstructor);
        assertFalse("Derived method 'bark' must not appear on super.", hasBark);
    }

    @Test
    public void testPrivateFieldsInaccessibleOnExternalInstance() {
        String code = "class BankAccount {\n"
                + "    #internalBalance = 5000;\n"
                + "    accountHolder = 'Alice';\n"
                + "    deposit(amount) {}\n"
                + "}\n"
                + "const account = new BankAccount();\n"
                + "account.";

        List<CompletionItem> items = getCompletions(code, code.length());

        boolean hasInternalBalance = false;
        boolean hasAccountHolder = false;
        boolean hasDeposit = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("#internalBalance".equals(label)) hasInternalBalance = true;
            else if ("accountHolder".equals(label)) hasAccountHolder = true;
            else if ("deposit".equals(label)) hasDeposit = true;
        }

        assertFalse("Private field '#internalBalance' must NOT be accessible on external instance", hasInternalBalance);
        assertTrue("Expected public property 'accountHolder' on external instance", hasAccountHolder);
        assertTrue("Expected public method 'deposit' on external instance", hasDeposit);
    }

    @Test
    public void testStaticVsInstanceMemberIsolation() {
        String code = "class DatabaseConnection {\n"
                + "    static DEFAULT_TIMEOUT = 5000;\n"
                + "    static connect() {}\n"
                + "    connectionId = 'conn_1';\n"
                + "    query(sql) {}\n"
                + "}\n";

        // 1. Static access via class identifier
        String staticAccess = code + "DatabaseConnection.";
        List<CompletionItem> staticItems = getCompletions(staticAccess, staticAccess.length());

        boolean hasDefaultTimeout = false;
        boolean hasConnect = false;
        boolean hasConnectionId = false;
        boolean hasQuery = false;

        for (CompletionItem item : staticItems) {
            String label = item.getLabel();
            if ("DEFAULT_TIMEOUT".equals(label)) hasDefaultTimeout = true;
            else if ("connect".equals(label)) hasConnect = true;
            else if ("connectionId".equals(label)) hasConnectionId = true;
            else if ("query".equals(label)) hasQuery = true;
        }

        assertTrue("Expected static property 'DEFAULT_TIMEOUT' on DatabaseConnection.", hasDefaultTimeout);
        assertTrue("Expected static method 'connect' on DatabaseConnection.", hasConnect);
        assertFalse("Instance property 'connectionId' must NOT appear on DatabaseConnection.", hasConnectionId);
        assertFalse("Instance method 'query' must NOT appear on DatabaseConnection.", hasQuery);

        // 2. Instance access via new DatabaseConnection()
        String instanceAccess = code + "const db = new DatabaseConnection(); db.";
        List<CompletionItem> instanceItems = getCompletions(instanceAccess, instanceAccess.length());

        boolean instDefaultTimeout = false;
        boolean instConnect = false;
        boolean instConnectionId = false;
        boolean instQuery = false;

        for (CompletionItem item : instanceItems) {
            String label = item.getLabel();
            if ("DEFAULT_TIMEOUT".equals(label)) instDefaultTimeout = true;
            else if ("connect".equals(label)) instConnect = true;
            else if ("connectionId".equals(label)) instConnectionId = true;
            else if ("query".equals(label)) instQuery = true;
        }

        assertFalse("Static property 'DEFAULT_TIMEOUT' must NOT appear on db instance", instDefaultTimeout);
        assertFalse("Static method 'connect' must NOT appear on db instance", instConnect);
        assertTrue("Expected instance property 'connectionId' on db instance", instConnectionId);
        assertTrue("Expected instance method 'query' on db instance", instQuery);
    }

    @Test
    public void testCrossFileClassInheritanceViaProjectSymbolIndex() {
        // Register mock base class in ProjectSymbolIndex
        List<CompletionItem> baseMembers = new ArrayList<>();
        baseMembers.add(new CompletionItem("startEngine", "startEngine(|)", "Engine method", CompletionItem.Type.FUNCTION, 0));
        baseMembers.add(new CompletionItem("stopEngine", "stopEngine(|)", "Engine method", CompletionItem.Type.FUNCTION, 0));
        baseMembers.add(new CompletionItem("horsepower", "horsepower", "Engine property", CompletionItem.Type.VALUE, 0));

        ProjectSymbolIndex.getInstance().registerDependencySymbols("Engine", baseMembers, new ArrayList<>());

        String code = "class SportsCar extends Engine {\n"
                + "    turboBoost() {}\n"
                + "}\n"
                + "const car = new SportsCar();\n"
                + "car.";

        List<CompletionItem> items = getCompletions(code, code.length());

        boolean hasStartEngine = false;
        boolean hasStopEngine = false;
        boolean hasHorsepower = false;
        boolean hasTurboBoost = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("startEngine".equals(label)) hasStartEngine = true;
            else if ("stopEngine".equals(label)) hasStopEngine = true;
            else if ("horsepower".equals(label)) hasHorsepower = true;
            else if ("turboBoost".equals(label)) hasTurboBoost = true;
        }

        assertTrue("Expected inherited method 'startEngine' from cross-file Engine class", hasStartEngine);
        assertTrue("Expected inherited method 'stopEngine' from cross-file Engine class", hasStopEngine);
        assertTrue("Expected inherited property 'horsepower' from cross-file Engine class", hasHorsepower);
        assertTrue("Expected derived method 'turboBoost' on SportsCar instance", hasTurboBoost);
    }
}
