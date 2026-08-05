package com.sec.vault.ui;

import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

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
    private String pendingRelayPubkey;
    private String pendingRelayNpub;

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

        getParentFragmentManager().setFragmentResultListener(
                FormSheetFragment.REQUEST_KEY, getViewLifecycleOwner(), (key, result) -> {
                    if (!"peer_relay".equals(result.getString(FormSheetFragment.RESULT_TAG))) return;
                    if (!FormSheetFragment.ACTION_PRIMARY.equals(
                            result.getString(FormSheetFragment.RESULT_ACTION))) return;
                    savePeerRelay(result.getString(FormSheetFragment.RESULT_VALUE, ""));
                });

        btnClose.setOnLongClickListener(v -> {
            if (self) return true;
            String current = "";
            for (LocalStore.Contact c : SecApp.get().store().contacts()) {
                if (pubkey.equalsIgnoreCase(c.pubkey) && c.relayUrl != null) {
                    current = c.relayUrl;
                    break;
                }
            }
            pendingRelayPubkey = pubkey;
            pendingRelayNpub = npub;
            FormSheetFragment.newInstance(
                    "peer_relay",
                    getString(R.string.peer_relay_title),
                    getString(R.string.peer_relay_lede),
                    getString(R.string.peer_relay_hint),
                    current,
                    getString(R.string.peer_relay_save),
                    null,
                    null,
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                    false, true, false
            ).show(getParentFragmentManager(), "peer_relay");
            return true;
        });

        btnClose.setOnClickListener(v -> dismiss());
    }

    private void savePeerRelay(String raw) {
        if (pendingRelayPubkey == null || pendingRelayNpub == null) return;
        try {
            LocalStore.Contact c = new LocalStore.Contact();
            c.pubkey = pendingRelayPubkey;
            c.npub = pendingRelayNpub;
            String url = raw == null ? "" : raw.trim();
            c.relayUrl = url.isEmpty() ? "" : url;
            SecApp.get().store().upsertContact(c);
            Toast.makeText(requireContext(),
                    url.isEmpty() ? "Relay removed" : "Private relay saved",
                    Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        SheetExpand.expand(this);
    }
}
