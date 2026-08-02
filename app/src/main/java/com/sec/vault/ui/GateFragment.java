package com.sec.vault.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.sec.vault.BuildConfig;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Vault;

import java.util.concurrent.Executor;

import javax.crypto.Cipher;

public class GateFragment extends Fragment {
    private boolean showImport;
    private ScrollView scroll;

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
        TextView toggle = v.findViewById(R.id.btnToggleImport);
        TextView err = v.findViewById(R.id.gateError);
        TextView sub = v.findViewById(R.id.gateSubtitle);
        TextView version = v.findViewById(R.id.gateVersion);
        View form = v.findViewById(R.id.gateForm);

        boolean has = act.vault().hasAccount();
        btn.setText(has ? R.string.unlock : R.string.create_account);
        sub.setText(has ? R.string.gate_unlock_sub : R.string.gate_create_sub);
        version.setText("SEC · " + BuildConfig.VERSION_NAME);

        boolean needPwd = has && act.vault().isPasswordRequired();
        passwordField.setVisibility(needPwd ? View.VISIBLE : View.GONE);
        toggle.setVisibility(has ? View.GONE : View.VISIBLE);

        applyImeInsets(root, form);
        keepVisibleAboveKeyboard(passwordField);
        keepVisibleAboveKeyboard(importKey);

        toggle.setOnClickListener(view -> {
            showImport = !showImport;
            if (showImport) {
                Motion.reveal(importKey);
                toggle.setText("Annuler");
                importKey.post(() -> {
                    importKey.requestFocus();
                    scrollToView(importKey);
                });
            } else {
                Motion.hide(importKey);
                toggle.setText("Importer une clé");
            }
        });

        btn.setOnClickListener(view -> {
            Motion.press(btn);
            err.setText("");
            if (!has) {
                createOrImport(act, importKey, err);
                return;
            }
            String pwd = passwordField.getText() == null ? "" : passwordField.getText().toString();
            unlockFlow(act, pwd, err);
        });

        Motion.enterGate(v);
        return v;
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
            Vault.UnlockResult res = act.vault().unlock(pwd);
            enterApp(act, res);
        } catch (Exception e) {
            err.setText(e.getMessage() == null ? "erreur" : e.getMessage());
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
                                if (c == null) throw new IllegalStateException("Cipher manquant");
                                Vault.UnlockResult res = act.vault().completeBiometricUnlockPacked(c);
                                enterApp(act, res);
                            } catch (Exception e) {
                                err.setText(e.getMessage() == null ? "erreur" : e.getMessage());
                            }
                        }

                        @Override
                        public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                            err.setText(errString.toString());
                        }

                        @Override
                        public void onAuthenticationFailed() {
                            err.setText("Empreinte non reconnue");
                        }
                    });
            BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Déverrouiller SEC")
                    .setSubtitle("Clé Keystore protégée par biométrie")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build();
            prompt.authenticate(info, new BiometricPrompt.CryptoObject(cipher));
        } catch (Exception e) {
            err.setText(e.getMessage() == null ? "Biométrie indisponible" : e.getMessage());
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

    private void createOrImport(MainActivity act, EditText importKey, TextView err) {
        try {
            Vault.UnlockResult res;
            String secret = importKey.getText() == null ? "" : importKey.getText().toString();
            // Wipe field immediately — no lingering nsec/hex in the widget.
            importKey.setText("");
            if (importKey.getText() != null) importKey.getText().clear();
            if (!secret.trim().isEmpty()) {
                res = act.vault().importSecret(secret.trim());
            } else {
                res = act.vault().create();
            }
            secret = null;
            enterApp(act, res);
        } catch (Exception e) {
            importKey.setText("");
            err.setText(e.getMessage() == null ? "erreur" : e.getMessage());
            Motion.reveal(err);
        }
    }

    private void enterApp(MainActivity act, Vault.UnlockResult res) {
        try {
            SecApp.get().store().unlock(res.dataKey);
            act.circles().preferStoreIdentity(res.identity);
            act.nostr().start(act.vault().getIdentity());
            Toast.makeText(requireContext(), "Déverrouillé", Toast.LENGTH_SHORT).show();
            act.showShell();
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_LONG).show();
            act.lockEverything();
        }
    }

    private void runBiometricUiThen(Runnable onSuccess, TextView err) {
        int can = BiometricManager.from(requireContext())
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        if (can != BiometricManager.BIOMETRIC_SUCCESS) {
            err.setText("Empreinte / biométrie indisponible");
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
                        err.setText("Empreinte non reconnue");
                    }
                });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Déverrouiller SEC")
                .setSubtitle("Empreinte ou verrouillage appareil")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build();
        prompt.authenticate(info);
    }
}
