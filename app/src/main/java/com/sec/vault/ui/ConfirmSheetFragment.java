package com.sec.vault.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.sec.vault.R;

/** Confirm / cancel bottom sheet. Result via {@link #REQUEST_KEY}. */
public class ConfirmSheetFragment extends BottomSheetDialogFragment {
    public static final String REQUEST_KEY = "confirm_sheet_result";
    public static final String RESULT_TAG = "tag";
    public static final String RESULT_CONFIRMED = "confirmed";

    private static final String ARG_TAG = "tag";
    private static final String ARG_TITLE = "title";
    private static final String ARG_MESSAGE = "message";
    private static final String ARG_PRIMARY = "primary";
    private static final String ARG_DANGER = "danger";

    public static ConfirmSheetFragment newInstance(
            String tag, String title, String message, String primary, boolean danger) {
        ConfirmSheetFragment f = new ConfirmSheetFragment();
        Bundle b = new Bundle();
        b.putString(ARG_TAG, tag);
        b.putString(ARG_TITLE, title);
        b.putString(ARG_MESSAGE, message);
        b.putString(ARG_PRIMARY, primary);
        b.putBoolean(ARG_DANGER, danger);
        f.setArguments(b);
        return f;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_SEC_BottomSheet);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_confirm, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = requireArguments();
        ((TextView) view.findViewById(R.id.confirmTitle)).setText(args.getString(ARG_TITLE));
        ((TextView) view.findViewById(R.id.confirmMessage)).setText(args.getString(ARG_MESSAGE));
        MaterialButton primary = view.findViewById(R.id.confirmPrimary);
        primary.setText(args.getString(ARG_PRIMARY));
        if (args.getBoolean(ARG_DANGER)) {
            primary.setBackgroundTintList(
                    ContextCompat.getColorStateList(requireContext(), R.color.danger));
            primary.setTextColor(ContextCompat.getColor(requireContext(), R.color.bg));
        }
        view.findViewById(R.id.confirmClose).setOnClickListener(v -> dismiss());
        view.findViewById(R.id.confirmCancel).setOnClickListener(v -> dismiss());
        primary.setOnClickListener(v -> {
            Bundle result = new Bundle();
            result.putString(RESULT_TAG, args.getString(ARG_TAG));
            result.putBoolean(RESULT_CONFIRMED, true);
            getParentFragmentManager().setFragmentResult(REQUEST_KEY, result);
            dismiss();
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        SheetExpand.expand(this);
    }
}
