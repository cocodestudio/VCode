package com.cocode.vcode.ide.ui.sheets.editor

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.lsp.LspEditorBridge
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.editor.EditorViewModel
import com.cocode.vcode.ide.ui.editor.EditorViewModelFactory
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.io.File

/**
 * Bottom sheet dialog listing real-time syntax errors and warnings found in the open file.
 */
class ProblemsBottomSheet : BaseBottomSheetDialogFragment() {

    interface ProblemListener {
        fun onProblemSelected(problem: Problem)
        fun onQuickFixSelected(problem: Problem) {}
        fun onQuickFixSelected(problem: Problem, anchorView: View?) {
            onQuickFixSelected(problem)
        }
    }

    private var listener: ProblemListener? = null
    private var filterFile: File? = null
    private val filteredProblemsState = mutableStateOf<List<Problem>>(emptyList())

    fun setListener(listener: ProblemListener?) {
        this.listener = listener
    }

    fun setFilterFile(file: File?) {
        this.filterFile = file
        if (!isStateSaved) {
            val args = arguments ?: Bundle()
            args.putString(ARG_FILTER_FILE_PATH, file?.absolutePath)
            arguments = args
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (filterFile == null) {
            val savedPath = arguments?.getString(ARG_FILTER_FILE_PATH)
            if (!savedPath.isNullOrEmpty()) {
                filterFile = File(savedPath)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        val bottomSheet = bottomSheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val factory = EditorViewModelFactory(requireContext())
        val viewModel = ViewModelProvider(requireActivity(), factory)[EditorViewModel::class.java]
        viewModel.problems.observe(viewLifecycleOwner) { problems ->
            val target = filterFile
            val filtered = ArrayList<Problem>()
            if (target != null) {
                val direct = viewModel.getProblemsForFile(target)
                if (direct.isNotEmpty()) {
                    filtered.addAll(direct)
                } else if (problems != null) {
                    for (p in problems) {
                        if (p.file != null && FileUtils.isSameFile(p.file, target)) {
                            filtered.add(p)
                        }
                    }
                }
            } else if (problems != null) {
                filtered.addAll(problems)
            }
            filteredProblemsState.value = filtered
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    ProblemsSheetContent(
                        problems = filteredProblemsState.value,
                        onProblemClick = { problem ->
                            emitResult(ACTION_SELECT, problem)
                            listener?.onProblemSelected(problem)
                            dismiss()
                        },
                        onQuickFixClick = { problem ->
                            emitResult(ACTION_QUICK_FIX, problem)
                            dismiss()
                            listener?.onQuickFixSelected(problem, null)
                        }
                    )
                }
            }
        }
    }

    fun triggerFirstQuickFixForTest(): Boolean {
        val target = filteredProblemsState.value.firstOrNull {
            LspEditorBridge.hasCodeActionsForProblem(it, null)
        } ?: return false
        emitResult(ACTION_QUICK_FIX, target)
        dismiss()
        listener?.onQuickFixSelected(target, null)
        return true
    }

    private fun emitResult(action: String, problem: Problem) {
        if (!isAdded) return
        val result = Bundle().apply {
            putString(RESULT_ACTION, action)
            putInt(RESULT_LINE, problem.line)
            putInt(RESULT_COLUMN, problem.column)
            putString(RESULT_FILE_PATH, problem.file?.absolutePath)
        }
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
    }

    companion object {
        private const val ARG_FILTER_FILE_PATH = "filter_file_path"
        const val REQUEST_KEY = "problems_sheet_request"
        const val RESULT_ACTION = "result_action"
        const val ACTION_SELECT = "select"
        const val ACTION_QUICK_FIX = "quick_fix"
        const val RESULT_LINE = "result_line"
        const val RESULT_COLUMN = "result_column"
        const val RESULT_FILE_PATH = "result_file_path"

        @JvmStatic
        @JvmOverloads
        fun newInstance(filterFilePath: String? = null): ProblemsBottomSheet {
            return ProblemsBottomSheet().apply {
                if (!filterFilePath.isNullOrEmpty()) {
                    arguments = Bundle().apply {
                        putString(ARG_FILTER_FILE_PATH, filterFilePath)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProblemsSheetContent(
    problems: List<Problem>,
    onProblemClick: (Problem) -> Unit,
    onQuickFixClick: (Problem) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 22.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.outlineVariant)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.vcode_problems),
                    style = typography.modalTitle,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (problems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp),
                contentAlignment = Alignment.Center
            ) {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_circle_check,
                    title = stringResource(R.string.vcode_no_problems_found),
                    description = stringResource(R.string.vcode_no_problems_found_desc)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 440.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(problems) { item ->
                    val (iconRes, iconTint) = when (item.severity) {
                        Problem.Severity.ERROR -> EditorUiR.drawable.ic_error to colors.accentError
                        Problem.Severity.WARNING -> EditorUiR.drawable.ic_triangle_exclamation to colors.accentWarning
                        else -> EditorUiR.drawable.ic_info to colors.accentPrimary
                    }
                    val fileName = item.file?.name.orEmpty()
                    val location = buildString {
                        append(fileName)
                        append(":")
                        append(item.line)
                        if (item.column > 0) {
                            append(":")
                            append(item.column)
                        }
                    }
                    val hasQuickFix = LspEditorBridge.hasCodeActionsForProblem(item, null)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onProblemClick(item) }
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = iconRes),
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = item.message.orEmpty(),
                                style = typography.body,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            if (hasQuickFix) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { onQuickFixClick(item) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        painter = painterResource(id = EditorUiR.drawable.ic_lightbulb),
                                        contentDescription = stringResource(EditorUiR.string.vcode_quick_fix),
                                        tint = colors.accentWarning,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 24.dp, top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = location,
                                style = typography.description,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
