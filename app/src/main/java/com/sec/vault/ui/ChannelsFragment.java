package com.sec.vault.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.Channels;
import com.sec.vault.nostr.NostrEvent;
import com.sec.vault.nostr.NostrService;

import java.util.ArrayList;
import java.util.List;

public class ChannelsFragment extends Fragment implements NostrService.UiListener {
    private static final String TAG_CREATE = "create_channel";
    private static final String TAG_LEAVE = "leave_channel";
    private static final String TAG_DELETE = "delete_channel";

    private ChannelAdapter adapter;
    private View empty;
    private String pendingActionId;
    private boolean pendingIsDelete;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_channels, container, false);
        empty = v.findViewById(R.id.channelsEmpty);
        RecyclerView list = v.findViewById(R.id.channelList);
        adapter = new ChannelAdapter(
                id -> {
                    Fragment parent = getParentFragment();
                    if (parent instanceof ShellFragment) {
                        ((ShellFragment) parent).showServerRooms(id);
                    }
                },
                this::confirmLeaveOrDelete,
                this::acceptInvite,
                this::declineInvite);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setAdapter(adapter);

        FloatingActionButton fab = v.findViewById(R.id.btnCreateChannel);
        fab.setOnClickListener(view -> {
            Motion.press(fab);
            askCreateChannel();
        });

        getChildFragmentManager().setFragmentResultListener(FormSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    if (!TAG_CREATE.equals(result.getString(FormSheetFragment.RESULT_TAG))) return;
                    if (!FormSheetFragment.ACTION_PRIMARY.equals(
                            result.getString(FormSheetFragment.RESULT_ACTION))) return;
                    createChannel(result.getString(FormSheetFragment.RESULT_VALUE, ""));
                });
        getChildFragmentManager().setFragmentResultListener(ConfirmSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    String tag = result.getString(ConfirmSheetFragment.RESULT_TAG);
                    if (!result.getBoolean(ConfirmSheetFragment.RESULT_CONFIRMED)) return;
                    if (pendingActionId == null) return;
                    String id = pendingActionId;
                    boolean isDelete = pendingIsDelete;
                    pendingActionId = null;
                    pendingIsDelete = false;
                    if (!TAG_LEAVE.equals(tag) && !TAG_DELETE.equals(tag)) return;
                    try {
                        int n;
                        if (isDelete || TAG_DELETE.equals(tag)) {
                            n = ((MainActivity) requireActivity()).nostr().deleteServer(id);
                            Toast.makeText(requireContext(),
                                    getString(R.string.channel_deleted, n), Toast.LENGTH_SHORT).show();
                        } else {
                            n = ((MainActivity) requireActivity()).nostr().leaveChannel(id);
                            Toast.makeText(requireContext(),
                                    getString(R.string.channel_left, n), Toast.LENGTH_SHORT).show();
                        }
                    } catch (Exception e) {
                        Toast.makeText(requireContext(),
                                e.getMessage() == null
                                        ? getString(R.string.channel_owner_cannot_leave)
                                        : e.getMessage(),
                                Toast.LENGTH_SHORT).show();
                    }
                    reload();
                });

        reload();
        return v;
    }

    private void askCreateChannel() {
        FormSheetFragment.newInstance(
                TAG_CREATE,
                getString(R.string.channel_create),
                getString(R.string.channel_custom_desc),
                getString(R.string.channel_create_hint),
                null,
                getString(R.string.channel_create_action),
                null,
                null
        ).show(getChildFragmentManager(), "create_channel");
    }

    private void createChannel(String name) {
        try {
            LocalStore.ChannelRec rec = ((MainActivity) requireActivity())
                    .nostr().createChannel(name);
            Toast.makeText(requireContext(), R.string.channel_created, Toast.LENGTH_SHORT).show();
            reload();
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showServerRooms(rec.id);
            }
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void acceptInvite(String channelId) {
        try {
            ((MainActivity) requireActivity()).nostr().acceptChannelInvite(channelId);
            Toast.makeText(requireContext(), R.string.channel_invite_joined, Toast.LENGTH_SHORT).show();
            reload();
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showServerRooms(channelId);
            }
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void declineInvite(String channelId) {
        try {
            ((MainActivity) requireActivity()).nostr().declineChannelInvite(channelId);
            reload();
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmLeaveOrDelete(String categoryId) {
        Channels.Def def = Channels.byId(categoryId, SecApp.get().store());
        Identity me = SecApp.get().nostr().identity();
        boolean owner = me != null && SecApp.get().store().isChannelStaff(categoryId, me.pubHex);
        pendingActionId = categoryId;
        pendingIsDelete = owner;
        if (owner) {
            ConfirmSheetFragment.newInstance(
                    TAG_DELETE,
                    getString(R.string.channel_delete_title),
                    getString(R.string.channel_delete_msg) + "\n\n« " + def.title(requireContext()) + " »",
                    getString(R.string.channel_delete),
                    true
            ).show(getChildFragmentManager(), "delete_channel");
        } else {
            ConfirmSheetFragment.newInstance(
                    TAG_LEAVE,
                    getString(R.string.channel_leave_title),
                    getString(R.string.channel_leave_msg) + "\n\n« " + def.title(requireContext()) + " »",
                    getString(R.string.channel_leave),
                    true
            ).show(getChildFragmentManager(), "leave_channel");
        }
    }

    private void reload() {
        if (adapter == null) return;
        LocalStore store = SecApp.get().store();
        adapter.refresh(store);
        boolean bare = adapter.getItemCount() == 0;
        if (empty != null) empty.setVisibility(bare ? View.VISIBLE : View.GONE);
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

    @Override public void onFeedUpdated() { reload(); }
    @Override public void onInboxUpdated() { reload(); }
    @Override public void onStatus(String label, String kind) {}
    @Override public void onRelaysChanged() {}
    @Override public void onProfileUpdated() { reload(); }

    interface Open { void open(String categoryId); }
    interface Delete { void delete(String categoryId); }
    interface InviteAction { void act(String channelId); }

    static final class Row {
        static final int INVITE = 0;
        static final int CHANNEL = 1;
        final int type;
        final LocalStore.ChanInvite invite;
        final Channels.Def channel;

        Row(LocalStore.ChanInvite invite) {
            this.type = INVITE;
            this.invite = invite;
            this.channel = null;
        }

        Row(Channels.Def channel) {
            this.type = CHANNEL;
            this.invite = null;
            this.channel = channel;
        }
    }

    static class ChannelAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final Open open;
        private final Delete delete;
        private final InviteAction accept;
        private final InviteAction decline;
        private final List<Row> rows = new ArrayList<>();

        ChannelAdapter(Open open, Delete delete, InviteAction accept, InviteAction decline) {
            this.open = open;
            this.delete = delete;
            this.accept = accept;
            this.decline = decline;
        }

        void refresh(LocalStore store) {
            rows.clear();
            for (LocalStore.ChanInvite inv : store.pendingInvites()) {
                if (inv != null && inv.id != null) rows.add(new Row(inv));
            }
            rows.addAll(toChannelRows(Channels.all(store)));
            notifyDataSetChanged();
        }

        private static List<Row> toChannelRows(List<Channels.Def> defs) {
            List<Row> out = new ArrayList<>();
            for (Channels.Def d : defs) out.add(new Row(d));
            return out;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).type;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            if (viewType == Row.INVITE) {
                return new InviteVH(inf.inflate(R.layout.item_channel_invite, parent, false));
            }
            return new ChannelVH(inf.inflate(R.layout.item_channel, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Row row = rows.get(position);
            if (holder instanceof InviteVH) {
                InviteVH h = (InviteVH) holder;
                LocalStore.ChanInvite inv = row.invite;
                h.title.setText(inv.title == null || inv.title.isEmpty() ? inv.id : inv.title);
                String from = ProfileUi.nameFor(inv.fromPub, inv.fromPub);
                h.from.setText(h.itemView.getContext().getString(R.string.channel_invite_from, from));
                h.accept.setOnClickListener(v -> accept.act(inv.id));
                h.decline.setOnClickListener(v -> decline.act(inv.id));
                return;
            }
            ChannelVH h = (ChannelVH) holder;
            Channels.Def d = row.channel;
            h.name.setText(d.title(h.itemView.getContext()));
            h.icon.setImageResource(d.iconRes);
            NostrEvent latest = SecApp.get().store().latestInCategory(d.id);
            if (latest == null) {
                h.preview.setText(d.description(h.itemView.getContext()));
                h.when.setText("");
                h.dot.setVisibility(View.GONE);
                h.when.setTextColor(h.itemView.getContext().getColor(R.color.muted));
                h.preview.setTextColor(h.itemView.getContext().getColor(R.color.muted));
                h.name.setTypeface(null, android.graphics.Typeface.NORMAL);
            } else {
                String who = ProfileUi.nameFor(latest.pubkey, latest.pubkey);
                String body = latest.content == null ? "" : latest.content.replace('\n', ' ');
                h.preview.setText(who + ": " + body);
                h.when.setText(TimeFmt.list(latest.createdAt * 1000L));
                Identity me = SecApp.get().nostr().identity();
                boolean mine = me != null && latest.pubkey != null
                        && latest.pubkey.equalsIgnoreCase(me.pubHex);
                boolean unread = !mine && SecApp.get().store().channelHasUnread(d.id);
                h.dot.setVisibility(unread ? View.VISIBLE : View.GONE);
                h.when.setTextColor(h.itemView.getContext().getColor(
                        unread ? R.color.accent : R.color.muted));
                h.preview.setTextColor(h.itemView.getContext().getColor(
                        unread ? R.color.ink : R.color.muted));
                h.name.setTypeface(null, unread
                        ? android.graphics.Typeface.BOLD
                        : android.graphics.Typeface.NORMAL);
            }
            h.itemView.setOnClickListener(v -> open.open(d.id));
            h.itemView.setOnLongClickListener(v -> {
                delete.delete(d.id);
                return true;
            });
        }

        @Override public int getItemCount() { return rows.size(); }

        static class InviteVH extends RecyclerView.ViewHolder {
            TextView title, from, accept, decline;

            InviteVH(View v) {
                super(v);
                title = v.findViewById(R.id.inviteTitle);
                from = v.findViewById(R.id.inviteFrom);
                accept = v.findViewById(R.id.btnAcceptInvite);
                decline = v.findViewById(R.id.btnDeclineInvite);
            }
        }

        static class ChannelVH extends RecyclerView.ViewHolder {
            TextView name, preview, when;
            ImageView icon;
            View dot;

            ChannelVH(View v) {
                super(v);
                name = v.findViewById(R.id.channelName);
                preview = v.findViewById(R.id.channelPreview);
                when = v.findViewById(R.id.channelWhen);
                icon = v.findViewById(R.id.channelIcon);
                dot = v.findViewById(R.id.channelUnreadDot);
            }
        }
    }
}
