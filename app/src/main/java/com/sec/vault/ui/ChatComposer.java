package com.sec.vault.ui;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageButton;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.sec.vault.R;

/** Shared chat composer: IME lift, mic ↔ send swap, actionSend. */
final class ChatComposer {
    private ChatComposer() {}

    static void bind(View root, EditText input, ImageButton send, Runnable onSend) {
        View composer = root.findViewById(R.id.composerBar);
        ImageButton mic = root.findViewById(R.id.btnMic);
        final int baseBottom = composer != null ? composer.getPaddingBottom() : 0;

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            int lift = Math.max(0, ime.bottom - sys.bottom);
            if (composer != null) {
                composer.setPadding(
                        composer.getPaddingLeft(),
                        composer.getPaddingTop(),
                        composer.getPaddingRight(),
                        baseBottom + lift);
            }
            return insets;
        });
        ViewCompat.requestApplyInsets(root);

        Runnable refreshSend = () -> {
            boolean ok = input.getText() != null && !input.getText().toString().trim().isEmpty();
            send.setEnabled(ok);
            if (ok) {
                send.setVisibility(View.VISIBLE);
                if (mic != null) mic.setVisibility(View.GONE);
            } else {
                send.setVisibility(View.GONE);
                if (mic != null) mic.setVisibility(View.VISIBLE);
            }
        };
        refreshSend.run();
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                refreshSend.run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                if (send.isEnabled()) onSend.run();
                return true;
            }
            return false;
        });
        send.setOnClickListener(v -> {
            if (!send.isEnabled()) return;
            Motion.press(send);
            onSend.run();
        });
    }
}
