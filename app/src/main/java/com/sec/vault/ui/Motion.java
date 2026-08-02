package com.sec.vault.ui;

import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.fragment.app.FragmentTransaction;

import com.sec.vault.R;

final class Motion {
    private Motion() {}

    static void enterGate(View root) {
        View brand = root.findViewById(R.id.gateBrand);
        View form = root.findViewById(R.id.gateForm);
        if (brand != null) {
            brand.setAlpha(0f);
            brand.setTranslationY(36f);
            brand.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(480)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
        }
        if (form != null) {
            form.setAlpha(0f);
            form.setTranslationY(48f);
            form.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(120)
                    .setDuration(480)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
        }
    }

    static void reveal(View view) {
        if (view.getVisibility() == View.VISIBLE) return;
        view.setVisibility(View.VISIBLE);
        view.setAlpha(0f);
        view.setTranslationY(16f);
        view.setScaleX(0.98f);
        view.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    static void hide(View view) {
        if (view.getVisibility() != View.VISIBLE) return;
        view.animate()
                .alpha(0f)
                .translationY(10f)
                .setDuration(180)
                .withEndAction(() -> {
                    view.setVisibility(View.GONE);
                    view.setAlpha(1f);
                    view.setTranslationY(0f);
                })
                .start();
    }

    static void press(View view) {
        view.animate()
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(80)
                .withEndAction(() -> view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(140)
                        .setInterpolator(new OvershootInterpolator(1.4f))
                        .start())
                .start();
    }

    static void staggerChildren(ViewGroup group) {
        int delay = 40;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(18f);
            child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(i * delay)
                    .setDuration(320)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    /** Push deeper (chat / channel): enter from right, exit to left. Pop reverses. */
    static FragmentTransaction withSlideForward(FragmentTransaction tx) {
        return tx.setCustomAnimations(
                R.anim.slide_in_right,
                R.anim.slide_out_left,
                R.anim.slide_in_left,
                R.anim.slide_out_right
        );
    }

    /** Tab to the right (higher index). */
    static FragmentTransaction withSlideLeft(FragmentTransaction tx) {
        return tx.setCustomAnimations(
                R.anim.slide_in_right,
                R.anim.slide_out_left,
                R.anim.slide_in_left,
                R.anim.slide_out_right
        );
    }

    /** Tab to the left (lower index). */
    static FragmentTransaction withSlideRight(FragmentTransaction tx) {
        return tx.setCustomAnimations(
                R.anim.slide_in_left,
                R.anim.slide_out_right,
                R.anim.slide_in_right,
                R.anim.slide_out_left
        );
    }

    /** @deprecated use {@link #withSlideForward} */
    @Deprecated
    static FragmentTransaction withFadeSlide(FragmentTransaction tx) {
        return withSlideForward(tx);
    }

    /** @deprecated use directional slides */
    @Deprecated
    static FragmentTransaction withFade(FragmentTransaction tx) {
        return withSlideForward(tx);
    }

    static void start(View view, int animRes) {
        view.startAnimation(AnimationUtils.loadAnimation(view.getContext(), animRes));
    }
}
