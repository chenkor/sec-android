package com.sec.vault.ui;

import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.sec.vault.R;
import com.sec.vault.crypto.Vault;

public class DuressSheetFragment extends BottomSheetDialogFragment {
    public interface Host {
        void onDuressChanged();
    }

    public static DuressSheetFragment newInstance() {
        return new DuressSheetFragment();
    }

    private EditText field;
    private TextView error;
    private ImageButton toggleBtn;
    private boolean visible;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_SEC_BottomSheet);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_duress, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        field = view.findViewById(R.id.duressField);
        error = view.findViewById(R.id.duressError);
        toggleBtn = view.findViewById(R.id.btnDuressToggle);

        field.setHint(getString(R.string.password_min_chars, Vault.MIN_PASSWORD));
        view.findViewById(R.id.btnDuressClose).setOnClickListener(v -> dismiss());
        toggleBtn.setOnClickListener(v -> toggleVisibility());

        view.findViewById(R.id.btnDuressSet).setOnClickListener(v -> {
            try {
                ((MainActivity) requireActivity()).vault().setDuressPassword(text());
                notifyHost();
                Toast.makeText(requireContext(), "Duress set", Toast.LENGTH_SHORT).show();
                dismiss();
            } catch (Exception e) {
                error.setVisibility(View.VISIBLE);
                error.setText(e.getMessage() == null ? "Failed" : e.getMessage());
            }
        });

        view.findViewById(R.id.btnDuressClear).setOnClickListener(v -> {
            ((MainActivity) requireActivity()).vault().clearDuressPassword();
            notifyHost();
            Toast.makeText(requireContext(), "Duress cleared", Toast.LENGTH_SHORT).show();
            dismiss();
        });

        field.post(() -> SoftKeyboard.show(this, field));
    }

    @Override
    public void onStart() {
        super.onStart();
        SheetExpand.expand(this);
        SoftKeyboard.show(this, field);
    }

    private void toggleVisibility() {
        visible = !visible;
        int type = visible
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        int sel = field.getSelectionEnd();
        field.setInputType(type);
        field.setSelection(Math.max(0, sel));
        toggleBtn.setImageResource(visible ? R.drawable.ic_eye_off : R.drawable.ic_eye);
    }

    private void notifyHost() {
        if (getParentFragment() instanceof Host) {
            ((Host) getParentFragment()).onDuressChanged();
            return;
        }
        if (getParentFragment() != null) {
            for (androidx.fragment.app.Fragment f : getParentFragment().getChildFragmentManager().getFragments()) {
                if (f instanceof Host) {
                    ((Host) f).onDuressChanged();
                    return;
                }
            }
        }
    }

    private String text() {
        return field.getText() == null ? "" : field.getText().toString();
    }
}
