package com.sec.vault.ui;

import android.app.Dialog;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.button.MaterialButton;
import com.sec.vault.R;
import com.sec.vault.crypto.Vault;

/** Full-screen ceremony to enable the password crypto gate. */
public class PasswordGateFragment extends DialogFragment {
    public interface Host {
        void onPasswordGateResult(boolean enabled);
    }

    public static PasswordGateFragment newInstance() {
        return new PasswordGateFragment();
    }

    private EditText pwdField;
    private EditText pwdConfirm;
    private View strengthBar;
    private TextView strengthLabel;
    private TextView error;
    private MaterialButton enableBtn;
    private ImageButton toggleBtn;
    private boolean visible;
    private boolean finishedOk;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_SEC_FullScreenDialog);
        setCancelable(true);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.dialog_password_gate, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        pwdField = view.findViewById(R.id.pwdField);
        pwdConfirm = view.findViewById(R.id.pwdConfirm);
        strengthBar = view.findViewById(R.id.pwdStrengthBar);
        strengthLabel = view.findViewById(R.id.pwdStrengthLabel);
        error = view.findViewById(R.id.pwdError);
        enableBtn = view.findViewById(R.id.btnPwdEnable);
        toggleBtn = view.findViewById(R.id.btnPwdToggle);

        pwdField.setHint(getString(R.string.password_min_chars, Vault.MIN_PASSWORD));

        view.findViewById(R.id.btnPwdClose).setOnClickListener(v -> dismiss());
        toggleBtn.setOnClickListener(v -> toggleVisibility());
        enableBtn.setOnClickListener(v -> submit());

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refreshState(); }
        };
        pwdField.addTextChangedListener(watcher);
        pwdConfirm.addTextChangedListener(watcher);

        pwdConfirm.setOnEditorActionListener((v, actionId, event) -> {
            if (enableBtn.isEnabled()) {
                submit();
                return true;
            }
            return false;
        });

        refreshState();
        Motion.enterGate(view);
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog d = getDialog();
        if (d != null && d.getWindow() != null) {
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        SoftKeyboard.show(this, pwdField);
    }

    @Override
    public void onDismiss(@NonNull android.content.DialogInterface dialog) {
        super.onDismiss(dialog);
        Host host = findHost();
        if (host != null) host.onPasswordGateResult(finishedOk);
    }

    private Host findHost() {
        if (getParentFragment() instanceof Host) return (Host) getParentFragment();
        if (getTargetFragment() instanceof Host) return (Host) getTargetFragment();
        if (getActivity() instanceof Host) return (Host) getActivity();
        // ProfilFragment may be nested under ShellFragment
        if (getParentFragment() != null) {
            for (androidx.fragment.app.Fragment f : getParentFragment().getChildFragmentManager().getFragments()) {
                if (f instanceof Host) return (Host) f;
            }
        }
        return null;
    }

    private void toggleVisibility() {
        visible = !visible;
        int type = visible
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        int sel = pwdField.getSelectionEnd();
        pwdField.setInputType(type);
        pwdConfirm.setInputType(type);
        pwdField.setSelection(Math.max(0, sel));
        toggleBtn.setImageResource(visible ? R.drawable.ic_eye_off : R.drawable.ic_eye);
        toggleBtn.setContentDescription(getString(visible ? R.string.password_hide : R.string.password_show));
    }

    private void refreshState() {
        String a = text(pwdField);
        String b = text(pwdConfirm);
        int score = score(a);
        updateStrength(score, a.length());

        boolean longEnough = a.length() >= Vault.MIN_PASSWORD;
        boolean match = !b.isEmpty() && a.equals(b);
        boolean ok = longEnough && match;

        if (!b.isEmpty() && !a.equals(b)) {
            error.setVisibility(View.VISIBLE);
            error.setText(R.string.password_mismatch);
        } else {
            error.setVisibility(View.GONE);
        }

        enableBtn.setEnabled(ok);
        enableBtn.setAlpha(ok ? 1f : 0.45f);
    }

    private void updateStrength(int score, int len) {
        float fraction = Math.min(1f, score / 3f);
        strengthBar.post(() -> {
            View track = (View) strengthBar.getParent();
            int w = track.getWidth();
            ViewGroup.LayoutParams lp = strengthBar.getLayoutParams();
            lp.width = Math.max(0, Math.round(w * fraction));
            strengthBar.setLayoutParams(lp);
        });

        int color;
        int label;
        if (len < Vault.MIN_PASSWORD) {
            color = R.color.danger;
            label = R.string.password_strength_weak;
        } else if (score < 3) {
            color = R.color.status_wait;
            label = R.string.password_strength_ok;
        } else {
            color = R.color.accent;
            label = R.string.password_strength_strong;
        }
        android.graphics.drawable.Drawable fill =
                ContextCompat.getDrawable(requireContext(), R.drawable.bg_strength_fill);
        if (fill != null) {
            fill = fill.mutate();
            fill.setTint(ContextCompat.getColor(requireContext(), color));
            strengthBar.setBackground(fill);
        }
        strengthLabel.setText(label);
        strengthLabel.setTextColor(ContextCompat.getColor(requireContext(), color));
    }

    /** 0. 3 heuristic: length + variety. */
    private static int score(String s) {
        if (s == null || s.isEmpty()) return 0;
        int pts = 0;
        if (s.length() >= Vault.MIN_PASSWORD) pts++;
        if (s.length() >= 16) pts++;
        boolean upper = false, lower = false, digit = false, other = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isUpperCase(c)) upper = true;
            else if (Character.isLowerCase(c)) lower = true;
            else if (Character.isDigit(c)) digit = true;
            else other = true;
        }
        int kinds = (upper ? 1 : 0) + (lower ? 1 : 0) + (digit ? 1 : 0) + (other ? 1 : 0);
        if (kinds >= 3) pts++;
        return Math.min(3, pts);
    }

    private void submit() {
        String a = text(pwdField);
        String b = text(pwdConfirm);
        if (a.length() < Vault.MIN_PASSWORD) {
            error.setVisibility(View.VISIBLE);
            error.setText(getString(R.string.password_min_chars, Vault.MIN_PASSWORD));
            return;
        }
        if (!a.equals(b)) {
            error.setVisibility(View.VISIBLE);
            error.setText(R.string.password_mismatch);
            return;
        }
        try {
            MainActivity act = (MainActivity) requireActivity();
            act.vault().enablePassword(a);
            finishedOk = true;
            Toast.makeText(requireContext(), "Password gate on", Toast.LENGTH_SHORT).show();
            dismiss();
        } catch (Exception e) {
            error.setVisibility(View.VISIBLE);
            error.setText(e.getMessage() == null ? "Failed" : e.getMessage());
        }
    }

    private static String text(EditText e) {
        return e.getText() == null ? "" : e.getText().toString();
    }
}
