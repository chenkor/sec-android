package com.sec.vault.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.data.LocalStore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class RelaysSheetFragment extends BottomSheetDialogFragment {
    public interface Host {
        void onRelaysChanged();
    }

    public static RelaysSheetFragment newInstance() {
        return new RelaysSheetFragment();
    }

    private EditText field;
    private TextView count;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_SEC_BottomSheet);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_relays, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        field = view.findViewById(R.id.relaysField);
        count = view.findViewById(R.id.relaysCount);

        LocalStore store = SecApp.get().store();
        StringBuilder sb = new StringBuilder();
        for (String r : store.relays()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(r);
        }
        field.setText(sb.toString());
        refreshCount();

        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refreshCount(); }
        });

        view.findViewById(R.id.btnRelaysClose).setOnClickListener(v -> dismiss());
        view.findViewById(R.id.btnPresetDefault).setOnClickListener(v ->
                applyPreset(LocalStore.DEFAULT_RELAYS, "Default preset"));
        view.findViewById(R.id.btnPresetHardened).setOnClickListener(v ->
                applyPreset(LocalStore.HARDENED_RELAYS, "Hardened preset"));
        view.findViewById(R.id.btnRelaysSave).setOnClickListener(v -> save());
        SoftKeyboard.show(this, field);
    }

    @Override
    public void onStart() {
        super.onStart();
        SheetExpand.expand(this);
        SoftKeyboard.show(this, field);
    }

    private void applyPreset(String[] preset, String toast) {
        StringBuilder sb = new StringBuilder();
        for (String r : preset) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(r);
        }
        field.setText(sb.toString());
        refreshCount();
        Toast.makeText(requireContext(), toast, Toast.LENGTH_SHORT).show();
    }

    private void save() {
        List<String> list = parseLines(field.getText() == null ? "" : field.getText().toString());
        if (list.isEmpty()) list.addAll(Arrays.asList(LocalStore.DEFAULT_RELAYS));
        LocalStore store = SecApp.get().store();
        store.setRelays(list);
        MainActivity act = (MainActivity) requireActivity();
        act.nostr().reconnect();
        notifyHost();
        Toast.makeText(requireContext(), list.size() + " relays", Toast.LENGTH_SHORT).show();
        dismiss();
    }

    private void refreshCount() {
        int n = parseLines(field.getText() == null ? "" : field.getText().toString()).size();
        count.setText(getString(R.string.relays_count, n));
    }

    private void notifyHost() {
        if (getParentFragment() instanceof Host) {
            ((Host) getParentFragment()).onRelaysChanged();
            return;
        }
        if (getParentFragment() != null) {
            for (androidx.fragment.app.Fragment f : getParentFragment().getChildFragmentManager().getFragments()) {
                if (f instanceof Host) {
                    ((Host) f).onRelaysChanged();
                    return;
                }
            }
        }
    }

    private static List<String> parseLines(String raw) {
        List<String> list = new ArrayList<>();
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) list.add(t);
        }
        return list;
    }
}
