package com.sec.vault.ui;

import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.imageview.ShapeableImageView;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.crypto.SecureClipboard;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.Bech32;
import com.sec.vault.nostr.Hex;

public class PeerSheetFragment extends BottomSheetDialogFragment {
    private static final String ARG_PUBKEY = "pubkey";

    public static PeerSheetFragment newInstance(String pubkeyHex) {
        PeerSheetFragment f = new PeerSheetFragment();
        Bundle args = new Bundle();
        args.putString(ARG_PUBKEY, pubkeyHex);
        f.setArguments(args);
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
        return inflater.inflate(R.layout.bottom_sheet_peer, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        String pubkey = requireArguments().getString(ARG_PUBKEY, "");
        if (pubkey.isEmpty()) {
            dismissAllowingStateLoss();
            return;
        }

        ShapeableImageView avatar = view.findViewById(R.id.sheetAvatar);
        TextView name = view.findViewById(R.id.sheetName);
        TextView npubView = view.findViewById(R.id.sheetNpub);
        TextView hint = view.findViewById(R.id.sheetHint);
        View btnChat = view.findViewById(R.id.btnSheetChat);
        View btnCopy = view.findViewById(R.id.btnSheetCopy);
        View btnClose = view.findViewById(R.id.btnSheetClose);

        name.setText(ProfileUi.nameFor(pubkey, pubkey));
        avatar.setImageBitmap(ProfileUi.avatarFor(pubkey, 192));

        final String npub;
        try {
            npub = Bech32.encode("npub", Hex.decode(pubkey));
        } catch (Exception e) {
            Toast.makeText(requireContext(), "Invalid profile", Toast.LENGTH_SHORT).show();
            dismissAllowingStateLoss();
            return;
        }
        npubView.setText(npub);

        MainActivity act = (MainActivity) requireActivity();
        Identity me = act.vault().getIdentity();
        if (me == null) me = act.nostr().identity();
        boolean self = me != null && pubkey.equalsIgnoreCase(me.pubHex);

        if (self) {
            hint.setVisibility(View.VISIBLE);
            hint.setText(R.string.peer_self);
            btnChat.setEnabled(false);
            btnChat.setAlpha(0.45f);
        }

        btnChat.setOnClickListener(v -> {
            if (self) return;
            try {
                String peer = act.nostr().addContactFromNpub(npub);
                dismiss();
                Fragment parent = getParentFragment();
                if (parent instanceof ShellFragment) {
                    ((ShellFragment) parent).showThread(peer);
                } else {
                    act.openThread(peer);
                }
            } catch (Exception e) {
                Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        btnCopy.setOnClickListener(v -> {
            SecureClipboard.copy(requireContext(), "npub", npub);
            Toast.makeText(requireContext(), "npub copied", Toast.LENGTH_SHORT).show();
        });

        btnClose.setOnLongClickListener(v -> {
            if (self) return true;
            EditText input = new EditText(requireContext());
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            input.setHint(R.string.peer_relay_hint);
            input.setPadding(48, 32, 48, 32);
            for (LocalStore.Contact c : SecApp.get().store().contacts()) {
                if (pubkey.equalsIgnoreCase(c.pubkey) && c.relayUrl != null) {
                    input.setText(c.relayUrl);
                    break;
                }
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle("Private relay")
                    .setMessage("Self-hosted wss:// for this contact. DMs will also be published there.")
                    .setView(input)
                    .setPositiveButton("OK", (d, w) -> {
                        try {
                            LocalStore.Contact c = new LocalStore.Contact();
                            c.pubkey = pubkey;
                            c.npub = npub;
                            String url = input.getText() == null ? "" : input.getText().toString().trim();
                            c.relayUrl = url.isEmpty() ? "" : url;
                            SecApp.get().store().upsertContact(c);
                            Toast.makeText(requireContext(),
                                    url.isEmpty() ? "Relay removed" : "Private relay saved",
                                    Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return true;
        });

        btnClose.setOnClickListener(v -> dismiss());
    }

    @Override
    public void onStart() {
        super.onStart();
        if (!(getDialog() instanceof BottomSheetDialog)) return;
        BottomSheetDialog sheet = (BottomSheetDialog) getDialog();
        FrameLayout bottom = sheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (bottom != null) {
            bottom.setBackgroundResource(android.R.color.transparent);
            BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bottom);
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setDraggable(true);
        }
        if (sheet.getWindow() != null) {
            sheet.getWindow().setDimAmount(0.55f);
        }
    }
}
