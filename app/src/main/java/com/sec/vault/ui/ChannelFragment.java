package com.sec.vault.ui;

import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.imageview.ShapeableImageView;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.Channels;
import com.sec.vault.nostr.NostrEvent;
import com.sec.vault.nostr.NostrService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ChannelFragment extends Fragment implements NostrService.UiListener {
    private static final String ARG = "category";
    private String categoryId;
    private final List<NostrEvent> data = new ArrayList<>();
    private PostAdapter adapter;
    private RecyclerView list;
    private View empty;
    private TextView subtitle;

    public static ChannelFragment newInstance(String categoryId) {
        ChannelFragment f = new ChannelFragment();
        Bundle b = new Bundle();
        b.putString(ARG, categoryId);
        f.setArguments(b);
        return f;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        categoryId = requireArguments().getString(ARG, Channels.DEFAULT_ID);
        Channels.Def def = Channels.byId(categoryId, SecApp.get().store());
        View v = inflater.inflate(R.layout.fragment_thread, container, false);

        TextView title = v.findViewById(R.id.threadTitle);
        subtitle = v.findViewById(R.id.threadSubtitle);
        ShapeableImageView avatar = v.findViewById(R.id.threadAvatar);
        String channelTitle = def.title(requireContext());
        title.setText(channelTitle);
        refreshSubtitle();
        avatar.setStrokeWidth(0f);
        avatar.setImageResource(def.iconRes);
        avatar.setBackgroundResource(R.drawable.bg_channel_icon);
        avatar.setContentPadding(14, 14, 14, 14);
        avatar.setScaleType(ImageView.ScaleType.CENTER_INSIDE);

        empty = v.findViewById(R.id.chatEmpty);
        ((TextView) v.findViewById(R.id.chatEmptyTitle)).setText(R.string.no_channel_posts);
        ((TextView) v.findViewById(R.id.chatEmptyHint)).setText(R.string.no_channel_posts_hint);
        ImageView emptyIcon = v.findViewById(R.id.chatEmptyIcon);
        if (emptyIcon != null) emptyIcon.setImageResource(def.iconRes);

        ImageButton more = v.findViewById(R.id.btnThreadMore);
        more.setVisibility(View.VISIBLE);
        more.setOnClickListener(view -> showChannelMenu());

        View mic = v.findViewById(R.id.btnMic);
        if (mic != null) mic.setVisibility(View.GONE);

        list = v.findViewById(R.id.bubbleList);
        adapter = new PostAdapter(data, pubkey -> {
            if (getParentFragmentManager().findFragmentByTag("peer_sheet") != null) return;
            PeerSheetFragment.newInstance(pubkey).show(getParentFragmentManager(), "peer_sheet");
        });
        LinearLayoutManager lm = new LinearLayoutManager(requireContext());
        lm.setStackFromEnd(true);
        list.setLayoutManager(lm);
        list.setAdapter(adapter);

        EditText input = v.findViewById(R.id.threadInput);
        input.setHint(getString(R.string.channel_hint, channelTitle.toLowerCase()));
        ImageButton send = v.findViewById(R.id.btnSend);

        v.findViewById(R.id.btnBack).setOnClickListener(view -> {
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment && ((ShellFragment) parent).goBack()) return;
            requireActivity().getOnBackPressedDispatcher().onBackPressed();
        });

        Runnable doSend = () -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) return;
            try {
                ((MainActivity) requireActivity()).nostr().publishChannelPost(text, categoryId);
                input.setText("");
                reload();
            } catch (Exception e) {
                Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        };
        ChatComposer.bind(v, input, send, doSend);
        reload();
        return v;
    }

    private void refreshSubtitle() {
        if (subtitle == null) return;
        Channels.Def def = Channels.byId(categoryId, SecApp.get().store());
        subtitle.setText(def.description(requireContext()));
    }

    private void showChannelMenu() {
        String[] items = new String[]{
                getString(R.string.channel_menu_invite),
                getString(R.string.channel_menu_leave)
        };
        new AlertDialog.Builder(requireContext())
                .setItems(items, (d, which) -> {
                    if (which == 0) pickContactToInvite();
                    else confirmDeleteLocal();
                })
                .show();
    }

    private void pickContactToInvite() {
        List<LocalStore.Contact> contacts = SecApp.get().store().contacts();
        List<LocalStore.Contact> candidates = new ArrayList<>();
        List<String> members = SecApp.get().store().channelMembers(categoryId);
        Identity me = SecApp.get().nostr().identity();
        for (LocalStore.Contact c : contacts) {
            if (c == null || c.pubkey == null || c.pubkey.length() != 64) continue;
            if (me != null && c.pubkey.equalsIgnoreCase(me.pubHex)) continue;
            boolean already = false;
            for (String m : members) {
                if (c.pubkey.equalsIgnoreCase(m)) {
                    already = true;
                    break;
                }
            }
            if (!already) candidates.add(c);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(requireContext(), R.string.channel_invite_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            LocalStore.Contact c = candidates.get(i);
            labels[i] = ProfileUi.nameFor(c.pubkey, c.pubkey);
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.channel_invite_title)
                .setItems(labels, (d, which) -> {
                    try {
                        ((MainActivity) requireActivity()).nostr()
                                .inviteToChannel(categoryId, candidates.get(which).pubkey);
                        Toast.makeText(requireContext(), R.string.channel_invite_sent, Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDeleteLocal() {
        Channels.Def def = Channels.byId(categoryId, SecApp.get().store());
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.channel_delete_title)
                .setMessage(getString(R.string.channel_delete_msg)
                        + "\n\n« " + def.title(requireContext()) + " »")
                .setPositiveButton(R.string.channel_delete, (d, w) -> {
                    int n = ((MainActivity) requireActivity()).nostr().deleteChannelLocal(categoryId);
                    Toast.makeText(requireContext(),
                            getString(R.string.channel_deleted, n), Toast.LENGTH_SHORT).show();
                    Fragment parent = getParentFragment();
                    if (parent instanceof ShellFragment && ((ShellFragment) parent).goBack()) return;
                    requireActivity().getOnBackPressedDispatcher().onBackPressed();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void reload() {
        data.clear();
        data.addAll(SecApp.get().store().feed(categoryId));
        Collections.reverse(data);
        adapter.notifyDataSetChanged();
        empty.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
        if (!data.isEmpty()) list.scrollToPosition(data.size() - 1);
        SecApp.get().store().markChannelRead(categoryId);
        refreshSubtitle();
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
    @Override public void onInboxUpdated() {}
    @Override public void onStatus(String label, String kind) {}
    @Override public void onRelaysChanged() {}
    @Override public void onProfileUpdated() { reload(); }

    interface PeerTap { void onPeer(String pubkey); }

    static class PostAdapter extends RecyclerView.Adapter<PostAdapter.VH> {
        private final List<NostrEvent> data;
        private final PeerTap peerTap;

        PostAdapter(List<NostrEvent> data, PeerTap peerTap) {
            this.data = data;
            this.peerTap = peerTap;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_bubble, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            NostrEvent e = data.get(position);
            long ts = e.createdAt * 1000L;
            boolean showDay = position == 0
                    || !TimeFmt.sameDay(data.get(position - 1).createdAt * 1000L, ts);
            h.dayChip.setVisibility(showDay ? View.VISIBLE : View.GONE);
            if (showDay) h.dayChip.setText(TimeFmt.dayLabel(ts));

            Identity me = SecApp.get().nostr().identity();
            boolean mine = me != null && e.pubkey != null && e.pubkey.equalsIgnoreCase(me.pubHex);

            h.row.setGravity(mine ? Gravity.END : Gravity.START);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) h.cluster.getLayoutParams();
            lp.gravity = mine ? Gravity.END : Gravity.START;
            h.cluster.setLayoutParams(lp);

            h.avatar.setVisibility(mine ? View.GONE : View.VISIBLE);
            h.author.setVisibility(mine ? View.GONE : View.VISIBLE);
            if (!mine) {
                h.avatar.setImageBitmap(ProfileUi.avatarFor(e.pubkey, 72));
                h.author.setText(ProfileUi.nameFor(e.pubkey, e.pubkey));
                View.OnClickListener open = v -> peerTap.onPeer(e.pubkey);
                h.avatar.setOnClickListener(open);
                h.author.setOnClickListener(open);
            } else {
                h.avatar.setOnClickListener(null);
                h.author.setOnClickListener(null);
            }

            h.body.setBackgroundResource(mine ? R.drawable.bg_bubble_out : R.drawable.bg_bubble_in);
            BubbleUi.bind(h.text, h.linkEmbed, h.embedImage, h.embedCard,
                    h.embedHost, h.embedPath, e.content);
            h.time.setText(TimeFmt.clock(ts));
            h.time.setGravity(mine ? Gravity.END : Gravity.START);
        }

        @Override public int getItemCount() { return data.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView dayChip, author, text, time, embedHost, embedPath;
            ShapeableImageView avatar;
            ImageView embedImage;
            View body, linkEmbed, embedCard;
            LinearLayout row, cluster;

            VH(View v) {
                super(v);
                dayChip = v.findViewById(R.id.dayChip);
                author = v.findViewById(R.id.bubbleAuthor);
                text = v.findViewById(R.id.bubbleText);
                time = v.findViewById(R.id.bubbleTime);
                avatar = v.findViewById(R.id.bubbleAvatar);
                body = v.findViewById(R.id.bubbleBody);
                linkEmbed = v.findViewById(R.id.linkEmbed);
                embedImage = v.findViewById(R.id.embedImage);
                embedCard = v.findViewById(R.id.embedCard);
                embedHost = v.findViewById(R.id.embedHost);
                embedPath = v.findViewById(R.id.embedPath);
                row = v.findViewById(R.id.bubbleRow);
                cluster = v.findViewById(R.id.bubbleCluster);
            }
        }
    }
}
