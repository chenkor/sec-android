package com.sec.vault.ui;

import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.sec.vault.R;

/**
 * Single-field bottom sheet. Results via {@link #REQUEST_KEY} / {@link #RESULT_ACTION}.
 * Actions: {@link #ACTION_PRIMARY}, {@link #ACTION_SECONDARY}, {@link #ACTION_TERTIARY}.
 */
public class FormSheetFragment extends BottomSheetDialogFragment {
    public static final String REQUEST_KEY = "form_sheet_result";
    public static final String RESULT_TAG = "tag";
    public static final String RESULT_ACTION = "action";
    public static final String RESULT_VALUE = "value";
    public static final String ACTION_PRIMARY = "primary";
    public static final String ACTION_SECONDARY = "secondary";
    public static final String ACTION_TERTIARY = "tertiary";

    private static final String ARG_TAG = "tag";
    private static final String ARG_TITLE = "title";
    private static final String ARG_LEDE = "lede";
    private static final String ARG_HINT = "hint";
    private static final String ARG_VALUE = "value";
    private static final String ARG_PRIMARY = "primary";
    private static final String ARG_SECONDARY = "secondary";
    private static final String ARG_TERTIARY = "tertiary";
    private static final String ARG_INPUT_TYPE = "input_type";
    private static final String ARG_MULTILINE = "multiline";
    private static final String ARG_MONO = "mono";
    private static final String ARG_DANGER = "danger";

    public static FormSheetFragment newInstance(
            String tag, String title, @Nullable String lede,
            @Nullable String hint, @Nullable String value,
            String primary, @Nullable String secondary, @Nullable String tertiary) {
        return newInstance(tag, title, lede, hint, value, primary, secondary, tertiary,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                false, false, false);
    }

    public static FormSheetFragment newInstance(
            String tag, String title, @Nullable String lede,
            @Nullable String hint, @Nullable String value,
            String primary, @Nullable String secondary, @Nullable String tertiary,
            int inputType, boolean multiline, boolean mono, boolean dangerPrimary) {
        FormSheetFragment f = new FormSheetFragment();
        Bundle b = new Bundle();
        b.putString(ARG_TAG, tag);
        b.putString(ARG_TITLE, title);
        b.putString(ARG_LEDE, lede);
        b.putString(ARG_HINT, hint);
        b.putString(ARG_VALUE, value);
        b.putString(ARG_PRIMARY, primary);
        b.putString(ARG_SECONDARY, secondary);
        b.putString(ARG_TERTIARY, tertiary);
        b.putInt(ARG_INPUT_TYPE, inputType);
        b.putBoolean(ARG_MULTILINE, multiline);
        b.putBoolean(ARG_MONO, mono);
        b.putBoolean(ARG_DANGER, dangerPrimary);
        f.setArguments(b);
        return f;
    }

    private EditText field;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_SEC_BottomSheet);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_form, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = requireArguments();
        TextView title = view.findViewById(R.id.formTitle);
        TextView lede = view.findViewById(R.id.formLede);
        field = view.findViewById(R.id.formField);
        MaterialButton primary = view.findViewById(R.id.formPrimary);
        MaterialButton secondary = view.findViewById(R.id.formSecondary);
        MaterialButton tertiary = view.findViewById(R.id.formTertiary);

        title.setText(args.getString(ARG_TITLE, ""));
        String ledeText = args.getString(ARG_LEDE);
        if (ledeText != null && !ledeText.isEmpty()) {
            lede.setVisibility(View.VISIBLE);
            lede.setText(ledeText);
        }

        field.setHint(args.getString(ARG_HINT));
        String value = args.getString(ARG_VALUE);
        if (value != null) field.setText(value);
        int type = args.getInt(ARG_INPUT_TYPE);
        if (args.getBoolean(ARG_MULTILINE)) {
            type |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
            field.setMinLines(5);
            field.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
            field.setImeOptions(EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        } else {
            field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        }
        field.setInputType(type);
        if (args.getBoolean(ARG_MONO)) {
            field.setTypeface(android.graphics.Typeface.MONOSPACE);
            field.setTextSize(13f);
        }

        primary.setText(args.getString(ARG_PRIMARY, getString(R.string.editor_save)));
        if (args.getBoolean(ARG_DANGER)) {
            primary.setBackgroundTintList(ContextCompat.getColorStateList(requireContext(), R.color.danger));
            primary.setTextColor(ContextCompat.getColor(requireContext(), R.color.bg));
        }

        String sec = args.getString(ARG_SECONDARY);
        if (sec != null && !sec.isEmpty()) {
            secondary.setVisibility(View.VISIBLE);
            secondary.setText(sec);
            secondary.setOnClickListener(v -> finish(ACTION_SECONDARY));
        }
        String ter = args.getString(ARG_TERTIARY);
        if (ter != null && !ter.isEmpty()) {
            tertiary.setVisibility(View.VISIBLE);
            tertiary.setText(ter);
            tertiary.setOnClickListener(v -> finish(ACTION_TERTIARY));
        }

        view.findViewById(R.id.formClose).setOnClickListener(v -> dismiss());
        primary.setOnClickListener(v -> finish(ACTION_PRIMARY));
        field.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE && !args.getBoolean(ARG_MULTILINE)) {
                finish(ACTION_PRIMARY);
                return true;
            }
            return false;
        });

        if (value != null && field.getText() != null) {
            field.setSelection(field.getText().length());
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        SheetExpand.expand(this);
        SoftKeyboard.show(this, field);
    }

    @Override
    public void onStop() {
        SoftKeyboard.hide(field);
        super.onStop();
    }

    private void finish(String action) {
        SoftKeyboard.hide(field);
        Bundle result = new Bundle();
        result.putString(RESULT_TAG, requireArguments().getString(ARG_TAG));
        result.putString(RESULT_ACTION, action);
        result.putString(RESULT_VALUE, field.getText() == null ? "" : field.getText().toString());
        getParentFragmentManager().setFragmentResult(REQUEST_KEY, result);
        dismiss();
    }
}
