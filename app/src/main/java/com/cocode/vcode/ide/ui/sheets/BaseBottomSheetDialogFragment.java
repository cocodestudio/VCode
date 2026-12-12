package com.cocode.vcode.ide.ui.sheets;

import android.app.Dialog;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

/**
 * Base class for bottom sheet dialogs providing consistent tablet width caps,
 * navigation-bar/IME window insets, and soft-input resize handling.
 */
public class BaseBottomSheetDialogFragment extends BottomSheetDialogFragment {

    private boolean hasCapturedInitialPadding = false;
    private int initialContainerBottom = 0;
    private int initialSheetBottom = 0;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        return new BottomSheetDialog(requireContext(), getTheme()) {
            @Override
            public void onAttachedToWindow() {
                super.onAttachedToWindow();
                // Re-apply after Material's onAttachedToWindow() so edge-to-edge and window flags stick.
                applyInsetController(this);
            }
        };
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            BottomSheetDialog bottomSheetDialog = (BottomSheetDialog) dialog;
            applyInsetController(bottomSheetDialog);

            View bottomSheet = bottomSheetDialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                int maxWidth = getResources().getDimensionPixelSize(com.cocode.vcode.ide.editor.ui.R.dimen.bottom_sheet_max_width);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(bottomSheet);
                if (maxWidth > 0) {
                    behavior.setMaxWidth(maxWidth);
                    ViewGroup.LayoutParams lp = bottomSheet.getLayoutParams();
                    if (lp instanceof CoordinatorLayout.LayoutParams) {
                        CoordinatorLayout.LayoutParams clp = (CoordinatorLayout.LayoutParams) lp;
                        clp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
                        bottomSheet.setLayoutParams(clp);
                    }
                }

                boolean hasSoftInput = expectsSoftInput() || containsEditText(bottomSheet);
                if (hasSoftInput) {
                    behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                    behavior.setSkipCollapsed(true);
                }
            }
        }
    }

    private void applyInsetController(@NonNull BottomSheetDialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false);
            int stateBits = window.getAttributes().softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE;
            window.setSoftInputMode(stateBits | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        View container = dialog.findViewById(com.google.android.material.R.id.container);
        View coordinator = dialog.findViewById(com.google.android.material.R.id.coordinator);
        View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (container == null || bottomSheet == null) {
            return;
        }

        // Prevent CoordinatorLayout.setupForInsets() from interfering or wiping listeners.
        container.setFitsSystemWindows(false);
        if (coordinator != null) {
            coordinator.setFitsSystemWindows(false);
        }

        if (!hasCapturedInitialPadding) {
            initialContainerBottom = container.getPaddingBottom();
            initialSheetBottom = bottomSheet.getPaddingBottom();
            hasCapturedInitialPadding = true;
        }

        ViewCompat.setOnApplyWindowInsetsListener(container, (v, insets) -> {
            int imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            int navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;

            // Lift the entire coordinator + sheet flush above the soft keyboard.
            container.setPadding(
                    container.getPaddingLeft(),
                    container.getPaddingTop(),
                    container.getPaddingRight(),
                    initialContainerBottom + imeBottom);

            // Pad the sheet for the navigation bar only when the keyboard is closed.
            int sheetNavPadding = imeBottom > 0 ? 0 : navBottom;
            bottomSheet.setPadding(
                    bottomSheet.getPaddingLeft(),
                    bottomSheet.getPaddingTop(),
                    bottomSheet.getPaddingRight(),
                    initialSheetBottom + sheetNavPadding);

            Insets origNav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            Insets origIme = insets.getInsets(WindowInsetsCompat.Type.ime());
            return new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.navigationBars(),
                            Insets.of(origNav.left, origNav.top, origNav.right, 0))
                    .setInsets(WindowInsetsCompat.Type.ime(),
                            Insets.of(origIme.left, origIme.top, origIme.right, 0))
                    .build();
        });
        ViewCompat.requestApplyInsets(container);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        hasCapturedInitialPadding = false;
        initialContainerBottom = 0;
        initialSheetBottom = 0;
    }

    /**
     * Subclasses hosting Compose text inputs override this to return {@code true} so
     * {@code SOFT_INPUT_ADJUST_RESIZE} and expanded sheet state apply without an {@link EditText}.
     */
    protected boolean expectsSoftInput() {
        return false;
    }

    private static boolean containsEditText(View view) {
        if (view instanceof EditText) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsEditText(group.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }
}
