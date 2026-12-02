package com.cocode.vcode.ide.ui.settings

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import com.cocode.vcode.ide.core.formatting.ProseWrap
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.di.IdeAppGraph
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class FormatterSettingsScreenTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        IdeAppGraph.resetForTest()
    }

    @Test
    fun composeScreenRendersInLightAndDarkThemesWithProjectBanner() {
        val projectRoot = tempFolder.newFolder("project")
        File(projectRoot, ".formatterrc").writeText("semi: false\n")

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val composeView = ComposeView(activity)
        composeView.setContent {
            VCodeTheme(darkTheme = true) {
                FormatterSettingsScreen(
                    settings = AppSettings(),
                    projectRoot = projectRoot,
                    onUpdateSettings = {},
                    onResetDefaults = {},
                    onSaveProjectRc = {},
                    onBack = {}
                )
            }
        }
        activity.setContentView(composeView)
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        composeView.layout(0, 0, 1080, 1920)
        assertTrue(composeView.measuredHeight > 0)

        composeView.setContent {
            VCodeTheme(darkTheme = false) {
                FormatterSettingsScreen(
                    settings = AppSettings().apply {
                        formatSingleQuote = true
                        formatSemi = false
                    },
                    projectRoot = null,
                    onUpdateSettings = {},
                    onResetDefaults = {},
                    onSaveProjectRc = {},
                    onBack = {}
                )
            }
        }
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        composeView.layout(0, 0, 1080, 1920)
        assertTrue(composeView.measuredHeight > 0)
    }

    @Test
    fun settingsServicePersistsFormatterSettings() {
        val rootDir = tempFolder.newFolder("graph")
        val graph = IdeAppGraph.createForTest(rootDir)
        val service = graph.settingsService

        val updated = AppSettings().apply {
            formatOnSave = true
            formatPrintWidth = 100
            formatSingleQuote = true
            formatProseWrap = ProseWrap.ALWAYS
        }
        service.saveSettings(updated)

        val reloaded = service.loadSettings()
        assertTrue(reloaded.formatOnSave)
        assertEquals(100, reloaded.formatPrintWidth)
        assertTrue(reloaded.formatSingleQuote)
        assertEquals(ProseWrap.ALWAYS, reloaded.formatProseWrap)
    }
}
