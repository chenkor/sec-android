package com.sec.vault.ui;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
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

import com.google.zxing.BarcodeFormat;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;
import com.sec.vault.R;

import java.util.Collections;

public class ScanFragment extends Fragment {
    private DecoratedBarcodeView barcodeView;
    private View cameraWrap;
    private View pausedOverlay;
    private View manualPanel;
    private View bottomNav;
    private View navDivider;
    private EditText manual;
    private TextView scanHint;
    private boolean handled;
    private boolean typingMode;
    private boolean cameraAllowed;
    private int cameraExpandedHeight;
    private int panelBaseBottom;
    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                cameraAllowed = granted;
                if (granted) {
                    if (!typingMode) resumeCamera();
                } else if (getView() != null) {
                    TextView hint = requireView().findViewById(R.id.scanHint);
                    hint.setText("Caméra refusée — colle un npub");
                    enterTypingMode(true);
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_scan, container, false);
        barcodeView = v.findViewById(R.id.barcodeView);
        cameraWrap = v.findViewById(R.id.scanCameraWrap);
        pausedOverlay = v.findViewById(R.id.scanPausedOverlay);
        manualPanel = v.findViewById(R.id.scanManualPanel);
        scanHint = v.findViewById(R.id.scanHint);
        manual = v.findViewById(R.id.manualNpub);
        panelBaseBottom = manualPanel.getPaddingBottom();

        barcodeView.getBarcodeView().setDecoderFactory(
                new DefaultDecoderFactory(Collections.singletonList(BarcodeFormat.QR_CODE)));
        barcodeView.decodeContinuous(callback);

        View add = v.findViewById(R.id.btnAddManual);
        add.setOnClickListener(view -> {
            Motion.press(add);
            addPeer(manual.getText().toString().trim());
        });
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
        cameraWrap.setOnClickListener(view -> {
            if (typingMode) {
                manual.clearFocus();
                hideIme();
                exitTypingMode(true);
            }
        });
        pausedOverlay.setOnClickListener(view -> {
            manual.clearFocus();
            hideIme();
            exitTypingMode(true);
        });

        bindInsets(v);
        v.post(() -> Motion.staggerChildren((ViewGroup) v));
        return v;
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
        if (bottomNav == null) return;
        float hideY = bottomNav.getHeight() > 0 ? bottomNav.getHeight() : dp(72);
        bottomNav.animate().cancel();
        if (navDivider != null) navDivider.animate().cancel();
        if (imeOpen) {
            if (bottomNav.getVisibility() != View.GONE) {
                bottomNav.animate()
                        .translationY(hideY)
                        .alpha(0f)
                        .setDuration(200)
                        .setInterpolator(new DecelerateInterpolator())
                        .withEndAction(() -> {
                            bottomNav.setVisibility(View.GONE);
                            bottomNav.setTranslationY(0f);
                            bottomNav.setAlpha(1f);
                        })
                        .start();
            }
            if (navDivider != null && navDivider.getVisibility() != View.GONE) {
                navDivider.animate()
                        .alpha(0f)
                        .setDuration(160)
                        .withEndAction(() -> {
                            navDivider.setVisibility(View.GONE);
                            navDivider.setAlpha(1f);
                        })
                        .start();
            }
        } else {
            if (bottomNav.getVisibility() != View.VISIBLE) {
                bottomNav.setVisibility(View.VISIBLE);
                bottomNav.setTranslationY(hideY);
                bottomNav.setAlpha(0f);
                bottomNav.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(260)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
            if (navDivider != null && navDivider.getVisibility() != View.VISIBLE) {
                navDivider.setVisibility(View.VISIBLE);
                navDivider.setAlpha(0f);
                navDivider.animate().alpha(1f).setDuration(220).start();
            }
        }
    }

    private void ensureChromeRefs() {
        if (bottomNav == null) {
            View shell = getParentFragment() != null ? getParentFragment().getView() : null;
            if (shell != null) {
                bottomNav = shell.findViewById(R.id.bottomNav);
                navDivider = shell.findViewById(R.id.navDivider);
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
        scanHint.setText(R.string.scan_paused_hint);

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
        scanHint.setText(R.string.scan_hint);
        expandCamera(animate);
        if (cameraAllowed && isResumed()) resumeCamera();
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
        if (barcodeView != null) {
            try {
                barcodeView.pause();
            } catch (Exception ignored) {
            }
        }
    }

    private void resumeCamera() {
        if (barcodeView == null || typingMode) return;
        handled = false;
        try {
            barcodeView.resume();
        } catch (Exception ignored) {
        }
    }

    private void hideIme() {
        if (manual == null) return;
        androidx.core.view.WindowInsetsControllerCompat c =
                ViewCompat.getWindowInsetsController(manual);
        if (c != null) c.hide(WindowInsetsCompat.Type.ime());
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private final BarcodeCallback callback = new BarcodeCallback() {
        @Override
        public void barcodeResult(BarcodeResult result) {
            if (typingMode) return;
            if (result == null || result.getText() == null || handled) return;
            handled = true;
            addPeer(result.getText());
        }
    };

    private void addPeer(String raw) {
        if (raw == null || raw.isEmpty()) return;
        try {
            String peer = ((MainActivity) requireActivity()).nostr().addContactFromNpub(raw);
            Toast.makeText(requireContext(), "Contact ajouté", Toast.LENGTH_SHORT).show();
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showThread(peer);
            }
        } catch (Exception e) {
            handled = false;
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        cameraAllowed = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        if (cameraAllowed) {
            if (!typingMode) resumeCamera();
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    @Override
    public void onPause() {
        pauseCamera();
        restoreChrome();
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        restoreChrome();
        barcodeView = null;
        cameraWrap = null;
        pausedOverlay = null;
        manualPanel = null;
        manual = null;
        bottomNav = null;
        navDivider = null;
        super.onDestroyView();
    }

    private void restoreChrome() {
        ensureChromeRefs();
        if (bottomNav != null) {
            bottomNav.animate().cancel();
            bottomNav.setVisibility(View.VISIBLE);
            bottomNav.setTranslationY(0f);
            bottomNav.setAlpha(1f);
        }
        if (navDivider != null) {
            navDivider.animate().cancel();
            navDivider.setVisibility(View.VISIBLE);
            navDivider.setTranslationY(0f);
            navDivider.setAlpha(1f);
        }
    }
}
