package com.sec.vault.ui;

import android.widget.FrameLayout;

import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

final class SheetExpand {
    private SheetExpand() {}

    static void expand(@Nullable BottomSheetDialogFragment fragment) {
        if (fragment == null || !(fragment.getDialog() instanceof BottomSheetDialog)) return;
        BottomSheetDialog sheet = (BottomSheetDialog) fragment.getDialog();
        FrameLayout bottom = sheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (bottom != null) {
            bottom.setBackgroundResource(android.R.color.transparent);
            BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bottom);
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setDraggable(true);
        }
        if (sheet.getWindow() != null) {
            sheet.getWindow().setDimAmount(0.6f);
        }
    }
}
