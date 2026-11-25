package com.cocode.vcode.ide.core.language;

import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.model.FileType;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class LanguageRegistryTest {

    @After
    public void tearDown() {
        LanguageHub.getInstance().unregisterPlugin("python");
    }

    @Test
    public void testBuiltInLanguageDefinitions() {
        LanguageHub hub = LanguageHub.getInstance();

        LanguageDescriptor jsDef = hub.getDescriptor("javascript");
        assertNotNull(jsDef);
        assertEquals("JavaScript", jsDef.getDisplayName());
        assertEquals("//", jsDef.getLineCommentPrefix());

        LanguageDescriptor htmlDef = hub.getDescriptorForExtension("html");
        assertNotNull(htmlDef);
        assertEquals("HTML", htmlDef.getDisplayName());
        assertEquals("<!--", htmlDef.getBlockCommentStart());
    }

    @Test
    public void testCustomLanguageDefinitionRegistration() {
        LanguageHub hub = LanguageHub.getInstance();

        LanguageDescriptor pythonDef = LanguageDescriptor.builder("python")
                .displayName("Python")
                .addExtension("py")
                .lineComment("#")
                .fileType(FileType.TEXT)
                .build();

        hub.registerDescriptor(pythonDef);

        LanguageDescriptor retrieved = hub.getDescriptor("python");
        assertNotNull(retrieved);
        assertEquals("Python", retrieved.getDisplayName());
        assertEquals("#", retrieved.getLineCommentPrefix());

        LanguageDescriptor byExt = hub.getDescriptorForExtension("py");
        assertNotNull(byExt);
        assertEquals("Python", byExt.getDisplayName());

        FileType resolvedType = FileType.fromExtension("py");
        assertEquals(FileType.TEXT, resolvedType);
    }
}
