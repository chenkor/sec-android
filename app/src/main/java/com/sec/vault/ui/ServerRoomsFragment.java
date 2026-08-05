package com.sec.vault.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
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

/** Discord-style text-channel list inside a server. */
public class ServerRoomsFragment extends Fragment implements NostrService.UiListener {
    private static final String ARG = "server";
    private static final String TAG_CREATE = "create_room";
    private static final String TAG_LEAVE = "leave_server";
    private static final String TAG_DELETE = "delete_server";

    private String serverId;
    private RoomAdapter adapter;
    private View empty;
    private FloatingActionButton fab;
    private TextView title;
    private TextView subtitle;

    public static ServerRoomsFragment newInstance(String serverId) {
        ServerRoomsFragment f = new ServerRoomsFragment();
        Bundle b = new Bundle();
        b.putString(ARG, serverId);
        f.setArguments(b);
        return f;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        serverId = requireArguments().getString(ARG, "");
        View v = inflater.inflate(R.layout.fragment_server_rooms, container, false);

        title = v.findViewById(R.id.serverTitle);
        subtitle = v.findViewById(R.id.serverSubtitle);
        empty = v.findViewById(R.id.roomsEmpty);
        fab = v.findViewById(R.id.btnCreateRoom);

        Channels.Def def = Channels.byId(serverId, SecApp.get().store());
        title.setText(def.title(requireContext()));
        subtitle.setText(R.string.rooms_section);

        v.findViewById(R.id.btnBack).setOnClickListener(view -> {
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment && ((ShellFragment) parent).goBack()) return;
            requireActivity().getOnBackPressedDispatcher().onBackPressed();
        });

        ImageButton more = v.findViewById(R.id.btnServerMore);
        more.setOnClickListener(view -> showServerMenu());

