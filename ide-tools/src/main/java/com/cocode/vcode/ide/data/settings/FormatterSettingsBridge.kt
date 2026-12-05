package com.cocode.vcode.ide.data.settings

import com.cocode.vcode.ide.core.formatting.FormatterConfigResolver
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.FormatterOptionsOverlay
import com.cocode.vcode.ide.data.model.AppSettings
import java.io.File

/**
 * Connects [SettingsService] / [AppSettings] in `:ide-tools` to [FormatterConfigResolver] in `:ide-lsp-api`,
 * completing the 4-layer configuration precedence chain:
 *   Defaults -> Global AppSettings -> .vcode/settings.json -> .formatterrc -> per-call overrides.
 */
object FormatterSettingsBridge {

    @JvmStatic
    @JvmOverloads
    fun resolveOptions(
        settings: AppSettings?,
        filePath: String?,
        projectRoot: String?,
        languageId: String? = null,
        callOverrides: FormatterOptionsOverlay = FormatterOptionsOverlay.EMPTY,
        resolver: FormatterConfigResolver = FormatterConfigResolver.INSTANCE
    ): FormatterOptions {
        val globalOverlay = settings?.toGlobalFormatterOverlay() ?: FormatterOptionsOverlay.EMPTY
        val workspaceOverlay = settings?.toWorkspaceFormatterOverlay() ?: FormatterOptionsOverlay.EMPTY
        return resolver.resolve(
            filePath = filePath,
            projectRoot = projectRoot,
            languageId = languageId,
            globalOverlay = globalOverlay,
            workspaceOverlay = workspaceOverlay,
            callOverrides = callOverrides
        )
    }

    @JvmStatic
    @JvmOverloads
    fun resolveOptions(
        settingsService: SettingsService?,
        filePath: String?,
        projectRoot: String?,
        languageId: String? = null,
        callOverrides: FormatterOptionsOverlay = FormatterOptionsOverlay.EMPTY,
        resolver: FormatterConfigResolver = FormatterConfigResolver.INSTANCE
    ): FormatterOptions {
        val globalSettings = settingsService?.loadSettings()
        val projectDir = projectRoot?.let { File(it) }
        val activeSettings = if (settingsService != null && projectDir != null) {
            settingsService.loadMergedSettings(projectDir)
        } else {
            globalSettings
        }
        val globalOverlay = globalSettings?.toGlobalFormatterOverlay() ?: FormatterOptionsOverlay.EMPTY
        val workspaceOverlay = activeSettings?.toWorkspaceFormatterOverlay() ?: FormatterOptionsOverlay.EMPTY
        return resolver.resolve(
            filePath = filePath,
            projectRoot = projectRoot,
            languageId = languageId,
            globalOverlay = globalOverlay,
            workspaceOverlay = workspaceOverlay,
            callOverrides = callOverrides
        )
    }
}
