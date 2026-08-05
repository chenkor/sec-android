package com.sec.vault.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.imageview.ShapeableImageView;
import com.sec.vault.BuildConfig;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Vault;

import java.util.concurrent.Executor;

import javax.crypto.Cipher;

public class GateFragment extends Fragment {
    private boolean showImport;
    private ScrollView scroll;
    private TextView errorView;
    private boolean autoUnlockTried;

    private ShapeableImageView createAvatar;
    private byte[] pendingAvatar;

    private final ActivityResultLauncher<String> pickImage =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::onImagePicked);

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_gate, container, false);
        MainActivity act = (MainActivity) requireActivity();
        scroll = v.findViewById(R.id.gateScroll);
        View root = v.findViewById(R.id.gateRoot);
        TextView btn = v.findViewById(R.id.btnEnter);
        EditText passwordField = v.findViewById(R.id.passwordField);
        EditText importKey = v.findViewById(R.id.importKey);
        EditText nameField = v.findViewById(R.id.nameField);
        View identityCreate = v.findViewById(R.id.identityCreate);
        View avatarTap = v.findViewById(R.id.avatarTap);
        createAvatar = v.findViewById(R.id.createAvatar);
        TextView toggle = v.findViewById(R.id.btnToggleImport);
        TextView err = v.findViewById(R.id.gateError);
        errorView = err;
        TextView title = v.findViewById(R.id.gateTitle);
        TextView sub = v.findViewById(R.id.gateSubtitle);
        TextView version = v.findViewById(R.id.gateVersion);
        View form = v.findViewById(R.id.gateForm);

        boolean has = act.vault().hasAccount();
        btn.setText(has ? R.string.unlock : R.string.create_identity);
        title.setText(has ? "Welcome back" : "Create your vault");
        sub.setText(has ? R.string.gate_unlock_sub : R.string.gate_create_sub);
        version.setText("SEC · " + BuildConfig.VERSION_NAME);

        identityCreate.setVisibility(has ? View.GONE : View.VISIBLE);
        boolean needPwd = has && act.vault().isPasswordRequired();
        passwordField.setVisibility(needPwd ? View.VISIBLE : View.GONE);
        toggle.setVisibility(has ? View.GONE : View.VISIBLE);

        if (!has) {
            createAvatar.setImageBitmap(Identicon.render("sec", 256));
            avatarTap.setOnClickListener(view -> pickImage.launch("image/*"));
        }

        applyImeInsets(root, form);
        keepVisibleAboveKeyboard(passwordField);
        keepVisibleAboveKeyboard(importKey);
        keepVisibleAboveKeyboard(nameField);

        toggle.setOnClickListener(view -> {
            showImport = !showImport;
            if (showImport) {
                Motion.reveal(importKey);
                toggle.setText("Cancel");
                importKey.post(() -> {
                    importKey.requestFocus();
                    scrollToView(importKey);
                });
            } else {
                Motion.hide(importKey);
                toggle.setText("Import a key");
            }
        });

        btn.setOnClickListener(view -> {
            Motion.press(btn);
            err.setText("");
            String pwd = passwordField.getText() == null ? "" : passwordField.getText().toString();
            if (!has) {
                String name = nameField.getText() == null ? "" : nameField.getText().toString().trim();
                createOrImport(act, importKey, name, err);
                return;
            }
            unlockFlow(act, pwd, err);
        });

        Motion.enterGate(v);
        return v;
    }

    @Override
    public void onResume() {
        super.onResume();
        maybeAutoUnlock();
    }

    @Override
    public void onDestroyView() {
        errorView = null;
        scroll = null;
        createAvatar = null;
        super.onDestroyView();
    }

    /**
     * Only a password can't be answered for the user. Without one the gate is a single
     * ceremonial tap, so open the vault directly. Where a fingerprint gate exists,
     * raise it straight away instead of asking for a tap first.
     */
    private void maybeAutoUnlock() {
        if (autoUnlockTried || errorView == null || !isAdded()) return;
        MainActivity act = (MainActivity) requireActivity();
        Vault vault = act.vault();
        if (!act.gateMayAutoUnlock() || !vault.hasAccount() || vault.isPasswordRequired()) return;
        autoUnlockTried = true;
        errorView.post(() -> {
            if (isAdded() && errorView != null) unlockFlow(act, "", errorView);
        });
    }

    private void unlockFlow(MainActivity act, String pwd, TextView err) {
        Vault vault = act.vault();
        if (vault.isBiometricCryptoGate()) {
            runBiometricCrypto(act, err);
            return;
        }
        if (vault.isBiometricRequired()) {
            runBiometricUiThen(() -> unlockWithPassword(act, pwd, err), err);
            return;
        }
        unlockWithPassword(act, pwd, err);
    }

    private void unlockWithPassword(MainActivity act, String pwd, TextView err) {
        try {
            if (act.vault().matchesDuress(pwd)) {
                MainActivity.panicWipe(act);
                err.setText("Wrong password");
                Motion.start(err, R.anim.fade_slide_up);
                return;
            }
            Vault.UnlockResult res = act.vault().unlock(pwd);
            enterApp(act, res, null, null);
        } catch (Exception e) {
            err.setText(e.getMessage() == null ? "error" : e.getMessage());
            Motion.start(err, R.anim.fade_slide_up);
        }
    }

    private void runBiometricCrypto(MainActivity act, TextView err) {
        try {
            Cipher cipher = act.vault().beginBiometricUnlockPacked();
            Executor executor = ContextCompat.getMainExecutor(requireContext());
            BiometricPrompt prompt = new BiometricPrompt(this, executor,
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                            try {
                                Cipher c = result.getCryptoObject() != null
                                        ? result.getCryptoObject().getCipher() : null;
                                if (c == null) throw new IllegalStateException("Missing cipher");
                                Vault.UnlockResult res = act.vault().completeBiometricUnlockPacked(c);
                                enterApp(act, res, null, null);
                            } catch (Exception e) {
                                err.setText(e.getMessage() == null ? "error" : e.getMessage());
                            }
                        }

                        @Override
                        public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                            err.setText(errString.toString());
                        }

                        @Override
                        public void onAuthenticationFailed() {
                            err.setText("Fingerprint not recognized");
                        }
                    });
            BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                   .setTitle("Unlock SEC")
                   .setSubtitle("Keystore key protected by biometrics")
                   .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                   .build();
            prompt.authenticate(info, new BiometricPrompt.CryptoObject(cipher));
        } catch (Exception e) {
            err.setText(e.getMessage() == null ? "Biometrics unavailable" : e.getMessage());
        }
    }

    private void applyImeInsets(View root, View form) {
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            int bottom = Math.max(ime.bottom, sys.bottom) + dp(12);
            v.setPadding(v.getPaddingLeft(), sys.top, v.getPaddingRight(), bottom);
            if (ime.bottom > 0 && form != null) {
                form.post(() -> {
                    View focus = requireActivity().getCurrentFocus();
                    if (focus != null) scrollToView(focus);
                    else scrollToView(form);
                });
            }
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void keepVisibleAboveKeyboard(EditText field) {
        if (field == null) return;
        field.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) v.postDelayed(() -> scrollToView(v), 120);
        });
        field.setOnClickListener(v -> v.postDelayed(() -> scrollToView(v), 120));
    }

    private void scrollToView(View target) {
        if (scroll == null || target == null) return;
        scroll.post(() -> {
            int[] loc = new int[2];
            target.getLocationOnScreen(loc);
            int[] scrollLoc = new int[2];
            scroll.getLocationOnScreen(scrollLoc);
            int y = loc[1] - scrollLoc[1] - dp(24);
            scroll.smoothScrollBy(0, Math.max(0, y));
            View form = scroll.findViewById(R.id.gateForm);
            if (form != null) {
                scroll.smoothScrollTo(0, form.getBottom());
            }
        });
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void createOrImport(MainActivity act, EditText importKey, String name, TextView err) {
        try {
            Vault.UnlockResult res;
            String secret = importKey.getText() == null ? "" : importKey.getText().toString();
            // Wipe field immediately. No lingering nsec/hex in the widget.
            importKey.setText("");
            if (importKey.getText() != null) importKey.getText().clear();
            if (!secret.trim().isEmpty()) {
                res = act.vault().importSecret(secret.trim());
            } else {
                res = act.vault().create();
            }
            secret = null;
            byte[] avatar = pendingAvatar;
            pendingAvatar = null;
            enterApp(act, res, name, avatar);
        } catch (Exception e) {
            importKey.setText("");
            err.setText(e.getMessage() == null ? "error" : e.getMessage());
            Motion.reveal(err);
        }
    }

    private void enterApp(MainActivity act, Vault.UnlockResult res,
                          @Nullable String displayName, @Nullable byte[] avatarJpeg) {
        try {
            SecApp.get().store().unlock(res.dataKey);
            com.sec.vault.net.VoiceIo.sealLegacyPlaintext(requireContext(), res.dataKey);
            act.circles().preferStoreIdentity(res.identity);
            if (displayName != null && !displayName.isEmpty()) {
                SecApp.get().store().setDisplayName(displayName);
            }
            if (avatarJpeg != null && avatarJpeg.length > 0) {
                SecApp.get().store().setAvatarBytes(avatarJpeg);
            }
            finishEnter(act);
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_LONG).show();
            act.lockEverything();
        }
    }

    private void finishEnter(MainActivity act) {
        try {
            act.nostr().start(act.vault().getIdentity());
        } catch (Exception e) {
            // Vault is open. A relay failure must never send the user back to the gate
            // (that caused a second fingerprint prompt after account switch).
            Toast.makeText(requireContext(),
                    e.getMessage() == null ? "Network error" : e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
        if (!SecApp.get().store().stealthQuiet()) {
            Toast.makeText(requireContext(), "Unlocked", Toast.LENGTH_SHORT).show();
        }
        act.showShell();
    }

    private void onImagePicked(Uri uri) {
        if (uri == null || !isAdded()) return;
        final android.content.Context appCtx = requireContext().getApplicationContext();
        new Thread(() -> {
            try {
                byte[] data = ProfileUi.avatarBytesFromUri(appCtx, uri);
                Bitmap preview = BitmapFactory.decodeByteArray(data, 0, data.length);
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded() || createAvatar == null) return;
                    pendingAvatar = data;
                    createAvatar.setContentPadding(0, 0, 0, 0);
                    createAvatar.setPadding(0, 0, 0, 0);
                    createAvatar.setImageBitmap(preview);
                });
            } catch (Exception e) {
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    Toast.makeText(requireContext(),
                            e.getMessage() == null ? "Could not read image" : e.getMessage(),
                            Toast.LENGTH_SHORT).show();
                });
            }
        }, "avatar-pick").start();
    }

    private void runBiometricUiThen(Runnable onSuccess, TextView err) {
        int can = BiometricManager.from(requireContext())
               .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        if (can != BiometricManager.BIOMETRIC_SUCCESS) {
            err.setText("Fingerprint / biometrics unavailable");
            return;
        }
        Executor executor = ContextCompat.getMainExecutor(requireContext());
        BiometricPrompt prompt = new BiometricPrompt(this, executor,
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                        onSuccess.run();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        err.setText(errString.toString());
                    }

                    @Override
                    public void onAuthenticationFailed() {
                        err.setText("Fingerprint not recognized");
                    }
                });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
               .setTitle("Unlock SEC")
               .setSubtitle("Fingerprint or device lock")
               .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
               .build();
        prompt.authenticate(info);
    }
}
