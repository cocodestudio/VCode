package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * SPI discovered via {@link java.util.ServiceLoader} or wired directly by the application
 * composition root so language packs register plugins, index extractors, diagnostic rules,
 * and semantic projection hooks into {@link LanguageHub} without reverse dependencies.
 */
public interface LanguagePackRegistrar {

    void register(@NonNull LanguageHub hub);
}
