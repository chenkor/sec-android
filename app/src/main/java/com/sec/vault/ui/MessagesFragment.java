package com.sec.vault.ui;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.NostrService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MessagesFragment extends Fragment implements NostrService.UiListener {
    private final List<LocalStore.Contact> data = new ArrayList<>();
    private ConvAdapter adapter;
    private View empty;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_messages, container, false);
        empty = v.findViewById(R.id.convEmpty);
        View scanBtn = v.findViewById(R.id.btnEmptyScan);
        if (scanBtn != null) {
            scanBtn.setOnClickListener(view -> {
                Fragment parent = getParentFragment();
                if (parent instanceof ShellFragment) ((ShellFragment) parent).openScan();
            });
        }
        RecyclerView list = v.findViewById(R.id.convList);
        adapter = new ConvAdapter(data, peer -> {
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showThread(peer);
            }
        });
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setAdapter(adapter);
        reload();
        return v;
    }

    private void reload() {
        LocalStore store = SecApp.get().store();
        // inbox() first: purges leaked CS:/CM: control rows and scrubs contact previews.
        List<LocalStore.ChatMessage> inbox = store.inbox();
        Map<String, LocalStore.Contact> map = new HashMap<>();
        for (LocalStore.Contact c : store.contacts()) map.put(c.pubkey, c);
        for (LocalStore.ChatMessage m : inbox) {
            if (m == null || m.peer == null) continue;
            LocalStore.Contact c = map.get(m.peer);
            if (c == null) {
                c = new LocalStore.Contact();
                c.pubkey = m.peer;
                c.addedAt = m.ts;
                map.put(m.peer, c);
            }
            if (m.ts >= c.lastTs) {
                c.lastTs = m.ts;
                c.lastText = m.text;
            }
        }
        data.clear();
        data.addAll(map.values());
        data.sort((a, b) -> Long.compare(Math.max(b.lastTs, b.addedAt), Math.max(a.lastTs, a.addedAt)));
        adapter.notifyDataSetChanged();
        empty.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
    }

    @Override public void onResume() {
        super.onResume();
        ((MainActivity) requireActivity()).nostr().addUiListener(this);
        reload();
    }

    @Override public void onPause() {
        super.onPause();
        ((MainActivity) requireActivity()).nostr().removeUiListener(this);
    }

    @Override public void onFeedUpdated() {}
    @Override public void onInboxUpdated() { reload(); }
    @Override public void onStatus(String label, String kind) {}
    @Override public void onRelaysChanged() {}

    interface Open { void open(String peer); }

    static class ConvAdapter extends RecyclerView.Adapter<ConvAdapter.VH> {
        private final List<LocalStore.Contact> data;
        private final Open open;

        ConvAdapter(List<LocalStore.Contact> data, Open open) {
            this.data = data;
            this.open = open;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_conv, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            LocalStore.Contact c = data.get(position);
            String seed = c.npub != null ? c.npub : c.pubkey;
            h.name.setText(ProfileUi.nameFor(c.pubkey, seed));
            h.preview.setText(previewLabel(h.itemView.getContext(), c.lastText));
            long ts = Math.max(c.lastTs, c.addedAt);
            h.when.setText(TimeFmt.list(ts));
            h.avatar.setImageBitmap(ProfileUi.avatarFor(c.pubkey, 128));

            int unread = SecApp.get().store().unreadDmCount(c.pubkey);
            boolean hasUnread = unread > 0;
            if (h.dot != null) h.dot.setVisibility(View.GONE);
            if (hasUnread) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(unread > 99 ? "99+" : String.valueOf(unread));
                h.preview.setTextColor(h.itemView.getContext().getColor(R.color.ink));
                h.when.setTextColor(h.itemView.getContext().getColor(R.color.accent));
                h.name.setTypeface(null, android.graphics.Typeface.BOLD);
            } else {
                h.badge.setVisibility(View.GONE);
                h.preview.setTextColor(h.itemView.getContext().getColor(R.color.muted));
                h.when.setTextColor(h.itemView.getContext().getColor(R.color.muted));
                h.name.setTypeface(null, android.graphics.Typeface.NORMAL);
            }
            h.itemView.setOnClickListener(v -> open.open(c.pubkey));
        }

        @Override public int getItemCount() { return data.size(); }

        private static String previewLabel(Context ctx, String raw) {
            if (raw == null || raw.isEmpty()) {
                return ctx.getString(R.string.new_conversation);
            }
            String t = raw.trim();
            if (t.contains("Message vocal") || t.contains("Voice message") || t.startsWith("🎤") || "Audio".equalsIgnoreCase(t)) {
                return ctx.getString(R.string.voice_preview);
            }
            return raw;
        }

        static class VH extends RecyclerView.ViewHolder {
            TextView name, preview, when, badge;
            ImageView avatar;
            View dot;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.convName);
                preview = v.findViewById(R.id.convPreview);
                when = v.findViewById(R.id.convWhen);
                badge = v.findViewById(R.id.convUnreadCount);
                avatar = v.findViewById(R.id.convAvatar);
                dot = v.findViewById(R.id.convUnreadDot);
            }
        }
    }
}
