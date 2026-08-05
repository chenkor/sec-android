package com.sec.vault.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.data.LocalStore;

public class BridgesSheetFragment extends BottomSheetDialogFragment {
    public static BridgesSheetFragment newInstance() {
        return new BridgesSheetFragment();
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
        return inflater.inflate(R.layout.bottom_sheet_bridges, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        field = view.findViewById(R.id.bridgesField);
        LocalStore store = SecApp.get().store();
        field.setText(store.torBridges());

        view.findViewById(R.id.btnBridgesClose).setOnClickListener(v -> dismiss());
        view.findViewById(R.id.btnBridgesClear).setOnClickListener(v -> {
            field.setText("");
            Toast.makeText(requireContext(), "Cleared", Toast.LENGTH_SHORT).show();
        });
        view.findViewById(R.id.btnBridgesSave).setOnClickListener(v -> {
            String raw = field.getText() == null ? "" : field.getText().toString();
            store.setTorBridges(raw);
            Toast.makeText(requireContext(), "Bridges saved", Toast.LENGTH_SHORT).show();
            dismiss();
        });
        SoftKeyboard.show(this, field);
    }

    @Override
    public void onStart() {
        super.onStart();
        SheetExpand.expand(this);
        SoftKeyboard.show(this, field);
    }
}
