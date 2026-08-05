package com.sec.vault.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.imageview.ShapeableImageView;
import com.sec.vault.R;
import com.sec.vault.crypto.Identity;
import com.sec.vault.data.LocalStore;

/** Accounts card: tap a row to switch, press and hold to delete. */
public class AccountsSheetFragment extends BottomSheetDialogFragment {
    private static final String TAG_CREATE = "new_account";
    private static final String TAG_DELETE = "delete_account";

    private LinearLayout container;
    private TextView empty;
    private View group;
    private NestedScrollView scroll;
    private String pendingDeletePub;

    public static AccountsSheetFragment newInstance() {
        return new AccountsSheetFragment();
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_SEC_BottomSheet);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup parent,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_accounts, parent, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        container = view.findViewById(R.id.accountContainer);
        empty = view.findViewById(R.id.accountsEmpty);
        group = view.findViewById(R.id.accountGroup);
        scroll = view.findViewById(R.id.accountScroll);
        group.setClipToOutline(true);
        view.findViewById(R.id.btnAccountsClose).setOnClickListener(v -> dismiss());
        view.findViewById(R.id.btnNewAccount).setOnClickListener(v -> askNewAccount());

        getChildFragmentManager().setFragmentResultListener(FormSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    if (!TAG_CREATE.equals(result.getString(FormSheetFragment.RESULT_TAG))) return;
                    if (!FormSheetFragment.ACTION_PRIMARY.equals(
                            result.getString(FormSheetFragment.RESULT_ACTION))) return;
                    createAccount(result.getString(FormSheetFragment.RESULT_VALUE, ""));
                });
        getChildFragmentManager().setFragmentResultListener(ConfirmSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    if (!TAG_DELETE.equals(result.getString(ConfirmSheetFragment.RESULT_TAG))) return;
                    if (!result.getBoolean(ConfirmSheetFragment.RESULT_CONFIRMED)) return;
                    if (pendingDeletePub == null) return;
                    String pub = pendingDeletePub;
                    pendingDeletePub = null;
                    deleteAccount(pub);
                });

        refresh();
    }

    private void refresh() {
        if (container == null || !isAdded()) return;
        container.removeAllViews();
        MainActivity act = (MainActivity) requireActivity();
        Identity me = act.vault().getIdentity();
        if (me == null) me = act.nostr().identity();
        String mePub = me == null ? "" : me.pubHex;

        LayoutInflater inflater = LayoutInflater.from(requireContext());
        java.util.List<LocalStore.Circle> list = act.circles().list();
        int added = 0;
        int line = ContextCompat.getColor(requireContext(), R.color.line);
        for (LocalStore.Circle c : list) {
            if (c == null || c.pubHex == null) continue;
            boolean active = c.pubHex.equalsIgnoreCase(mePub);

            if (added > 0) {
                View divider = new View(requireContext());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                lp.setMarginStart(dp(74));
                divider.setLayoutParams(lp);
                divider.setBackgroundColor(line);
                container.addView(divider);
            }

            View row = inflater.inflate(R.layout.item_account, container, false);
            ShapeableImageView avatar = row.findViewById(R.id.accountAvatar);
            View ring = row.findViewById(R.id.accountRing);
            TextView label = row.findViewById(R.id.accountLabel);
            TextView npub = row.findViewById(R.id.accountNpub);
            TextView tag = row.findViewById(R.id.accountTag);
            ImageView chevron = row.findViewById(R.id.accountChevron);

            String rawKey = c.npub == null ? c.pubHex : c.npub;
            label.setText(c.label == null || c.label.trim().isEmpty()
                    ? Identicon.shortHandle(rawKey)
                    : c.label);
            npub.setText(Identicon.shortKey(rawKey));
            avatar.setImageBitmap(ProfileUi.avatarFor(c.pubHex, 96));

            if (active) {
                tag.setVisibility(View.VISIBLE);
                ring.setVisibility(View.VISIBLE);
                chevron.setVisibility(View.GONE);
            } else {
                tag.setVisibility(View.GONE);
                ring.setVisibility(View.GONE);
                chevron.setVisibility(View.VISIBLE);
            }

            final String pub = c.pubHex;
            final String name = label.getText().toString();
            if (!active) {
                row.setOnClickListener(v -> switchTo(act, pub, name));
                row.setOnLongClickListener(v -> {
                    askDelete(act, pub, name);
                    return true;
                });
            } else {
                // The active account cannot be switched to or deleted from under itself.
                row.setOnLongClickListener(v -> {
                    Toast.makeText(requireContext(),
                            "Switch to another account first", Toast.LENGTH_SHORT).show();
                    return true;
                });
            }
            container.addView(row);
            added++;
        }

        boolean none = added == 0;
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        container.setVisibility(none ? View.GONE : View.VISIBLE);
        capScrollHeight();
    }

    private void switchTo(MainActivity act, String pubHex, String name) {
        try {
            // Do not stop Nostr/Tor here. Stop()+start() aborts libtor in-process.
            boolean needGate = act.circles().needsReauth(pubHex);
            act.circles().switchTo(pubHex);
            runAfterDismiss(act, () -> {
                act.activateSwitchedAccount(true);
                if (!needGate) {
                    Toast.makeText(act, "Switched to " + name, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Throwable e) {
            Toast.makeText(act,
                    e.getMessage() == null ? "Switch failed" : e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void askDelete(MainActivity act, String pubHex, String name) {
        pendingDeletePub = pubHex;
        ConfirmSheetFragment.newInstance(
                TAG_DELETE,
                getString(R.string.account_delete_title, name),
                getString(R.string.account_delete_msg),
                getString(R.string.account_delete),
                true
        ).show(getChildFragmentManager(), "delete_account");
    }

    private void askNewAccount() {
        FormSheetFragment.newInstance(
                TAG_CREATE,
                getString(R.string.new_account_title),
                getString(R.string.new_account_lede),
                getString(R.string.new_account_hint),
                null,
                getString(R.string.new_account_create),
                null,
                null,
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                false, false, false
        ).show(getChildFragmentManager(), "new_account");
    }

    private void createAccount(String label) {
        MainActivity act = (MainActivity) requireActivity();
        try {
            // Do not stop Nostr/Tor here. Stop()+start() aborts libtor in-process.
            Identity next = act.circles().createDisposable(label);
            String toast = "Account active · " + Identicon.shortHandle(next.npub);
            runAfterDismiss(act, () -> {
                act.activateSwitchedAccount(false);
                Toast.makeText(act, toast, Toast.LENGTH_SHORT).show();
            });
        } catch (Throwable e) {
            Toast.makeText(act,
                    e.getMessage() == null ? "Create failed" : e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Dismiss this sheet, then run {@code work} on the next frame so we never
     * rebuild UI underneath a still-attached dialog (process-killing crash).
     */
    private void runAfterDismiss(MainActivity act, Runnable work) {
        Runnable safe = () -> {
            if (act.isFinishing() || act.isDestroyed()) return;
            try {
                work.run();
            } catch (Throwable t) {
                Toast.makeText(act,
                        t.getMessage() == null ? "Account error" : t.getMessage(),
                        Toast.LENGTH_LONG).show();
            }
        };
        dismissAllowingStateLoss();
        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
        if (decor != null) {
            decor.post(safe);
        } else {
            act.runOnUiThread(safe);
        }
    }

    private void deleteAccount(String pubHex) {
        MainActivity act = (MainActivity) requireActivity();
        try {
            act.circles().deleteCircle(pubHex);
            refresh();
            Toast.makeText(requireContext(), "Account deleted", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void capScrollHeight() {
        if (scroll == null) return;
        scroll.post(() -> {
            if (!isAdded() || scroll == null) return;
            int max = Math.round(getResources().getDisplayMetrics().heightPixels * 0.48f);
            View child = scroll.getChildAt(0);
            if (child == null) return;
            int want = child.getMeasuredHeight();
            if (want <= 0) {
                child.measure(
                        View.MeasureSpec.makeMeasureSpec(scroll.getWidth(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                want = child.getMeasuredHeight();
            }
            ViewGroup.LayoutParams lp = scroll.getLayoutParams();
            int next = want > max ? max : ViewGroup.LayoutParams.WRAP_CONTENT;
            if (lp.height != next) {
                lp.height = next;
                scroll.setLayoutParams(lp);
            }
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (!(getDialog() instanceof BottomSheetDialog)) return;
        BottomSheetDialog sheet = (BottomSheetDialog) getDialog();
        FrameLayout bottom = sheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (bottom != null) {
            bottom.setBackgroundResource(android.R.color.transparent);
            BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bottom);
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setDraggable(true);
        }
        if (sheet.getWindow() != null) {
            sheet.getWindow().setDimAmount(0.55f);
        }
        capScrollHeight();
    }
}
