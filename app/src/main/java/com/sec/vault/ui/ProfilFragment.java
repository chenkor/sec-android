package com.sec.vault.ui;

import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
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
import com.sec.vault.crypto.Vault;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.NostrService;
import com.sec.vault.nostr.RelayPinner;
import com.sec.vault.nostr.RelayPool;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

import javax.crypto.Cipher;

public class ProfilFragment extends Fragment implements NostrService.UiListener,
        PasswordGateFragment.Host, DuressSheetFragment.Host, RelaysSheetFragment.Host {
    private MaterialSwitch passwordSwitch;
    private LinearLayout relayContainer;
    private ImageView avatar;
    private TextView handle;
    private TextView clearAvatarBtn;
    private View rowAutoLock;
    private View rowStealth;
    private View rowDuress;
    private View rowPinning;
    private boolean bindingSwitches;
    private Identity identity;

    private final ActivityResultLauncher<String> pickImage =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::onImagePicked);

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_profil, container, false);
        MainActivity act = (MainActivity) requireActivity();
        LocalStore store = SecApp.get().store();

        ImageView qr = v.findViewById(R.id.qrImage);
        avatar = v.findViewById(R.id.profileAvatar);
        handle = v.findViewById(R.id.profileHandle);
        TextView npub = v.findViewById(R.id.npubText);
        clearAvatarBtn = v.findViewById(R.id.btnClearAvatar);
        relayContainer = v.findViewById(R.id.relayContainer);

        for (int cardId : new int[]{R.id.securityCard, R.id.networkCard, R.id.relaysCard,
                R.id.accountsCard, R.id.dangerCard}) {
            v.findViewById(cardId).setClipToOutline(true);
        }

        identity = act.vault().getIdentity();
        if (identity == null) identity = act.nostr().identity();

        if (identity != null) {
            npub.setText(identity.npub);
            try {
                qr.setImageBitmap(makeQr("nostr:" + identity.npub, 280));
            } catch (Exception e) {
                Toast.makeText(requireContext(), "QR: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
            npub.setOnClickListener(view -> {
                SecureClipboard.copy(requireContext(), "npub", identity.npub);
                Toast.makeText(requireContext(), "npub copied", Toast.LENGTH_SHORT).show();
            });
        }

        refreshIdentityUi();

        v.findViewById(R.id.avatarTap).setOnClickListener(view -> pickImage.launch("image/*"));
        v.findViewById(R.id.btnEditName).setOnClickListener(view -> askName());
        clearAvatarBtn.setOnClickListener(view -> {
            store.clearAvatar();
            refreshIdentityUi();
            notifyShell();
            shareProfile(act);
            Toast.makeText(requireContext(), "Avatar removed", Toast.LENGTH_SHORT).show();
        });

        passwordSwitch = bindSwitch(v, R.id.rowPassword,
                R.string.require_password, R.string.password_gate_hint);
        MaterialSwitch swBio = bindSwitch(v, R.id.rowBiometric,
                R.string.require_biometric, R.string.biometric_hint);
        rowAutoLock = bindRow(v, R.id.rowAutoLock,
                R.string.autolock_btn, R.string.autolock_hint, view -> pickAutoLock());
        rowDuress = bindRow(v, R.id.rowDuress,
                R.string.duress_password, R.string.duress_hint,
                view -> DuressSheetFragment.newInstance().show(getChildFragmentManager(), "duress_sheet"));
        rowStealth = bindRow(v, R.id.rowStealth,
                R.string.stealth_launcher, R.string.stealth_hint, view -> toggleStealth(act));
        tint(bindRow(v, R.id.rowLock, R.string.lock_now, 0, view -> act.lockEverything()),
                R.color.accent);

        MaterialSwitch swTor = bindSwitch(v, R.id.rowTor, R.string.tor_orbot, R.string.tor_hint);
        MaterialSwitch swTorOnly = bindSwitch(v, R.id.rowTorOnly,
                R.string.tor_only, R.string.tor_only_hint);
        bindRow(v, R.id.rowBridges, R.string.tor_bridges, 0,
                view -> BridgesSheetFragment.newInstance().show(getChildFragmentManager(), "bridges_sheet"));
        MaterialSwitch swPin = bindSwitch(v, R.id.rowPinning, R.string.cert_pinning, 0);
        rowPinning = v.findViewById(R.id.rowPinning);

        bindRow(v, R.id.rowEditRelays, R.string.edit_relays, 0,
                view -> RelaysSheetFragment.newInstance().show(getChildFragmentManager(), "relays_sheet"));
        bindRow(v, R.id.rowAccounts, R.string.manage_accounts, R.string.circles_hint,
                view -> openAccounts());
        tint(bindRow(v, R.id.rowDestroy, R.string.destroy_vault, R.string.destroy_hint,
                view -> confirmPanic()), R.color.danger);

        bindingSwitches = true;
        LocalStore.Circle meCircle = act.circles().activeCircle();
        // Password wrap is vault-wide; fingerprint re-auth is per account.
        passwordSwitch.setChecked(act.vault().isPasswordRequired());
        swBio.setChecked(meCircle != null && meCircle.requireBio);
        swTor.setChecked(store.isTorEnabled());
        swTorOnly.setChecked(store.isTorOnly());
        swPin.setChecked(store.isPinningEnabled());
        bindingSwitches = false;

        passwordSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            if (isChecked) {
                PasswordGateFragment.newInstance()
                       .show(getChildFragmentManager(), "password_gate");
            } else {
                try {
                    act.vault().disablePassword();
                    act.circles().setActiveRequirePassword(false);
                    Toast.makeText(requireContext(), "Password gate off. Device Keystore only",
                            Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    revertSwitch(passwordSwitch, true);
                    Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });

        getChildFragmentManager().setFragmentResultListener(FormSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    if (!"edit_name".equals(result.getString(FormSheetFragment.RESULT_TAG))) return;
                    String name = result.getString(FormSheetFragment.RESULT_VALUE, "").trim();
                    String action = result.getString(FormSheetFragment.RESULT_ACTION);
                    MainActivity a = (MainActivity) requireActivity();
                    if (FormSheetFragment.ACTION_PRIMARY.equals(action)) {
                        a.nostr().setLocalDisplayName(name);
                        refreshIdentityUi();
                        notifyShell();
                        shareProfile(a);
                        Toast.makeText(requireContext(),
                                name.isEmpty() ? "Name removed" : "Name saved",
                                Toast.LENGTH_SHORT).show();
                    } else if (FormSheetFragment.ACTION_SECONDARY.equals(action)) {
                        try {
                            a.nostr().publishProfile(name);
                            refreshIdentityUi();
                            notifyShell();
                            Toast.makeText(requireContext(), "Published to relays",
                                    Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    }
                });
        getChildFragmentManager().setFragmentResultListener(ConfirmSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    if (!"destroy_vault".equals(result.getString(ConfirmSheetFragment.RESULT_TAG))) return;
                    if (!result.getBoolean(ConfirmSheetFragment.RESULT_CONFIRMED)) return;
                    MainActivity.panicWipe((MainActivity) requireActivity());
                });

        swBio.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitches) return;
            if (isChecked) {
                int can = BiometricManager.from(requireContext())
                       .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG
                                | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
                if (can != BiometricManager.BIOMETRIC_SUCCESS) {
                    revertSwitch(swBio, false);
                    Toast.makeText(requireContext(), "Biometrics unavailable", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (act.vault().needsBiometricCryptoEnable()) {
                    enableBiometricCryptoGate(act, swBio);
                    return;
                }
            }
            try {
                if (isChecked) {
                    act.vault().setBiometricRequired(true);
                    act.circles().setActiveRequireBio(true);
                } else {
                    act.circles().setActiveRequireBio(false);
                    if (!anyAccountRequiresBio(act)) {
                        act.vault().setBiometricRequired(false);
                    }
                }
                Toast.makeText(requireContext(),
                        isChecked
                                ? (act.vault().isBiometricCryptoGate()
                                ? "Fingerprint = Keystore crypto gate"
                                : "Fingerprint on for this account")
                                : "Fingerprint off for this account",
                        Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                revertSwitch(swBio, !isChecked);
                Toast.makeText(requireContext(),
                        e.getMessage() == null ? "Fingerprint error" : e.getMessage(),
                        Toast.LENGTH_SHORT).show();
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
                    !isChecked ? "Tor disabled" : "Built-in Tor. Bootstrapping…",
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
                    !isChecked ? "Tor only disabled" : "Tor only. No non-Tor traffic",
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
                    isChecked ? "TOFU pinning enabled" : "Pinning off · pins cleared",
                    Toast.LENGTH_SHORT).show();
        });

        TextView version = v.findViewById(R.id.profileVersion);
        version.setText("SEC " + BuildConfig.VERSION_NAME);

        refreshRelays();
        refreshPinStatus();
        refreshRowValues();
        return v;
    }

    private View bindRow(View parent, int id, @StringRes int title, @StringRes int subtitle,
                         View.OnClickListener click) {
        View row = parent.findViewById(id);
        ((TextView) row.findViewById(R.id.rowTitle)).setText(title);
        setSubtitle(row, subtitle == 0 ? null : getString(subtitle));
        row.setOnClickListener(click);
        return row;
    }

    private MaterialSwitch bindSwitch(View parent, int id, @StringRes int title,
                                      @StringRes int subtitle) {
        View row = parent.findViewById(id);
        ((TextView) row.findViewById(R.id.rowTitle)).setText(title);
        setSubtitle(row, subtitle == 0 ? null : getString(subtitle));
        MaterialSwitch sw = row.findViewById(R.id.rowSwitch);
        row.setOnClickListener(view -> sw.toggle());
        return sw;
    }

    private void setSubtitle(View row, CharSequence text) {
        TextView tv = row.findViewById(R.id.rowSubtitle);
        tv.setText(text);
        tv.setVisibility(text == null || text.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void setValue(View row, CharSequence text) {
        TextView tv = row.findViewById(R.id.rowValue);
        tv.setText(text);
        tv.setVisibility(text == null || text.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void tint(View row, @ColorRes int color) {
        int c = ContextCompat.getColor(requireContext(), color);
        ((TextView) row.findViewById(R.id.rowTitle)).setTextColor(c);
        ((ImageView) row.findViewById(R.id.rowChevron)).setColorFilter(c);
    }

    /** Trailing values that change while the screen is open. */
    private void refreshRowValues() {
        if (!isAdded()) return;
        LocalStore store = SecApp.get().store();
        if (rowAutoLock != null) {
            setValue(rowAutoLock, autoLockLabel(store.autoLockSeconds()));
        }
        if (rowStealth != null) {
            setValue(rowStealth, getString(store.isStealthLauncher()
                    ? R.string.state_on : R.string.state_off));
        }
        if (rowDuress != null) {
            Vault vault = ((MainActivity) requireActivity()).vault();
            setValue(rowDuress, vault.hasDuress() ? getString(R.string.state_on) : null);
        }
    }

    private String autoLockLabel(int seconds) {
        if (seconds <= 0) return getString(R.string.autolock_off);
        if (seconds < 60) return seconds + " s";
        return (seconds / 60) + " min";
    }

    private void openAccounts() {
        if (getParentFragmentManager().findFragmentByTag("accounts_sheet") != null) return;
        AccountsSheetFragment.newInstance()
               .show(getParentFragmentManager(), "accounts_sheet");
    }

    /** One line, not a per-host dump: pinning is either off, learning, or established. */
    private void refreshPinStatus() {
        if (rowPinning == null) return;
        LocalStore store = SecApp.get().store();
        if (!store.isPinningEnabled()) {
            setSubtitle(rowPinning, getString(R.string.pinning_off));
            return;
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (String url : store.relays()) {
            String host = RelayPinner.hostOf(url);
            if (!host.isEmpty()) hosts.add(host);
        }
        Map<String, String> pins = store.relayPins();
        int pinned = 0;
        for (String host : hosts) {
            if (pins.containsKey(host)) pinned++;
        }
        setSubtitle(rowPinning, pinned == 0
                ? getString(R.string.pinning_tofu)
                : getString(R.string.pinning_count, pinned, hosts.size()));
    }

    private void pickAutoLock() {
        String[] labels = {getString(R.string.autolock_off), "30 s", "1 min", "5 min", "15 min"};
        int[] values = {0, 30, 60, 300, 900};
        new AlertDialog.Builder(requireContext())
               .setTitle(R.string.autolock_btn)
               .setItems(labels, (d, which) -> {
                    SecApp.get().store().setAutoLockSeconds(values[which]);
                    ((MainActivity) requireActivity()).bumpIdleLock();
                    refreshRowValues();
                })
               .show();
    }

    @Override
    public void onPasswordGateResult(boolean enabled) {
        if (passwordSwitch == null) return;
        revertSwitch(passwordSwitch, enabled);
        try {
            ((MainActivity) requireActivity()).circles().setActiveRequirePassword(enabled);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDuressChanged() {
        refreshRowValues();
    }

    @Override
    public void onRelaysChanged() {
        refreshRelays();
        refreshPinStatus();
    }

    private void toggleStealth(MainActivity act) {
        LocalStore store = SecApp.get().store();
        boolean next = !store.isStealthLauncher();
        store.setStealthLauncher(next);
        StealthAliasActivity.apply(act, next);
        refreshRowValues();
        Toast.makeText(requireContext(),
                next ? "Stealth launcher on (Notes)" : "Stealth launcher off",
                Toast.LENGTH_LONG).show();
    }

    private void confirmPanic() {
        ConfirmSheetFragment.newInstance(
                "destroy_vault",
                getString(R.string.destroy_vault),
                getString(R.string.destroy_hint),
                "Destroy",
                true
        ).show(getChildFragmentManager(), "destroy_vault");
    }

    private void refreshIdentityUi() {
        if (identity == null || handle == null) return;
        handle.setText(ProfileUi.myName(identity));
        avatar.setImageBitmap(ProfileUi.myAvatar(identity, 256));
        clearAvatarBtn.setVisibility(
                SecApp.get().store().hasCustomAvatar() ? View.VISIBLE : View.GONE);
    }

    private void askName() {
        FormSheetFragment.newInstance(
                "edit_name",
                getString(R.string.edit_name_title),
                getString(R.string.edit_name_lede),
                getString(R.string.name_hint),
                SecApp.get().store().getDisplayName(),
                getString(R.string.edit_name_save),
                getString(R.string.edit_name_publish),
                null,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                false, false, false
        ).show(getChildFragmentManager(), "edit_name");
    }

    private void onImagePicked(Uri uri) {
        if (uri == null || !isAdded()) return;
        final android.content.Context appCtx = requireContext().getApplicationContext();
        final MainActivity act = (MainActivity) requireActivity();
        new Thread(() -> {
            try {
                byte[] data = ProfileUi.avatarBytesFromUri(appCtx, uri);
                if (!isAdded()) return;
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    try {
                        SecApp.get().store().setAvatarBytes(data);
                        refreshIdentityUi();
                        notifyShell();
                        shareProfile(act);
                        Toast.makeText(requireContext(), "Avatar saved", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                if (!isAdded()) return;
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    Toast.makeText(requireContext(),
                            e.getMessage() == null ? "Could not read image" : e.getMessage(),
                            Toast.LENGTH_SHORT).show();
                });
            }
        }, "avatar-pick").start();
    }

    /** Pushes the updated card to every contact off the UI thread. */
    private void shareProfile(MainActivity act) {
        new Thread(() -> {
            try {
                act.nostr().shareProfileWithContacts();
            } catch (Exception ignored) {
            }
        }, "share-profile").start();
    }

    private void notifyShell() {
        onProfileUpdated();
    }

    private void revertSwitch(MaterialSwitch sw, boolean checked) {
        bindingSwitches = true;
        sw.setChecked(checked);
        bindingSwitches = false;
    }

    private static boolean anyAccountRequiresBio(MainActivity act) {
        for (LocalStore.Circle c : act.circles().list()) {
            if (c != null && c.requireBio) return true;
        }
        return false;
    }

    /**
     * Auth-bound Keystore encrypt needs a BiometricPrompt CryptoObject. Calling
     * doFinal without one throws and used to tear the session down.
     */
    private void enableBiometricCryptoGate(MainActivity act, MaterialSwitch swBio) {
        try {
            Cipher cipher = act.vault().beginBiometricEnable();
            Executor executor = ContextCompat.getMainExecutor(requireContext());
            BiometricPrompt prompt = new BiometricPrompt(this, executor,
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(
                                @NonNull BiometricPrompt.AuthenticationResult result) {
                            try {
                                Cipher c = result.getCryptoObject() != null
                                        ? result.getCryptoObject().getCipher() : null;
                                act.vault().completeBiometricEnable(c);
                                act.circles().setActiveRequireBio(true);
                                Toast.makeText(requireContext(),
                                        "Fingerprint = Keystore crypto gate",
                                        Toast.LENGTH_LONG).show();
                            } catch (Exception e) {
                                revertSwitch(swBio, false);
                                Toast.makeText(requireContext(),
                                        e.getMessage() == null ? "Fingerprint error" : e.getMessage(),
                                        Toast.LENGTH_SHORT).show();
                            }
                        }

                        @Override
                        public void onAuthenticationError(int errorCode,
                                                          @NonNull CharSequence errString) {
                            revertSwitch(swBio, false);
                            if (errorCode != BiometricPrompt.ERROR_USER_CANCELED
                                    && errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                                    && errorCode != BiometricPrompt.ERROR_CANCELED) {
                                Toast.makeText(requireContext(), errString, Toast.LENGTH_SHORT).show();
                            }
                        }

                        @Override
                        public void onAuthenticationFailed() {
                            // Keep the prompt open; user can retry.
                        }
                    });
            BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                   .setTitle("Enable fingerprint")
                   .setSubtitle("Protect the vault key with biometrics")
                   .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                   .build();
            prompt.authenticate(info, new BiometricPrompt.CryptoObject(cipher));
        } catch (Exception e) {
            revertSwitch(swBio, false);
            Toast.makeText(requireContext(),
                    e.getMessage() == null ? "Biometrics unavailable" : e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshRelays() {
        if (relayContainer == null || !isAdded()) return;
        relayContainer.removeAllViews();
        int live = ContextCompat.getColor(requireContext(), R.color.accent);
        int idle = ContextCompat.getColor(requireContext(), R.color.muted);
        for (RelayPool.RelayState r : ((MainActivity) requireActivity()).nostr().pool().details()) {
            boolean up = "on".equals(r.state);
            TextView row = new TextView(requireContext());
            row.setText((up ? "● " : "wait".equals(r.state) ? "◌ " : "○ ")
                    + r.url.replace("wss://", ""));
            row.setTextColor(up ? live : idle);
            row.setTextSize(12f);
            row.setPadding(0, dp(6), 0, dp(6));
            relayContainer.addView(row);
        }
        if (relayContainer.getChildCount() == 0) {
            LocalStore store = SecApp.get().store();
            boolean bootstrapping = store.isTorEnabled()
                    && !((MainActivity) requireActivity()).nostr().pool().isProxyLive();
            TextView row = new TextView(requireContext());
            row.setText(bootstrapping ? "Tor bootstrap…" : "No relays");
            row.setTextColor(idle);
            row.setTextSize(12f);
            row.setPadding(0, dp(6), 0, dp(6));
            relayContainer.addView(row);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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
        refreshPinStatus();
        refreshRowValues();
    }

    @Override public void onPause() {
        super.onPause();
        ((MainActivity) requireActivity()).nostr().removeUiListener(this);
    }

    @Override public void onFeedUpdated() {}
    @Override public void onInboxUpdated() {}
    @Override public void onStatus(String label, String kind) {}

    @Override
    public void onProfileUpdated() {
        refreshIdentityUi();
        Fragment parent = getParentFragment();
        if (parent instanceof ShellFragment) {
            ((ShellFragment) parent).refreshIdentityHeader();
        }
    }
}