        RecyclerView list = v.findViewById(R.id.roomList);
        adapter = new RoomAdapter(serverId, roomId -> {
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showChannel(serverId, roomId);
            }
        });
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setAdapter(adapter);

        fab.setOnClickListener(view -> {
            Motion.press(fab);
            askCreateRoom();
        });

        getChildFragmentManager().setFragmentResultListener(FormSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    if (!TAG_CREATE.equals(result.getString(FormSheetFragment.RESULT_TAG))) return;
                    if (!FormSheetFragment.ACTION_PRIMARY.equals(
                            result.getString(FormSheetFragment.RESULT_ACTION))) return;
                    createRoom(result.getString(FormSheetFragment.RESULT_VALUE, ""));
                });
        getChildFragmentManager().setFragmentResultListener(ConfirmSheetFragment.REQUEST_KEY, this,
                (requestKey, result) -> {
                    String tag = result.getString(ConfirmSheetFragment.RESULT_TAG);
                    if (!result.getBoolean(ConfirmSheetFragment.RESULT_CONFIRMED)) return;
                    try {
                        int n;
                        if (TAG_DELETE.equals(tag)) {
                            n = ((MainActivity) requireActivity()).nostr().deleteServer(serverId);
                            Toast.makeText(requireContext(),
                                    getString(R.string.channel_deleted, n), Toast.LENGTH_SHORT).show();
                        } else if (TAG_LEAVE.equals(tag)) {
                            n = ((MainActivity) requireActivity()).nostr().leaveChannel(serverId);
                            Toast.makeText(requireContext(),
                                    getString(R.string.channel_left, n), Toast.LENGTH_SHORT).show();
                        } else {
                            return;
                        }
                    } catch (Exception e) {
                        Toast.makeText(requireContext(),
                                e.getMessage() == null
                                        ? getString(R.string.channel_owner_cannot_leave)
                                        : e.getMessage(),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Fragment parent = getParentFragment();
                    if (parent instanceof ShellFragment && ((ShellFragment) parent).goBack()) return;
                    requireActivity().getOnBackPressedDispatcher().onBackPressed();
                });

        reload();
        return v;
    }

    private void askCreateRoom() {
        Identity me = SecApp.get().nostr().identity();
        if (me == null || !SecApp.get().store().canModChannel(serverId, me.pubHex)) {
            Toast.makeText(requireContext(), R.string.room_create_denied, Toast.LENGTH_SHORT).show();
            return;
        }
        FormSheetFragment.newInstance(
                TAG_CREATE,
                getString(R.string.room_create),
                getString(R.string.room_create_desc),
                getString(R.string.room_create_hint),
                null,
                getString(R.string.room_create_action),
                null,
                null
        ).show(getChildFragmentManager(), "create_room");
    }

    private void createRoom(String name) {
        try {
            LocalStore.Room room = ((MainActivity) requireActivity()).nostr()
                    .createRoom(serverId, name);
            Toast.makeText(requireContext(), R.string.room_created, Toast.LENGTH_SHORT).show();
            reload();
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment) {
                ((ShellFragment) parent).showChannel(serverId, room.id);
            }
        } catch (Exception e) {
            Toast.makeText(requireContext(),
                    e.getMessage() == null ? getString(R.string.room_create_denied) : e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void showServerMenu() {
        Identity me = SecApp.get().nostr().identity();
        boolean owner = me != null
                && SecApp.get().store().isChannelStaff(serverId, me.pubHex);
        ArrayList<String> items = new ArrayList<>();
        items.add(getString(R.string.channel_menu_invite));
        if (owner) {
            items.add(getString(R.string.channel_menu_transfer));
            items.add(getString(R.string.channel_menu_delete));
        } else {
            items.add(getString(R.string.channel_menu_leave));
        }
        String[] labels = items.toArray(new String[0]);
        new AlertDialog.Builder(requireContext())
                .setItems(labels, (d, which) -> {
                    String chosen = labels[which];
                    if (chosen.equals(getString(R.string.channel_menu_invite))) {
                        pickContactToInvite();
                    } else if (chosen.equals(getString(R.string.channel_menu_transfer))) {
                        pickMemberToTransfer();
                    } else if (chosen.equals(getString(R.string.channel_menu_delete))) {
                        confirmDelete();
                    } else {
                        confirmLeave();
                    }
                })
                .show();
    }

    private void pickMemberToTransfer() {
        Identity me = SecApp.get().nostr().identity();
        List<String> members = SecApp.get().store().channelMembers(serverId);
        List<String> candidates = new ArrayList<>();
        for (String m : members) {
            if (m == null || m.length() != 64) continue;
            if (me != null && m.equalsIgnoreCase(me.pubHex)) continue;
            candidates.add(m);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(requireContext(), R.string.channel_transfer_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            labels[i] = ProfileUi.nameFor(candidates.get(i), candidates.get(i));
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.channel_transfer_title)
                .setItems(labels, (d, which) -> {
                    String peer = candidates.get(which);
                    String name = ProfileUi.nameFor(peer, peer);
                    new AlertDialog.Builder(requireContext())
                            .setTitle(R.string.channel_transfer_title)
                            .setMessage(getString(R.string.channel_transfer_confirm, name))
                            .setPositiveButton(android.R.string.ok, (d2, w2) -> {
                                try {
                                    ((MainActivity) requireActivity()).nostr()
                                            .transferOwnership(serverId, peer);
                                    Toast.makeText(requireContext(), R.string.channel_transfer_done,
                                            Toast.LENGTH_SHORT).show();
                                } catch (Exception e) {
                                    Toast.makeText(requireContext(), e.getMessage(),
                                            Toast.LENGTH_SHORT).show();
                                }
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickContactToInvite() {
        List<LocalStore.Contact> contacts = SecApp.get().store().contacts();
        List<LocalStore.Contact> candidates = new ArrayList<>();
        List<String> members = SecApp.get().store().channelMembers(serverId);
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
                                .inviteToChannel(serverId, candidates.get(which).pubkey);
                        Toast.makeText(requireContext(), R.string.channel_invite_sent,
                                Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmLeave() {
        Identity me = SecApp.get().nostr().identity();
        if (me != null && SecApp.get().store().isChannelStaff(serverId, me.pubHex)) {
            Toast.makeText(requireContext(), R.string.channel_owner_cannot_leave, Toast.LENGTH_LONG).show();
            return;
        }
        Channels.Def def = Channels.byId(serverId, SecApp.get().store());
        ConfirmSheetFragment.newInstance(
                TAG_LEAVE,
                getString(R.string.channel_leave_title),
                getString(R.string.channel_leave_msg) + "\n\n« " + def.title(requireContext()) + " »",
                getString(R.string.channel_leave),
                true
        ).show(getChildFragmentManager(), "leave_server");
    }

    private void confirmDelete() {
        Identity me = SecApp.get().nostr().identity();
        if (me == null || !SecApp.get().store().isChannelStaff(serverId, me.pubHex)) {
            Toast.makeText(requireContext(), R.string.channel_owner_cannot_leave, Toast.LENGTH_SHORT).show();
            return;
        }
        Channels.Def def = Channels.byId(serverId, SecApp.get().store());
        ConfirmSheetFragment.newInstance(
                TAG_DELETE,
                getString(R.string.channel_delete_title),
                getString(R.string.channel_delete_msg) + "\n\n« " + def.title(requireContext()) + " »",
                getString(R.string.channel_delete),
                true
        ).show(getChildFragmentManager(), "delete_server");
    }

    private void reload() {
        if (adapter == null) return;
        LocalStore store = SecApp.get().store();
        if (store.channel(serverId) == null) {
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment && ((ShellFragment) parent).goBack()) return;
            return;
        }
        Channels.Def def = Channels.byId(serverId, store);
        if (title != null) title.setText(def.title(requireContext()));
        if (subtitle != null) subtitle.setText(def.description(requireContext()));

        Identity me = SecApp.get().nostr().identity();
        boolean canCreate = me != null && store.canModChannel(serverId, me.pubHex);
        if (fab != null) fab.setVisibility(canCreate ? View.VISIBLE : View.GONE);

        adapter.refresh(store);
        if (empty != null) {
            empty.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
        }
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

    interface OpenRoom { void open(String roomId); }

    static class RoomAdapter extends RecyclerView.Adapter<RoomAdapter.VH> {
        private final String serverId;
        private final OpenRoom open;
        private final List<LocalStore.Room> rooms = new ArrayList<>();

        RoomAdapter(String serverId, OpenRoom open) {
            this.serverId = serverId;
            this.open = open;
        }

        void refresh(LocalStore store) {
            rooms.clear();
            rooms.addAll(store.channelRooms(serverId));
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_room, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            LocalStore.Room room = rooms.get(position);
            String label = room.title == null || room.title.isEmpty() ? room.id : room.title;
            h.name.setText(label);
            NostrEvent latest = SecApp.get().store().latestInRoom(serverId, room.id);
            if (latest == null) {
                h.preview.setText(R.string.room_no_messages);
                h.when.setText("");
            } else {
                String who = ProfileUi.nameFor(latest.pubkey, latest.pubkey);
                String body = latest.content == null ? "" : latest.content.replace('\n', ' ');
                h.preview.setText(who + ": " + body);
                h.when.setText(TimeFmt.list(latest.createdAt * 1000L));
            }
            h.itemView.setOnClickListener(v -> open.open(room.id));
        }

        @Override public int getItemCount() { return rooms.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView name, preview, when;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.roomName);
                preview = v.findViewById(R.id.roomPreview);
                when = v.findViewById(R.id.roomWhen);
            }
        }
    }
}
