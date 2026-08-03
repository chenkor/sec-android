package com.sec.vault.ui;

import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.nostr.NostrService;

public class ShellFragment extends Fragment implements NostrService.UiListener {
    private TextView status;
    private TextView title;
    private TextView meHandle;
    private ImageView meAvatar;
    private BottomNavigationView nav;
    private View topbar;
    private View topDivider;
    private View navDivider;
    private String statusKind = "wait";
    /** Bottom-nav order index; -1 = not initialized (no slide on first paint). */
    private int tabIndex = -1;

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
        navDivider = v.findViewById(R.id.navDivider);
        refreshIdentityHeader();

        meAvatar.setOnClickListener(view -> {
            if (nav != null) nav.setSelectedItemId(R.id.nav_profil);
        });

        nav = v.findViewById(R.id.bottomNav);
        nav.setOnItemSelectedListener(item -> {
            clearChildBackStack();
            int idNav = item.getItemId();
            if (idNav == R.id.nav_channels) {
                showRoot(new ChannelsFragment(), getString(R.string.nav_channels), 0);
                return true;
            }
            if (idNav == R.id.nav_messages) {
                showRoot(new MessagesFragment(), getString(R.string.nav_messages), 1);
                return true;
            }
            if (idNav == R.id.nav_scan) {
                showRoot(new ScanFragment(), getString(R.string.nav_scan), 2);
                return true;
            }
            if (idNav == R.id.nav_profil) {
                showRoot(new ProfilFragment(), getString(R.string.nav_profil), 3);
                return true;
            }
            return false;
        });

        getChildFragmentManager().addOnBackStackChangedListener(this::onChildBackStackChanged);

        nav.setSelectedItemId(R.id.nav_channels);
        applyStatusStyle("wait");
        return v;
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
        if (nav != null) nav.setSelectedItemId(R.id.nav_scan);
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
        // Resume mesh quietly — never re-open the discoverable system dialog.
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
        return false;
    }

    public void showThread(String peerHex) {
        showDetail(ThreadFragment.newInstance(peerHex), getString(R.string.nav_messages));
        if (nav != null) nav.getMenu().findItem(R.id.nav_messages).setChecked(true);
    }

    public void showChannel(String categoryId) {
        showDetail(ChannelFragment.newInstance(categoryId), getString(R.string.nav_channels));
        if (nav != null) nav.getMenu().findItem(R.id.nav_channels).setChecked(true);
    }

    public void showChannels() {
        clearChildBackStack();
        showRoot(new ChannelsFragment(), getString(R.string.nav_channels), 0);
        if (nav != null) nav.getMenu().findItem(R.id.nav_channels).setChecked(true);
    }

    public void showMessages() {
        clearChildBackStack();
        showRoot(new MessagesFragment(), getString(R.string.nav_messages), 1);
        if (nav != null) nav.getMenu().findItem(R.id.nav_messages).setChecked(true);
    }

    private void showRoot(Fragment f, String t, int newIndex) {
        setTitle(t);
        FragmentTransaction tx = getChildFragmentManager().beginTransaction();
        if (tabIndex >= 0 && newIndex != tabIndex) {
            if (newIndex > tabIndex) Motion.withSlideLeft(tx);
            else Motion.withSlideRight(tx);
        }
        tabIndex = newIndex;
        tx.replace(R.id.content, f).commit();
        updateChrome();
    }

    private void showDetail(Fragment f, String t) {
        setTitle(t);
        Motion.withSlideForward(getChildFragmentManager().beginTransaction())
                .replace(R.id.content, f)
                .addToBackStack(f.getClass().getSimpleName())
                .commit();
        updateChrome();
    }

    private void setTitle(String t) {
        if (title == null) return;
        title.setText(t);
        title.animate().cancel();
        title.setAlpha(0.35f);
        title.animate().alpha(1f).setDuration(220).start();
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
        if (current instanceof ChannelFragment || current instanceof ChannelsFragment) {
            setTitle(getString(R.string.nav_channels));
            if (nav != null) nav.getMenu().findItem(R.id.nav_channels).setChecked(true);
        } else if (current instanceof ThreadFragment || current instanceof MessagesFragment) {
            setTitle(getString(R.string.nav_messages));
            if (nav != null) nav.getMenu().findItem(R.id.nav_messages).setChecked(true);
        } else if (current instanceof ScanFragment) {
            setTitle(getString(R.string.nav_scan));
        } else if (current instanceof ProfilFragment) {
            setTitle(getString(R.string.nav_profil));
        }
        refreshUnreadBadge();
    }

    private void updateChrome() {
        boolean detail = getChildFragmentManager().getBackStackEntryCount() > 0;
        int vis = detail ? View.GONE : View.VISIBLE;
        if (topbar != null) topbar.setVisibility(vis);
        if (topDivider != null) topDivider.setVisibility(vis);
        if (nav != null) nav.setVisibility(vis);
        if (navDivider != null) navDivider.setVisibility(vis);
    }

    private void refreshUnreadBadge() {
        if (nav == null || !isAdded()) return;
        // Badges are drawn outside the icon bounds — disable clipping.
        nav.setClipChildren(false);
        nav.setClipToPadding(false);
        if (nav.getChildCount() > 0 && nav.getChildAt(0) instanceof ViewGroup) {
            ViewGroup menu = (ViewGroup) nav.getChildAt(0);
            menu.setClipChildren(false);
            menu.setClipToPadding(false);
        }

        int n = SecApp.get().store().totalUnreadDms();
        BadgeDrawable badge = nav.getOrCreateBadge(R.id.nav_messages);
        badge.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.accent));
        badge.setBadgeTextColor(ContextCompat.getColor(requireContext(), R.color.bg));
        badge.setMaxCharacterCount(3);
        if (n > 0) {
            badge.setVisible(true);
            badge.setNumber(n);
        } else {
            badge.setVisible(false);
            badge.clearNumber();
        }

        // Pending channel invites → badge on Channels.
        int invites = SecApp.get().store().pendingInvites().size();
        BadgeDrawable chanBadge = nav.getOrCreateBadge(R.id.nav_channels);
        chanBadge.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.accent));
        chanBadge.setBadgeTextColor(ContextCompat.getColor(requireContext(), R.color.bg));
        chanBadge.setMaxCharacterCount(3);
        if (invites > 0) {
            chanBadge.setVisible(true);
            chanBadge.setNumber(invites);
        } else {
            chanBadge.setVisible(false);
            chanBadge.clearNumber();
        }
    }

    private void applyStatusStyle(String kind) {
        statusKind = kind == null ? "wait" : kind;
        if (status == null) return;
        int fill;
        int stroke;
        int text;
        switch (statusKind) {
            case "on":
                fill = R.color.accent_dim;
                stroke = R.color.accent;
                text = R.color.accent;
                break;
            case "off":
                fill = R.color.status_off_dim;
                stroke = R.color.status_off;
                text = R.color.status_off;
                break;
            default:
                fill = R.color.status_wait_dim;
                stroke = R.color.status_wait;
                text = R.color.status_wait;
                break;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(999f);
        bg.setColor(ContextCompat.getColor(requireContext(), fill));
        bg.setStroke(2, ContextCompat.getColor(requireContext(), stroke));
        status.setBackground(bg);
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
