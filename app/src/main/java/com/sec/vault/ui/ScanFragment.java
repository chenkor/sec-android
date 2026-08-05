package com.sec.vault.ui;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.imageview.ShapeableImageView;
import com.google.zxing.BarcodeFormat;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.BarcodeView;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;
import com.journeyapps.barcodescanner.Size;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.Bech32;
import com.sec.vault.nostr.Hex;

import java.util.Collections;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ScanFragment extends Fragment {
    /** npub1 + 52 data chars + 6 checksum chars. */
    private static final Pattern NPUB =
            Pattern.compile("npub1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]{58}");
    private static final Pattern HEX_KEY = Pattern.compile("[0-9a-f]{64}");

    private DecoratedBarcodeView barcodeView;
    private ScanOverlayView overlay;
    private View cameraWrap;
    private View pausedOverlay;
    private View manualPanel;
    private View inputGroup;
    private View readyCard;
    private View pasteRow;
    private View frameHint;
    private ImageView torch;
    private ImageView addButton;
    private ImageView readyClear;
    private ShapeableImageView readyAvatar;
    private TextView readyName;
    private TextView readySub;
    private TextView pausedTitle;
    private TextView pausedHint;
    private View bottomNav;
    private View navPill;
    private EditText manual;

    private boolean handled;
    private boolean typingMode;
    private boolean cameraAllowed;
    private boolean torchOn;
    private boolean hasFlash;
    private boolean deniedState;
    /** Avoid onResume ↔ permission-dialog loop after the user refuses CAMERA. */
    private boolean cameraPermissionAsked;
    private boolean muteWatcher;
    private String readyKey;
    private boolean readyAddable;
    private int cameraExpandedHeight;
    private int panelBaseBottom;
    private int framingSide;

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                cameraAllowed = granted;
                cameraPermissionAsked = true;
                if (granted) {
                    if (!typingMode) resumeCamera();
                } else {
                    showCameraDenied();
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_scan, container, false);
        barcodeView = v.findViewById(R.id.barcodeView);
        overlay = v.findViewById(R.id.scanOverlay);
        cameraWrap = v.findViewById(R.id.scanCameraWrap);
        pausedOverlay = v.findViewById(R.id.scanPausedOverlay);
        pausedTitle = v.findViewById(R.id.scanPausedTitle);
        pausedHint = v.findViewById(R.id.scanPausedHint);
        manualPanel = v.findViewById(R.id.scanManualPanel);
        inputGroup = v.findViewById(R.id.scanInputGroup);
        readyCard = v.findViewById(R.id.scanReadyCard);
        readyAvatar = v.findViewById(R.id.scanReadyAvatar);
        readyName = v.findViewById(R.id.scanReadyName);
        readySub = v.findViewById(R.id.scanReadySub);
        readyClear = v.findViewById(R.id.scanReadyClear);
        pasteRow = v.findViewById(R.id.scanPasteRow);
        frameHint = v.findViewById(R.id.scanFrameHint);
        torch = v.findViewById(R.id.scanTorch);
        manual = v.findViewById(R.id.manualNpub);
        panelBaseBottom = manualPanel.getPaddingBottom();

        barcodeView.getBarcodeView().setDecoderFactory(
                new DefaultDecoderFactory(Collections.singletonList(BarcodeFormat.QR_CODE)));
        barcodeView.decodeContinuous(callback);
        // Stock ViewfinderView draws the laser / mask / result dots. Kill it
        // entirely. ScanOverlayView owns the chrome and keeps the cut-out clear.
        barcodeView.getViewFinder().setLaserVisibility(false);
        barcodeView.getViewFinder().setMaskColor(0x00000000);
        barcodeView.getViewFinder().setVisibility(View.GONE);
        // Decode exactly what the viewfinder frames, so the cut-out is honest.
        overlay.setOnWindowChanged(this::applyFramingRect);

        addButton = v.findViewById(R.id.btnAddManual);
        addButton.setOnClickListener(view -> {
            Motion.press(addButton);
            addPeer(manual.getText().toString().trim());
        });
        setAddEnabled(false);
        manual.setOnEditorActionListener((tv, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addPeer(manual.getText().toString().trim());
                return true;
            }
            return false;
        });
        manual.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus) enterTypingMode(true);
        });
        manual.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (muteWatcher) return;
                onKeyTyped(s.toString());
            }
        });

        pasteRow.setOnClickListener(view -> {
            Motion.press(pasteRow);
            pasteFromClipboard();
        });
        readyCard.setOnClickListener(view -> {
            if (readyKey == null) return;
            if (!readyAddable) {
                toast(getString(R.string.scan_ready_self));
                return;
            }
            Motion.press(readyCard);
            haptic(readyCard);
            addPeer(readyKey);
        });
        readyClear.setOnClickListener(view -> setManualText(""));

        hasFlash = requireContext().getPackageManager()
               .hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH);
        torch.setOnClickListener(view -> toggleTorch());
        if (!hasFlash) torch.setVisibility(View.GONE);

        cameraWrap.setOnClickListener(view -> {
            if (typingMode) {
                manual.clearFocus();
                hideIme();
                exitTypingMode(true);
            }
        });
        pausedOverlay.setOnClickListener(view -> {
            if (!cameraAllowed) {
                requestCameraPermission();
                return;
            }
            manual.clearFocus();
            hideIme();
            exitTypingMode(true);
        });

        bindInsets(v);
        v.post(() -> Motion.staggerChildren((ViewGroup) v));
        return v;
    }

    private void applyFramingRect(Rect window) {
        if (barcodeView == null || window == null || window.isEmpty()) return;
        // A touch wider than the drawn cut-out so a QR that looks framed always decodes.
        int side = (int) (Math.min(window.width(), window.height()) * 1.08f);
        if (side == framingSide) return;
        framingSide = side;
        BarcodeView preview = barcodeView.getBarcodeView();
        preview.setFramingRectSize(new Size(side, side));
        // Only re-read on the next layout pass, so ask for one.
        preview.post(preview::requestLayout);
    }

    // region clipboard

    /**
     * Reads the clipboard on demand (never on resume, so the OS paste toast only
     * shows when the user asked for it). A valid npub goes straight to the
     * one-tap add card; anything else lands in the field for editing.
     */
    private void pasteFromClipboard() {
        CharSequence clip = readClipboard();
        String text = clip == null ? "" : clip.toString().trim();
        if (text.isEmpty()) {
            toast(getString(R.string.scan_clip_empty));
            return;
        }
        String key = extractKey(text);
        if (key != null) {
            setManualText(key);
            manual.clearFocus();
            hideIme();
            haptic(pasteRow);
            if (typingMode) exitTypingMode(true);
        } else {
            setManualText(text);
            manual.requestFocus();
            manual.setSelection(manual.getText().length());
            toast(getString(R.string.scan_clip_pasted));
        }
    }

    private CharSequence readClipboard() {
        ClipboardManager cm = (ClipboardManager) requireContext()
               .getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return null;
        ClipDescription desc = cm.getPrimaryClipDescription();
        if (desc != null
                && !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
                && !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)) {
            return null;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        return clip.getItemAt(0).coerceToText(requireContext());
    }

    /** Pulls an npub (or bare hex pubkey) out of free text: URLs and labels are fine. */
    static String extractKey(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("nostr:")) s = s.substring(6);
        Matcher m = NPUB.matcher(s);
        while (m.find()) {
            String candidate = m.group();
            if (pubkeyOf(candidate) != null) return candidate;
        }
        Matcher h = HEX_KEY.matcher(s);
        if (h.find()) return h.group();
        return null;
    }

    /** Hex pubkey for a validated npub / hex key, or null when it isn't one. */
    static String pubkeyOf(String key) {
        if (key == null) return null;
        String s = key.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("nostr:")) s = s.substring(6);
        try {
            byte[] pub = s.startsWith("npub1") ? Bech32.decode(s) : Hex.decode(s);
            if (pub == null || pub.length != 32) return null;
            return Hex.encode(pub);
        } catch (Exception e) {
            return null;
        }
    }

    // endregion

    // region ready-to-add card

    private void setManualText(String text) {
        muteWatcher = true;
        manual.setText(text);
        manual.setSelection(manual.getText().length());
        muteWatcher = false;
        onKeyTyped(text);
    }

    private void onKeyTyped(String text) {
        setAddEnabled(!text.trim().isEmpty());
        String key = extractKey(text);
        if (key == null) {
            hideReady();
        } else {
            showReady(key);
        }
    }

    private void setAddEnabled(boolean on) {
        if (addButton == null) return;
        addButton.setEnabled(on);
        addButton.setAlpha(on ? 1f : 0.4f);
    }

    /** Swaps the input for a single tap target once the text resolves to a real key. */
    private void showReady(String key) {
        String pubHex = pubkeyOf(key);
        if (pubHex == null) {
            hideReady();
            return;
        }
        readyKey = key;

        boolean self = pubHex.equals(myPubHex());
        boolean known = !self && isContact(pubHex);
        readyAddable = !self;

        String npub = npubOf(key, pubHex);
        try {
            readyAvatar.setImageBitmap(ProfileUi.avatarFor(pubHex, dpInt(44)));
            readyName.setText(ProfileUi.nameFor(pubHex, npub));
        } catch (Exception e) {
            readyAvatar.setImageBitmap(Identicon.render(pubHex, dpInt(44)));
            readyName.setText(Identicon.shortHandle(npub));
        }
        readySub.setText(self ? R.string.scan_ready_self
                : known ? R.string.scan_ready_known
                : R.string.scan_ready_add);
        readySub.setTextColor(ContextCompat.getColor(requireContext(),
                self ? R.color.muted : R.color.accent));
        readyCard.setBackgroundResource(self
                ? R.drawable.bg_ready_card_muted
                : R.drawable.bg_ready_card);

        if (readyCard.getVisibility() != View.VISIBLE) {
            // Nothing left to type: drop the keyboard so the camera comes back up.
            manual.clearFocus();
            hideIme();
            swapPanel(readyCard, inputGroup);
            setPasteVisible(false);
        }
    }

    private static String npubOf(String key, String pubHex) {
        if (key != null && key.startsWith("npub1")) return key;
        try {
            return Bech32.encode("npub", Hex.decode(pubHex));
        } catch (Exception e) {
            return pubHex;
        }
    }

    private void hideReady() {
        readyKey = null;
        readyAddable = false;
        if (readyCard.getVisibility() == View.VISIBLE) {
            swapPanel(inputGroup, readyCard);
            setPasteVisible(true);
        }
    }

    private void setPasteVisible(boolean show) {
        pasteRow.animate().cancel();
        pasteRow.setAlpha(1f);
        if (!show) {
            pasteRow.setVisibility(View.GONE);
            return;
        }
        if (pasteRow.getVisibility() == View.VISIBLE) return;
        pasteRow.setVisibility(View.VISIBLE);
        pasteRow.setAlpha(0f);
        pasteRow.animate().alpha(1f).setDuration(200).start();
    }

    /** Instant swap out, fade in: no queued end-actions to race with a quick undo. */
    private void swapPanel(View show, View hide) {
        hide.animate().cancel();
        show.animate().cancel();
        hide.setVisibility(View.GONE);
        hide.setAlpha(1f);
        hide.setTranslationY(0f);
        show.setVisibility(View.VISIBLE);
        show.setAlpha(0f);
        show.setTranslationY(10f);
        show.animate()
               .alpha(1f)
               .translationY(0f)
               .setDuration(200)
               .setInterpolator(new DecelerateInterpolator())
               .start();
    }

    private String myPubHex() {
        try {
            return SecApp.get().nostr().identity().pubHex;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isContact(String pubHex) {
        try {
            for (LocalStore.Contact c : SecApp.get().store().contacts()) {
                if (pubHex.equals(c.pubkey)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    // endregion

    private void toggleTorch() {
        if (barcodeView == null) return;
        torchOn = !torchOn;
        try {
            if (torchOn) barcodeView.setTorchOn();
            else barcodeView.setTorchOff();
        } catch (Exception e) {
            torchOn = false;
        }
        applyTorchUi();
        haptic(torch);
        Motion.press(torch);
    }

    private void applyTorchUi() {
        if (torch == null) return;
        torch.setBackgroundResource(torchOn
                ? R.drawable.bg_scan_action_on
                : R.drawable.bg_scan_action);
        torch.setImageTintList(ContextCompat.getColorStateList(requireContext(),
                torchOn ? R.color.accent : R.color.ink));
    }

    private void bindInsets(View root) {
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            int lift = Math.max(0, ime.bottom - sys.bottom);
            boolean imeOpen = lift > 0;
            manualPanel.setPadding(
                    manualPanel.getPaddingLeft(),
                    manualPanel.getPaddingTop(),
                    manualPanel.getPaddingRight(),
                    panelBaseBottom + lift);

            if (imeOpen && !typingMode) {
                enterTypingMode(true);
            } else if (!imeOpen && typingMode && !manual.hasFocus()) {
                exitTypingMode(true);
            }

            animateChromeForIme(imeOpen, lift);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void animateChromeForIme(boolean imeOpen, int lift) {
        ensureChromeRefs();
        View chrome = navPill != null ? navPill : bottomNav;
        if (chrome == null) return;
        float hideY = chrome.getHeight() > 0 ? chrome.getHeight() + dp(24) : dp(96);
        chrome.animate().cancel();
        if (imeOpen) {
            if (chrome.getVisibility() != View.GONE) {
                chrome.animate()
                       .translationY(hideY)
                       .alpha(0f)
                       .setDuration(200)
                       .setInterpolator(new DecelerateInterpolator())
                       .withEndAction(() -> {
                            chrome.setVisibility(View.GONE);
                            chrome.setTranslationY(0f);
                            chrome.setAlpha(1f);
                        })
                       .start();
            }
        } else {
            if (chrome.getVisibility() != View.VISIBLE) {
                chrome.setVisibility(View.VISIBLE);
                chrome.setTranslationY(hideY);
                chrome.setAlpha(0f);
                chrome.animate()
                       .translationY(0f)
                       .alpha(1f)
                       .setDuration(260)
                       .setInterpolator(new DecelerateInterpolator())
                       .start();
            }
        }
    }

    private void ensureChromeRefs() {
        if (bottomNav == null || navPill == null) {
            View shell = getParentFragment() != null ? getParentFragment().getView() : null;
            if (shell != null) {
                bottomNav = shell.findViewById(R.id.bottomNav);
                navPill = shell.findViewById(R.id.navPill);
            }
        }
    }

    private void enterTypingMode(boolean animate) {
        if (typingMode) {
            pauseCamera();
            return;
        }
        typingMode = true;
        pauseCamera();
        if (overlay != null) overlay.setScanning(false);
        pausedTitle.setText(R.string.scan_paused);
        pausedHint.setText(R.string.scan_paused_hint);

        if (cameraWrap.getHeight() > 0) cameraExpandedHeight = cameraWrap.getHeight();

        pausedOverlay.setVisibility(View.VISIBLE);
        pausedOverlay.setAlpha(0f);
        if (animate) {
            pausedOverlay.animate().alpha(1f).setDuration(200).start();
            cameraWrap.animate()
                   .alpha(0.35f)
                   .scaleX(0.98f)
                   .scaleY(0.98f)
                   .setDuration(240)
                   .setInterpolator(new DecelerateInterpolator())
                   .withEndAction(() -> collapseCamera(true))
                   .start();
            manualPanel.animate()
                   .translationY(0f)
                   .setDuration(240)
                   .start();
        } else {
            pausedOverlay.setAlpha(1f);
            collapseCamera(false);
        }
    }

    private void exitTypingMode(boolean animate) {
        if (!typingMode) return;
        typingMode = false;
        expandCamera(animate);
        if (cameraAllowed && isResumed()) resumeCamera();
    }

    private void showCameraDenied() {
        if (getView() == null) return;
        deniedState = true;
        pausedTitle.setText(R.string.scan_camera_off);
        pausedHint.setText(R.string.scan_camera_off_hint);
        pausedOverlay.setVisibility(View.VISIBLE);
        pausedOverlay.setAlpha(1f);
        frameHint.setVisibility(View.GONE);
        overlay.setScanning(false);
        torch.setVisibility(View.GONE);
    }

    private void clearCameraDenied() {
        if (!deniedState || getView() == null) return;
        deniedState = false;
        torch.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
        pausedOverlay.animate()
               .alpha(0f)
               .setDuration(180)
               .withEndAction(() -> {
                    pausedOverlay.setVisibility(View.GONE);
                    pausedOverlay.setAlpha(1f);
                })
               .start();
    }

    private void collapseCamera(boolean animate) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) cameraWrap.getLayoutParams();
        if (cameraExpandedHeight <= 0) cameraExpandedHeight = cameraWrap.getHeight();
        if (!animate) {
            lp.height = 0;
            lp.weight = 0;
            cameraWrap.setLayoutParams(lp);
            cameraWrap.setVisibility(View.GONE);
            cameraWrap.setAlpha(1f);
            cameraWrap.setScaleX(1f);
            cameraWrap.setScaleY(1f);
            return;
        }
        final int from = cameraWrap.getHeight();
        lp.weight = 0;
        cameraWrap.setLayoutParams(lp);
        animateHeight(cameraWrap, from, 0, 280, () -> {
            cameraWrap.setVisibility(View.GONE);
            cameraWrap.setAlpha(1f);
            cameraWrap.setScaleX(1f);
            cameraWrap.setScaleY(1f);
        });
    }

    private void expandCamera(boolean animate) {
        cameraWrap.setVisibility(View.VISIBLE);
        pausedOverlay.animate().cancel();
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) cameraWrap.getLayoutParams();
        int target = cameraExpandedHeight > 0 ? cameraExpandedHeight : (int) (getResources().getDisplayMetrics().heightPixels * 0.42f);
        if (!animate) {
            lp.height = 0;
            lp.weight = 1;
            cameraWrap.setLayoutParams(lp);
            pausedOverlay.setVisibility(View.GONE);
            pausedOverlay.setAlpha(1f);
            cameraWrap.setAlpha(1f);
            return;
        }
        lp.weight = 0;
        lp.height = 0;
        cameraWrap.setLayoutParams(lp);
        cameraWrap.setAlpha(0f);
        pausedOverlay.setVisibility(View.VISIBLE);
        pausedOverlay.setAlpha(1f);
        animateHeight(cameraWrap, 0, target, 320, () -> {
            LinearLayout.LayoutParams end = (LinearLayout.LayoutParams) cameraWrap.getLayoutParams();
            end.height = 0;
            end.weight = 1;
            cameraWrap.setLayoutParams(end);
            cameraWrap.animate().alpha(1f).setDuration(180).start();
            pausedOverlay.animate()
                   .alpha(0f)
                   .setDuration(180)
                   .withEndAction(() -> {
                        pausedOverlay.setVisibility(View.GONE);
                        pausedOverlay.setAlpha(1f);
                    })
                   .start();
        });
    }

    private void animateHeight(View view, int from, int to, int duration, Runnable end) {
        android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofInt(from, to);
        anim.setDuration(duration);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            ViewGroup.LayoutParams p = view.getLayoutParams();
            p.height = (int) a.getAnimatedValue();
            view.setLayoutParams(p);
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (end != null) end.run();
            }
        });
        anim.start();
    }

    private void pauseCamera() {
        if (overlay != null) overlay.setScanning(false);
        if (barcodeView != null) {
            try {
                barcodeView.pause();
            } catch (Exception ignored) {
            }
        }
    }

    private void resumeCamera() {
        if (barcodeView == null || typingMode) return;
        if (!cameraAllowed) {
            showCameraDenied();
            return;
        }
        handled = false;
        try {
            barcodeView.resume();
        } catch (Exception ignored) {
        }
        clearCameraDenied();
        overlay.setScanning(true);
        frameHint.setVisibility(View.VISIBLE);
    }

    /** Prompt once; if permanently denied, send the user to app Settings. */
    private void requestCameraPermission() {
        if (cameraAllowed) return;
        if (cameraPermissionAsked
                && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", requireContext().getPackageName(), null)));
            } catch (Exception ignored) {
                permissionLauncher.launch(Manifest.permission.CAMERA);
            }
            return;
        }
        cameraPermissionAsked = true;
        permissionLauncher.launch(Manifest.permission.CAMERA);
    }

    private void hideIme() {
        if (manual == null) return;
        androidx.core.view.WindowInsetsControllerCompat c =
                ViewCompat.getWindowInsetsController(manual);
        if (c != null) c.hide(WindowInsetsCompat.Type.ime());
    }

    private void haptic(View v) {
        if (v != null) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private void toast(String msg) {
        if (isAdded()) Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private int dpInt(float v) {
        return Math.round(dp(v));
    }

    private final BarcodeCallback callback = new BarcodeCallback() {
        @Override
        public void barcodeResult(BarcodeResult result) {
            if (typingMode) return;
            if (result == null || result.getText() == null || handled) return;
            handled = true;
            final String text = result.getText();
            // Hold on the lock-on flash for a beat before leaving the screen.
            if (overlay != null) overlay.flashSuccess();
            haptic(cameraWrap);
            pauseCamera();
            cameraWrap.postDelayed(() -> addPeer(text), 260);
        }
    };

    private void addPeer(String raw) {
        if (raw == null || raw.isEmpty() || !isAdded()) return;
        try {
            String peer = ((MainActivity) requireActivity()).nostr().addContactFromNpub(raw);
            setManualText("");
            toast(getString(R.string.scan_contact_added));
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showThread(peer);
            }
        } catch (Exception e) {
            handled = false;
            resumeCamera();
            toast(e.getMessage() == null ? "Invalid key" : e.getMessage());
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        cameraAllowed = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        torchOn = false;
        applyTorchUi();
        if (cameraAllowed) {
            if (!typingMode) resumeCamera();
        } else if (!cameraPermissionAsked) {
            cameraPermissionAsked = true;
            permissionLauncher.launch(Manifest.permission.CAMERA);
        } else {
            showCameraDenied();
        }
    }

    @Override
    public void onPause() {
        if (torchOn && barcodeView != null) {
            torchOn = false;
            try {
                barcodeView.setTorchOff();
            } catch (Exception ignored) {
            }
        }
        pauseCamera();
        restoreChrome();
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        restoreChrome();
        barcodeView = null;
        overlay = null;
        cameraWrap = null;
        pausedOverlay = null;
        pausedTitle = null;
        pausedHint = null;
        manualPanel = null;
        inputGroup = null;
        readyCard = null;
        readyAvatar = null;
        readyName = null;
        readySub = null;
        readyClear = null;
        addButton = null;
        pasteRow = null;
        frameHint = null;
        torch = null;
        manual = null;
        bottomNav = null;
        navPill = null;
        super.onDestroyView();
    }

    private void restoreChrome() {
        // Never force-show the dock. A chat/detail may be underneath.
        if (getParentFragment() instanceof ShellFragment) {
            ((ShellFragment) getParentFragment()).updateChrome();
            return;
        }
        ensureChromeRefs();
        View chrome = navPill != null ? navPill : bottomNav;
        if (chrome != null) {
            chrome.animate().cancel();
            chrome.setVisibility(View.VISIBLE);
            chrome.setTranslationY(0f);
            chrome.setAlpha(1f);
        }
    }
}
