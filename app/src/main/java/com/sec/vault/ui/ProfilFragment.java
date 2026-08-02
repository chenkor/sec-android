package com.sec.vault.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.biometric.BiometricManager;
import androidx.fragment.app.Fragment;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.sec.vault.BuildConfig;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.crypto.SecureClipboard;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.NostrService;
import com.sec.vault.nostr.RelayPinner;
import com.sec.vault.nostr.RelayPool;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ProfilFragment extends Fragment implements NostrService.UiListener {
    private LinearLayout relayContainer;
    private LinearLayout circleContainer;
    private TextView pinStatus;
    private ImageView avatar;
    private TextView handle;
    private TextView clearAvatarBtn;
    private boolean bindingSwitches;
    private Identity identity;

    private final ActivityResultLauncher<String> pickImage =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::onImagePicked);

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_profil, container, false);
        ImageView qr = v.findViewById(R.id.qrImage);
        avatar = v.findViewById(R.id.profileAvatar);
        handle = v.findViewById(R.id.profileHandle);
        TextView npub = v.findViewById(R.id.npubText);
        clearAvatarBtn = v.findViewById(R.id.btnClearAvatar);
        relayContainer = v.findViewById(R.id.relayContainer);
        circleContainer = v.findViewById(R.id.circleContainer);
        pinStatus = v.findViewById(R.id.pinStatus);
        MaterialSwitch swPwd = v.findViewById(R.id.switchPassword);
        MaterialSwitch swBio = v.findViewById(R.id.switchBiometric);
        MaterialSwitch swTor = v.findViewById(R.id.switchTor);
        MaterialSwitch swTorOnly = v.findViewById(R.id.switchTorOnly);
        MaterialSwitch swPin = v.findViewById(R.id.switchPinning);
        MainActivity act = (MainActivity) requireActivity();
        LocalStore store = SecApp.get().store();
        identity = act.vault().getIdentity();
        if (identity == null) identity = act.nostr().identity();

        if (identity != null) {
            npub.setText(identity.npub);
            try {
                qr.setImageBitmap(makeQr("nostr:" + identity.npub, 512));
            } catch (Exception e) {
                Toast.makeText(requireContext(), "QR: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
            v.findViewById(R.id.btnCopy).setOnClickListener(view -> {
                SecureClipboard.copy(requireContext(), "npub", identity.npub);
                Toast.makeText(requireContext(), "npub copié", Toast.LENGTH_SHORT).show();
            });
        }

        refreshIdentityUi();

        v.findViewById(R.id.avatarTap).setOnClickListener(view -> pickImage.launch("image/*"));
        v.findViewById(R.id.btnEditName).setOnClickListener(view -> askName());
        clearAvatarBtn.setOnClickListener(view -> {
            SecApp.get().store().clearAvatar();
            refreshIdentityUi();
            notifyShell();
            Toast.makeText(requireContext(), "Avatar retiré", Toast.LENGTH_SHORT).show();
        });
        v.findViewById(R.id.btnLock).setOnClickListener(view -> act.lockEverything());
        v.findViewById(R.id.btnEditRelays).setOnClickListener(view -> editRelays(act));
        v.findViewById(R.id.btnNewCircle).setOnClickListener(view -> createCircle(act));
        v.findViewById(R.id.btnAutoLock).setOnClickListener(view -> pickAutoLock(act));

        bindingSwitches = true;
        swPwd.setChecked(act.vault().isPasswordRequired());
        swBio.setChecked(act.vault().isBiometricRequired());
        swTor.setChecked(store.isTorEnabled());
        swTorOnly.setChecked(store.isTorOnly());
        swPin.setChecked(store.isPinningEnabled());
        bindingSwitches = false;

        swPwd.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            if (isChecked) askNewPassword(act, swPwd);
            else {
                try {
                    act.vault().disablePassword();
                    Toast.makeText(requireContext(), "Mot de passe désactivé", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    bindingSwitches = true;
                    swPwd.setChecked(true);
                    bindingSwitches = false;
                    Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });

        swBio.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            if (isChecked) {
                int can = BiometricManager.from(requireContext())
                        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG
                                | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
                if (can != BiometricManager.BIOMETRIC_SUCCESS) {
                    bindingSwitches = true;
                    swBio.setChecked(false);
                    bindingSwitches = false;
                    Toast.makeText(requireContext(), "Biométrie indisponible", Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            try {
                act.vault().setBiometricRequired(isChecked);
                Toast.makeText(requireContext(),
                        isChecked
                                ? (act.vault().isBiometricCryptoGate()
                                ? "Empreinte = porte crypto Keystore"
                                : "Empreinte activée (mot de passe reste la porte crypto)")
                                : "Empreinte désactivée",
                        Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                bindingSwitches = true;
                swBio.setChecked(!isChecked);
                bindingSwitches = false;
                Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        swTor.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            store.setTorEnabled(isChecked);
            if (!isChecked) {
                bindingSwitches = true;
                swTorOnly.setChecked(false);
                bindingSwitches = false;
                store.setTorOnly(false);
            }
            act.nostr().reconnect();
            Toast.makeText(requireContext(),
                    !isChecked ? "Tor désactivé"
                            : "Tor intégré — bootstrap en cours…",
                    Toast.LENGTH_LONG).show();
        });

        swTorOnly.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            if (isChecked && !store.isTorEnabled()) {
                bindingSwitches = true;
                swTor.setChecked(true);
                bindingSwitches = false;
                store.setTorEnabled(true);
            }
            store.setTorOnly(isChecked);
            act.nostr().reconnect();
            Toast.makeText(requireContext(),
                    !isChecked ? "Tor only désactivé"
                            : "Tor only — aucun trafic hors Tor",
                    Toast.LENGTH_LONG).show();
        });

        swPin.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            store.setPinningEnabled(isChecked);
            if (!isChecked) store.clearRelayPins();
            act.nostr().pool().setPinner(new RelayPinner(store));
            act.nostr().reconnect();
            refreshPinStatus();
            Toast.makeText(requireContext(),
                    isChecked ? "Pinning TOFU activé" : "Pinning off · pins effacés",
                    Toast.LENGTH_SHORT).show();
        });

        TextView version = v.findViewById(R.id.profileVersion);
        version.setText("SEC " + BuildConfig.VERSION_NAME);

        refreshRelays();
        refreshCircles();
        refreshPinStatus();
        return v;
    }

    private void createCircle(MainActivity act) {
        EditText input = new EditText(requireContext());
        input.setHint("Nom du cercle (ex: amis, orga)");
        input.setPadding(48, 32, 48, 32);
        new AlertDialog.Builder(requireContext())
                .setTitle("Identité jetable")
                .setMessage("Nouveau npub. Ne le réutilise nulle part ailleurs.")
                .setView(input)
                .setPositiveButton("Créer", (d, w) -> {
                    try {
                        String label = input.getText() == null ? "" : input.getText().toString();
                        Identity next = act.circles().createDisposable(label);
                        identity = next;
                        act.restartSession();
                        Toast.makeText(requireContext(), "Cercle actif · " + next.npub.substring(0, 16) + "…",
                                Toast.LENGTH_LONG).show();
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void refreshCircles() {
        if (circleContainer == null) return;
        circleContainer.removeAllViews();
        MainActivity act = (MainActivity) requireActivity();
        Identity me = act.vault().getIdentity();
        for (LocalStore.Circle c : act.circles().list()) {
            boolean active = me != null && c.pubHex != null && c.pubHex.equalsIgnoreCase(me.pubHex);
            TextView row = new TextView(requireContext());
            row.setText((active ? "● " : "○ ") + (c.label == null ? "Cercle" : c.label)
                    + "\n" + (c.npub == null ? c.pubHex : c.npub));
            row.setTextColor(Color.parseColor(active ? "#3DFF9A" : "#C8C8C8"));
            row.setTextSize(11f);
            row.setPadding(0, 10, 0, 10);
            if (!active) {
                row.setOnClickListener(v -> {
                    new AlertDialog.Builder(requireContext())
                            .setTitle(c.label)
                            .setItems(new CharSequence[]{"Activer", "Supprimer", "Annuler"}, (d, which) -> {
                                try {
                                    if (which == 0) {
                                        identity = act.circles().switchTo(c.pubHex);
                                        act.restartSession();
                                    } else if (which == 1) {
                                        act.circles().deleteCircle(c.pubHex);
                                        refreshCircles();
                                    }
                                } catch (Exception e) {
                                    Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                                }
                            })
                            .show();
                });
            }
            circleContainer.addView(row);
        }
        if (circleContainer.getChildCount() == 0) {
            TextView empty = new TextView(requireContext());
            empty.setText("Aucune identité secondaire");
            empty.setTextColor(Color.parseColor("#7A7A7A"));
            empty.setTextSize(11f);
            circleContainer.addView(empty);
        }
    }

    private void refreshPinStatus() {
        if (pinStatus == null) return;
        LocalStore store = SecApp.get().store();
        if (!store.isPinningEnabled()) {
            pinStatus.setText("Pinning désactivé");
            return;
        }
        List<String> lines = new RelayPinner(store).statusLines(store.relays());
        pinStatus.setText(lines.isEmpty() ? "TOFU — pins au premier connect" : String.join("\n", lines));
    }

    private void pickAutoLock(MainActivity act) {
        String[] labels = new String[]{"Immédiat", "30 s", "1 min", "2 min", "5 min"};
        int[] values = new int[]{0, 30, 60, 120, 300};
        new AlertDialog.Builder(requireContext())
                .setTitle("Verrouillage auto (arrière-plan)")
                .setItems(labels, (d, which) -> {
                    SecApp.get().store().setAutoLockSeconds(values[which]);
                    Toast.makeText(requireContext(), "Auto-lock · " + labels[which], Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void editRelays(MainActivity act) {
        LocalStore store = SecApp.get().store();
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(4);
        input.setPadding(48, 32, 48, 32);
        StringBuilder sb = new StringBuilder();
        for (String r : store.relays()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(r);
        }
        input.setText(sb.toString());
        new AlertDialog.Builder(requireContext())
                .setTitle("Relays")
                .setMessage("Un wss:// par ligne. Moins = moins d’IP exposées.")
                .setView(input)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    String raw = input.getText() == null ? "" : input.getText().toString();
                    List<String> list = new ArrayList<>();
                    for (String line : raw.split("\n")) {
                        String t = line.trim();
                        if (!t.isEmpty()) list.add(t);
                    }
                    if (list.isEmpty()) list.addAll(Arrays.asList(LocalStore.DEFAULT_RELAYS));
                    store.setRelays(list);
                    act.nostr().reconnect();
                    refreshRelays();
                    Toast.makeText(requireContext(), list.size() + " relays", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void refreshIdentityUi() {
        if (identity == null || handle == null) return;
        handle.setText(ProfileUi.myName(identity));
        avatar.setImageBitmap(ProfileUi.myAvatar(identity, 256));
        clearAvatarBtn.setVisibility(
                SecApp.get().store().hasCustomAvatar() ? View.VISIBLE : View.GONE);
    }

    private void askName() {
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setHint(R.string.name_hint);
        input.setText(SecApp.get().store().getDisplayName());
        input.setPadding(48, 32, 48, 32);
        new AlertDialog.Builder(requireContext())
                .setTitle("Ton nom")
                .setMessage("Visible par tes contacts (métadonnées kind 0).")
                .setView(input)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    try {
                        String name = input.getText().toString().trim();
                        ((MainActivity) requireActivity()).nostr().publishProfile(name);
                        refreshIdentityUi();
                        notifyShell();
                        Toast.makeText(requireContext(),
                                name.isEmpty() ? "Nom retiré" : "Nom enregistré",
                                Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void onImagePicked(Uri uri) {
        if (uri == null) return;
        try (InputStream in = requireContext().getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("Image illisible");
            Bitmap bmp = BitmapFactory.decodeStream(in);
            if (bmp == null) throw new IllegalStateException("Format non supporté");
            byte[] data = ProfileUi.compressAvatar(bmp);
            SecApp.get().store().setAvatarBytes(data);
            refreshIdentityUi();
            notifyShell();
            Toast.makeText(requireContext(), "Avatar enregistré", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void notifyShell() {
        onProfileUpdated();
    }

    private void askNewPassword(MainActivity act, MaterialSwitch swPwd) {
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Mot de passe (6+)");
        input.setPadding(48, 32, 48, 32);
        new AlertDialog.Builder(requireContext())
                .setTitle("Porte crypto")
                .setMessage("Le coffre sera chiffré avec ce mot de passe. Sans lui, les secrets sont illisibles.")
                .setView(input)
                .setPositiveButton("Activer", (d, w) -> {
                    try {
                        act.vault().enablePassword(input.getText().toString());
                        Toast.makeText(requireContext(), "Mot de passe = porte crypto", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        bindingSwitches = true;
                        swPwd.setChecked(false);
                        bindingSwitches = false;
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Annuler", (d, w) -> {
                    bindingSwitches = true;
                    swPwd.setChecked(false);
                    bindingSwitches = false;
                })
                .setOnCancelListener(d -> {
                    bindingSwitches = true;
                    swPwd.setChecked(false);
                    bindingSwitches = false;
                })
                .show();
    }

    private void refreshRelays() {
        if (relayContainer == null) return;
        relayContainer.removeAllViews();
        for (RelayPool.RelayState r : ((MainActivity) requireActivity()).nostr().pool().details()) {
            TextView row = new TextView(requireContext());
            String mark = "on".equals(r.state) ? "● " : "wait".equals(r.state) ? "◌ " : "○ ";
            row.setText(mark + r.url.replace("wss://", ""));
            row.setTextColor(Color.parseColor("on".equals(r.state) ? "#3DFF9A" : "#7A7A7A"));
            row.setTextSize(11f);
            row.setPadding(0, 8, 0, 8);
            relayContainer.addView(row);
        }
        if (relayContainer.getChildCount() == 0) {
            TextView row = new TextView(requireContext());
            boolean tor = SecApp.get().store().isTorEnabled();
            boolean live = ((MainActivity) requireActivity()).nostr().pool().isProxyLive();
            row.setText(tor && !live
                    ? "Tor bootstrap… (relays ensuite)"
                    : "Aucun relay");
            row.setTextColor(Color.parseColor("#7A7A7A"));
            row.setTextSize(11f);
            relayContainer.addView(row);
        }
    }

    private Bitmap makeQr(String content, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new HashMap<>();
        hints.put(EncodeHintType.MARGIN, 1);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        var matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            int offset = y * w;
            for (int x = 0; x < w; x++) {
                pixels[offset + x] = matrix.get(x, y) ? 0xFF111111 : 0xFFFFFFFF;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, w, 0, 0, w, h);
        return bmp;
    }

    @Override public void onResume() {
        super.onResume();
        MainActivity act = (MainActivity) requireActivity();
        identity = act.vault().getIdentity();
        if (identity == null) identity = act.nostr().identity();
        act.nostr().addUiListener(this);
        refreshIdentityUi();
        refreshRelays();
        refreshCircles();
        refreshPinStatus();
    }

    @Override public void onPause() {
        super.onPause();
        ((MainActivity) requireActivity()).nostr().removeUiListener(this);
    }

    @Override public void onFeedUpdated() {}
    @Override public void onInboxUpdated() {}
    @Override public void onStatus(String label, String kind) {}
    @Override public void onRelaysChanged() { refreshRelays(); }

    @Override
    public void onProfileUpdated() {
        refreshIdentityUi();
        Fragment parent = getParentFragment();
        if (parent instanceof ShellFragment) {
            ((ShellFragment) parent).refreshIdentityHeader();
        }
    }
}
