package com.sec.vault.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.sec.vault.BuildConfig;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.nostr.NostrService;

public class ShellFragment extends Fragment implements NostrService.UiListener {
    private static final PathInterpolator LIQUID = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    private TextView status;
    private TextView title;
    private TextView meHandle;
    private ImageView meAvatar;
    private ViewGroup navRow;
    private View navPill;
    private View navIndicator;
    private View topbar;
    private View topDivider;
    private String statusKind = "wait";
    /** Bottom-nav order index; -1 = not initialized (no slide on first paint). */
    private int tabIndex = -1;
    @IdRes private int selectedNavId = 0;
    @Nullable private ValueAnimator indicatorAnim;

    private static final int[] NAV_IDS = {
            R.id.nav_channels,
            R.id.nav_messages,
            R.id.nav_scan,
            R.id.nav_debug,
            R.id.nav_profil
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_shell, container, false);
        status = v.findViewById(R.id.status);
        title = v.findViewById(R.id.title);
        meHandle = v.findViewById(R.id.meHandle);
        meAvatar = v.findViewById(R.id.meAvatar);
        topbar = v.findViewById(R.id.topbar);
        topDivider = v.findViewById(R.id.topDivider);
        navPill = v.findViewById(R.id.navPill);
        navRow = v.findViewById(R.id.bottomNav);
        navIndicator = v.findViewById(R.id.navIndicator);
        refreshIdentityHeader();

        meAvatar.setOnClickListener(view -> selectTab(R.id.nav_profil, true));

        if (!BuildConfig.DEBUG) {
            View debug = v.findViewById(R.id.nav_debug);
            if (debug != null) debug.setVisibility(View.GONE);
        }

        for (int id : NAV_IDS) {
            View item = v.findViewById(id);
            if (item == null || item.getVisibility() == View.GONE) continue;
            final int tabId = id;
            item.setOnClickListener(view -> selectTab(tabId, true));
        }

        getChildFragmentManager().addOnBackStackChangedListener(this::onChildBackStackChanged);

