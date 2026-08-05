package com.sec.vault.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

final class SoftKeyboard {
    private SoftKeyboard() {}

    /** Focus field and force the IME open (BottomSheet / DialogFragment safe). */
    static void show(@Nullable DialogFragment fragment, @Nullable EditText field) {
        if (field == null) return;
        Window window = fragment != null && fragment.getDialog() != null
                ? fragment.getDialog().getWindow() : null;
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.requestFocus();
        Runnable open = () -> {
            if (!field.isAttachedToWindow()) return;
            field.requestFocus();
            InputMethodManager imm = (InputMethodManager)
                    field.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
            }
        };
        // Bottom sheets need a beat after expand before IME sticks.
        field.post(open);
        new Handler(Looper.getMainLooper()).postDelayed(open, 180);
        new Handler(Looper.getMainLooper()).postDelayed(open, 420);
    }

    static void hide(@Nullable View view) {
        if (view == null) return;
        InputMethodManager imm = (InputMethodManager)
                view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }
}
