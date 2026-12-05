package com.cocode.vcode.ide.ui.editor

import com.cocode.vcode.ide.core.model.Problem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ProblemsBottomSheetSyncTest {

    @Test
    fun storageEmulatedAndSdcardAliasesResolveToSameDiagnosticList() {
        val viewModel = EditorViewModelFactory(RuntimeEnvironment.getApplication())
            .create(EditorViewModel::class.java)
        val sdcardFile = File("/sdcard/Projects/demo/index.js")
        val emulatedFile = File("/storage/emulated/0/Projects/demo/index.js")

        val problem = Problem(
            null,
            3,
            1,
            5,
            "Undeclared variable 'foo'",
            Problem.Severity.ERROR
        )

        viewModel.reportProblems(sdcardFile, listOf(problem))

        val fromSdcard = viewModel.getProblemsForFile(sdcardFile)
        val fromEmulated = viewModel.getProblemsForFile(emulatedFile)

        assertEquals(1, fromSdcard.size)
        assertEquals(1, fromEmulated.size)
        assertEquals("Undeclared variable 'foo'", fromEmulated[0].message)
    }
}