        selectTab(R.id.nav_channels, true);
        applyStatusStyle("wait");
        return v;
    }

    @Override
    public void onDestroyView() {
        if (indicatorAnim != null) {
            indicatorAnim.cancel();
            indicatorAnim = null;
        }
        super.onDestroyView();
    }

    public void refreshIdentityHeader() {
        if (meHandle == null || meAvatar == null) return;
        Identity id = ((MainActivity) requireActivity()).vault().getIdentity();
        if (id == null) id = ((MainActivity) requireActivity()).nostr().identity();
        if (id == null) return;
        meHandle.setText(ProfileUi.myName(id));
        meAvatar.setImageBitmap(ProfileUi.myAvatar(id, 128));
    }

    public void openScan() {
        selectTab(R.id.nav_scan, true);
    }

    /**
     * Soft account switch: keep this shell alive, drop nested sheets/details,
     * and land on Channels with the new identity. Replacing the whole shell
     * while an accounts bottom-sheet was dismissing crashed the process.
     */
    public void onAccountChanged() {
        if (!isAdded()) return;
        try {
            FragmentManager fm = getChildFragmentManager();
            for (Fragment child : new java.util.ArrayList<>(fm.getFragments())) {
                if (child instanceof androidx.fragment.app.DialogFragment && child.isAdded()) {
                    ((androidx.fragment.app.DialogFragment) child).dismissAllowingStateLoss();
                }
            }
            clearChildBackStack();
            tabIndex = -1;
            selectedNavId = 0;
            refreshIdentityHeader();
            selectTab(R.id.nav_channels, true);
            refreshUnreadBadge();
        } catch (Exception e) {
            if (isAdded()) {
                Toast.makeText(requireContext(),
                        e.getMessage() == null ? "Account switched" : e.getMessage(),
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        MainActivity act = (MainActivity) requireActivity();
        act.nostr().addUiListener(this);
        refreshIdentityHeader();
        refreshUnreadBadge();
        String peer = act.consumeThreadPeer();
        if (peer != null) showThread(peer);
        updateChrome();
        if (act.nostr().isBluetoothMode()) {
            act.ensureBluetoothMeshQuiet();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        ((MainActivity) requireActivity()).nostr().removeUiListener(this);
    }

    public boolean goBack() {
        FragmentManager fm = getChildFragmentManager();
        if (fm.getBackStackEntryCount() > 0) {
            fm.popBackStack();
            return true;
        }
        Fragment current = fm.findFragmentById(R.id.content);
        if (!(current instanceof ChannelsFragment)) {
            selectTab(R.id.nav_channels, true);
            return true;
        }
        return false;
    }

    public void showThread(String peerHex) {
        try {
            ((MainActivity) requireActivity()).nostr().subscribePeerMeta(peerHex);
        } catch (Exception ignored) {
        }
        showDetail(ThreadFragment.newInstance(peerHex), getString(R.string.nav_messages));
        selectTab(R.id.nav_messages, false);
    }

    public void showChannel(String categoryId) {
        showServerRooms(categoryId);
    }

    public void showServerRooms(String serverId) {
        showDetail(ServerRoomsFragment.newInstance(serverId), getString(R.string.nav_channels));
        selectTab(R.id.nav_channels, false);
    }

    public void showChannel(String categoryId, String roomId) {
        showDetail(ChannelFragment.newInstance(categoryId, roomId), getString(R.string.nav_channels));
        selectTab(R.id.nav_channels, false);
    }

    public void showChannels() {
        clearChildBackStack();
        showRoot(new ChannelsFragment(), getString(R.string.nav_channels), 0);
        selectTab(R.id.nav_channels, false);
    }

    public void showMessages() {
        clearChildBackStack();
        showRoot(new MessagesFragment(), getString(R.string.nav_messages), 1);
        selectTab(R.id.nav_messages, false);
    }

    /** @param navigate when true, also swap the root fragment. */
    private void selectTab(@IdRes int id, boolean navigate) {
        if (navRow == null) return;
        if (!BuildConfig.DEBUG && id == R.id.nav_debug) return;

        boolean changed = selectedNavId != id;
        if (changed) {
            applyNavSelection(id, selectedNavId != 0);
            selectedNavId = id;
        } else {
            applyNavSelection(id, false);
        }

        if (!navigate) return;
        if (!changed && getChildFragmentManager().getBackStackEntryCount() == 0) {
            Fragment current = getChildFragmentManager().findFragmentById(R.id.content);
            if (current != null) return;
        }

        clearChildBackStack();
        if (id == R.id.nav_channels) {
            showRoot(new ChannelsFragment(), getString(R.string.nav_channels), 0);
        } else if (id == R.id.nav_messages) {
            showRoot(new MessagesFragment(), getString(R.string.nav_messages), 1);
        } else if (id == R.id.nav_scan) {
            showRoot(new ScanFragment(), getString(R.string.nav_scan), 2);
        } else if (id == R.id.nav_debug) {
            showRoot(new DebugFragment(), getString(R.string.nav_debug), 3);
        } else if (id == R.id.nav_profil) {
            showRoot(new ProfilFragment(), getString(R.string.nav_profil), 4);
        }
    }

    private void applyNavSelection(@IdRes int selectedId, boolean animate) {
        int accent = ContextCompat.getColor(requireContext(), R.color.accent);
        int muted = ContextCompat.getColor(requireContext(), R.color.muted);
        for (int id : NAV_IDS) {
            View item = navRow.findViewById(id);
            if (item == null || item.getVisibility() == View.GONE) continue;
            ImageView icon = iconFor(id);
            if (icon != null) {
                ImageViewCompat.setImageTintList(
                        icon, ColorStateList.valueOf(id == selectedId ? accent : muted));
            }
        }
        moveIndicatorTo(selectedId, animate);
    }

    private void moveIndicatorTo(@IdRes int selectedId, boolean animate) {
        if (navIndicator == null || navRow == null) return;
        View target = navRow.findViewById(selectedId);
        if (target == null || target.getVisibility() == View.GONE) return;

        Runnable place = () -> {
            if (!isAdded() || navIndicator == null || target.getWidth() == 0) return;
            float toX = target.getLeft() + (target.getWidth() - navIndicator.getWidth()) * 0.5f;
            if (!animate || navIndicator.getWidth() == 0) {
                cancelIndicatorAnim();
                navIndicator.setTranslationX(toX);
                navIndicator.setScaleX(1f);
                navIndicator.setScaleY(1f);
                navIndicator.setAlpha(1f);
                return;
            }
            animateIndicator(toX);
        };

        if (target.getWidth() == 0 || navIndicator.getWidth() == 0) {
            navRow.post(place);
        } else {
            place.run();
        }
    }

    private void animateIndicator(float toX) {
        cancelIndicatorAnim();
        float fromX = navIndicator.getTranslationX();
        float dist = Math.abs(toX - fromX);
        if (dist < 1f) {
            navIndicator.setTranslationX(toX);
            navIndicator.setScaleX(1f);
            navIndicator.setScaleY(1f);
            return;
        }

        // Pure slide. No squash. The motion itself is the click feedback.
        long duration = Math.min(190L, Math.max(120L, (long) (100f + dist * 0.12f)));

        navIndicator.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(duration);
        anim.setInterpolator(LIQUID);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            navIndicator.setTranslationX(fromX + (toX - fromX) * t);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                finishIndicator(toX);
            }

            @Override public void onAnimationCancel(Animator animation) {
                if (navIndicator != null) finishIndicator(navIndicator.getTranslationX());
            }
        });
        indicatorAnim = anim;
        anim.start();
    }

    private void finishIndicator(float x) {
        if (navIndicator == null) return;
        navIndicator.setTranslationX(x);
        navIndicator.setScaleX(1f);
        navIndicator.setScaleY(1f);
        navIndicator.setLayerType(View.LAYER_TYPE_NONE, null);
        indicatorAnim = null;
    }

    private void cancelIndicatorAnim() {
        if (indicatorAnim != null) {
            indicatorAnim.cancel();
            indicatorAnim = null;
        }
    }

    @Nullable
    private ImageView iconFor(@IdRes int id) {
        if (id == R.id.nav_channels) return navRow.findViewById(R.id.nav_channels_icon);
        if (id == R.id.nav_messages) return navRow.findViewById(R.id.nav_messages_icon);
        if (id == R.id.nav_scan) return navRow.findViewById(R.id.nav_scan_icon);
        if (id == R.id.nav_debug) return navRow.findViewById(R.id.nav_debug_icon);
        if (id == R.id.nav_profil) return navRow.findViewById(R.id.nav_profil_icon);
        return null;
    }

    private void showRoot(Fragment f, String t, int newIndex) {
        setTitle(t);
        FragmentTransaction tx = getChildFragmentManager().beginTransaction();
        if (tabIndex >= 0 && newIndex != tabIndex) {
            if (newIndex > tabIndex) Motion.withSlideLeft(tx);
            else Motion.withSlideRight(tx);
        }
        tabIndex = newIndex;
        tx.replace(R.id.content, f).commitNow();
        updateChrome();
    }

    private void showDetail(Fragment f, String t) {
        setTitle(t);
        // Hide dock immediately so it never sits over the composer.
        setChromeVisible(false);
        // commitNow() is illegal with addToBackStack — use commit + flush.
        Motion.withSlideForward(getChildFragmentManager().beginTransaction())
               .replace(R.id.content, f)
               .addToBackStack(f.getClass().getSimpleName())
               .commit();
        getChildFragmentManager().executePendingTransactions();
        updateChrome();
    }

    private void setTitle(String t) {
        if (title == null) return;
        title.setText(t);
    }

    private void clearChildBackStack() {
        FragmentManager fm = getChildFragmentManager();
        if (fm.getBackStackEntryCount() > 0) {
            fm.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }
        updateChrome();
    }

    private void onChildBackStackChanged() {
        updateChrome();
        Fragment current = getChildFragmentManager().findFragmentById(R.id.content);
        if (current instanceof ChannelFragment
                || current instanceof ServerRoomsFragment
                || current instanceof ChannelsFragment) {
            setTitle(getString(R.string.nav_channels));
            selectTab(R.id.nav_channels, false);
        } else if (current instanceof ThreadFragment || current instanceof MessagesFragment) {
            setTitle(getString(R.string.nav_messages));
            selectTab(R.id.nav_messages, false);
        } else if (current instanceof ScanFragment) {
            setTitle(getString(R.string.nav_scan));
            selectTab(R.id.nav_scan, false);
        } else if (current instanceof DebugFragment) {
            setTitle(getString(R.string.nav_debug));
            selectTab(R.id.nav_debug, false);
        } else if (current instanceof ProfilFragment) {
            setTitle(getString(R.string.nav_profil));
            selectTab(R.id.nav_profil, false);
        }
        refreshUnreadBadge();
    }

    /** Public so child screens (e.g. Scan) can re-sync instead of force-showing the dock. */
    public void updateChrome() {
        Fragment current = getChildFragmentManager().findFragmentById(R.id.content);
        boolean detail = getChildFragmentManager().getBackStackEntryCount() > 0
                || current instanceof ThreadFragment
                || current instanceof ChannelFragment;
        setChromeVisible(!detail);
    }

    private void setChromeVisible(boolean visible) {
        int vis = visible ? View.VISIBLE : View.GONE;
        if (topbar != null) topbar.setVisibility(vis);
        if (topDivider != null) topDivider.setVisibility(vis);
        if (navPill != null) {
            navPill.animate().cancel();
            navPill.setTranslationY(0f);
            navPill.setAlpha(1f);
            navPill.setVisibility(vis);
        } else if (navRow != null) {
            navRow.setVisibility(vis);
        }
    }

    public void refreshUnreadBadge() {
        if (navRow == null || !isAdded()) return;
        setBadge(R.id.nav_messages_badge, SecApp.get().store().totalUnreadDms());
        setBadge(R.id.nav_channels_badge, SecApp.get().store().pendingInvites().size());
    }

    private void setBadge(@IdRes int badgeId, int count) {
        TextView badge = navRow.findViewById(badgeId);
        if (badge == null) return;
        if (count > 0) {
            badge.setVisibility(View.VISIBLE);
            badge.setText(count > 99 ? "99+" : String.valueOf(count));
        } else {
            badge.setVisibility(View.GONE);
            badge.setText("");
        }
    }

    private void applyStatusStyle(String kind) {
        statusKind = kind == null ? "wait" : kind;
        if (status == null) return;
        int text;
        switch (statusKind) {
            case "on":
                text = R.color.accent;
                break;
            case "off":
                text = R.color.status_off;
                break;
            default:
                text = R.color.status_wait;
                break;
        }
        status.setBackground(null);
        status.setTextColor(ContextCompat.getColor(requireContext(), text));
    }

    @Override public void onFeedUpdated() { refreshUnreadBadge(); }

    @Override public void onInboxUpdated() { refreshUnreadBadge(); }

    @Override
    public void onStatus(String label, String kind) {
        if (status != null) status.setText(label);
        applyStatusStyle(kind);
    }

    @Override public void onRelaysChanged() {}

    @Override
    public void onProfileUpdated() {
        refreshIdentityHeader();
    }

    @Override
    public void onTransportAlert(String message) {
        if (!isAdded() || message == null || message.isEmpty()) return;
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onBluetoothSetupNeeded() {
        if (!isAdded()) return;
        ((MainActivity) requireActivity()).setupBluetoothP2p();
    }

    @Override
    public void onBluetoothModeEnded() {
        if (!isAdded()) return;
        ((MainActivity) requireActivity()).resetBtPromptFlags();
    }
}
