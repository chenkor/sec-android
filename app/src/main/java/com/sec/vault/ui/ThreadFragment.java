package com.sec.vault.ui;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.imageview.ShapeableImageView;
import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.data.LocalStore;
import com.sec.vault.net.VoiceIo;
import com.sec.vault.nostr.NostrService;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ThreadFragment extends Fragment implements NostrService.UiListener {
    private static final String ARG = "peer";
    private static final int REQ_MIC = 8801;

    private String peer;
    private final List<LocalStore.ChatMessage> data = new ArrayList<>();
    private BubbleAdapter adapter;
    private RecyclerView list;
    private View empty;
    private EditText input;
    private ImageButton btnMic;
    private View composerIdle;
    private View composerRecording;
    private View composerBar;
    private TextView recTimer;
    private TextView recLabel;
    private WaveformView recWave;
    private final VoiceIo voice = new VoiceIo();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable stopRecordTimeout;
    private Runnable ampTick;
    private Runnable timerTick;
    private boolean recording;
    private long recordStartedAt;
    private String playingMsgId;
    private int playPosMs;
    private int playDurMs;
    private final Map<String, Integer> durationCache = new HashMap<>();

    public static ThreadFragment newInstance(String peer) {
        ThreadFragment f = new ThreadFragment();
        Bundle b = new Bundle();
        b.putString(ARG, peer);
        f.setArguments(b);
        return f;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        peer = requireArguments().getString(ARG);
        View v = inflater.inflate(R.layout.fragment_thread, container, false);

        String handleSeed = peer;
        for (LocalStore.Contact c : SecApp.get().store().contacts()) {
            if (c.pubkey.equals(peer)) {
                if (c.npub != null) handleSeed = c.npub;
                break;
            }
        }

        TextView title = v.findViewById(R.id.threadTitle);
        TextView subtitle = v.findViewById(R.id.threadSubtitle);
        ShapeableImageView avatar = v.findViewById(R.id.threadAvatar);
        title.setText(ProfileUi.nameFor(peer, handleSeed));
        subtitle.setText(R.string.dm_encrypted);
        avatar.setImageBitmap(ProfileUi.avatarFor(peer, 112));
        avatar.setOnClickListener(view -> {
            if (getParentFragmentManager().findFragmentByTag("peer_sheet") != null) return;
            PeerSheetFragment.newInstance(peer).show(getParentFragmentManager(), "peer_sheet");
        });

        empty = v.findViewById(R.id.chatEmpty);
        ((TextView) v.findViewById(R.id.chatEmptyTitle)).setText(R.string.dm_empty_title);
        ((TextView) v.findViewById(R.id.chatEmptyHint)).setText(R.string.thread_empty_hint);
        ImageView emptyIcon = v.findViewById(R.id.chatEmptyIcon);
        if (emptyIcon != null) emptyIcon.setImageResource(R.drawable.ic_messages);

        list = v.findViewById(R.id.bubbleList);
        adapter = new BubbleAdapter(data, this::toggleVoice, this::durationFor);
        LinearLayoutManager lm = new LinearLayoutManager(requireContext());
        lm.setStackFromEnd(true);
        list.setLayoutManager(lm);
        list.setAdapter(adapter);

        input = v.findViewById(R.id.threadInput);
        ImageButton send = v.findViewById(R.id.btnSend);
        btnMic = v.findViewById(R.id.btnMic);
        composerBar = v.findViewById(R.id.composerBar);
        composerIdle = v.findViewById(R.id.composerIdle);
        composerRecording = v.findViewById(R.id.composerRecording);
        recTimer = v.findViewById(R.id.recTimer);
        recLabel = v.findViewById(R.id.recLabel);
        recWave = v.findViewById(R.id.recWave);

        v.findViewById(R.id.btnBack).setOnClickListener(view -> {
            Fragment parent = getParentFragment();
            if (parent instanceof ShellFragment && ((ShellFragment) parent).goBack()) return;
            requireActivity().getOnBackPressedDispatcher().onBackPressed();
        });
        v.findViewById(R.id.btnRecCancel).setOnClickListener(view -> {
            if (recording) finishRecording(false);
        });
        v.findViewById(R.id.btnRecSend).setOnClickListener(view -> {
            if (recording) finishRecording(true);
        });
        btnMic.setOnClickListener(view -> {
            Motion.press(btnMic);
            startRecording();
        });

        Runnable doSend = () -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) return;
            try {
                ((MainActivity) requireActivity()).nostr().sendDm(peer, text);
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

    private void hideKeyboard() {
        InputMethodManager imm = requireContext().getSystemService(InputMethodManager.class);
        if (imm != null && input != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
    }

    private void setRecordingUi(boolean on) {
        composerIdle.setVisibility(on ? View.GONE : View.VISIBLE);
        composerRecording.setVisibility(on ? View.VISIBLE : View.GONE);
        composerBar.setBackgroundColor(requireContext().getColor(on ? R.color.rec_bg : R.color.bg2));
        if (on) {
            recTimer.setText("0:00");
            recLabel.setAlpha(1f);
            recLabel.animate().cancel();
            pulseRecLabel();
            recWave.setWaveColor(requireContext().getColor(R.color.accent));
            recWave.reset();
        } else {
            recLabel.animate().cancel();
            recLabel.setAlpha(1f);
            recWave.reset();
        }
    }

    private void pulseRecLabel() {
        if (!recording || recLabel == null) return;
        recLabel.animate()
                .alpha(recLabel.getAlpha() > 0.55f ? 0.35f : 1f)
                .setDuration(420)
                .withEndAction(this::pulseRecLabel)
                .start();
    }

    private void startRecording() {
        if (recording) return;
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        try {
            hideKeyboard();
            voice.stopPlayback();
            clearPlaybackState();
            voice.startRecording(requireContext());
            recording = true;
            recordStartedAt = SystemClock.elapsedRealtime();
            setRecordingUi(true);
            startRecTicks();
            if (stopRecordTimeout != null) main.removeCallbacks(stopRecordTimeout);
            stopRecordTimeout = () -> finishRecording(true);
            main.postDelayed(stopRecordTimeout, 12_000);
        } catch (Exception e) {
            recording = false;
            setRecordingUi(false);
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void startRecTicks() {
        stopRecTicks();
        ampTick = new Runnable() {
            @Override
            public void run() {
                if (!recording) return;
                recWave.pushAmplitude(voice.amplitudePercent());
                main.postDelayed(this, 50);
            }
        };
        timerTick = new Runnable() {
            @Override
            public void run() {
                if (!recording) return;
                long ms = SystemClock.elapsedRealtime() - recordStartedAt;
                recTimer.setText(formatMs(ms));
                main.postDelayed(this, 200);
            }
        };
        main.post(ampTick);
        main.post(timerTick);
    }

    private void stopRecTicks() {
        if (ampTick != null) main.removeCallbacks(ampTick);
        if (timerTick != null) main.removeCallbacks(timerTick);
        ampTick = null;
        timerTick = null;
    }

    private void finishRecording(boolean send) {
        if (stopRecordTimeout != null) {
            main.removeCallbacks(stopRecordTimeout);
            stopRecordTimeout = null;
        }
        stopRecTicks();
        boolean was = recording;
        recording = false;
        setRecordingUi(false);
        if (!was) return;
        try {
            if (!send) {
                voice.stopRecordingDiscard();
                return;
            }
            byte[] bytes = voice.stopRecordingBytes();
            if (bytes == null || bytes.length < 200) {
                Toast.makeText(requireContext(), R.string.voice_too_short, Toast.LENGTH_SHORT).show();
                return;
            }
            ((MainActivity) requireActivity()).nostr().sendVoiceDm(peer, bytes);
            if (((MainActivity) requireActivity()).nostr().isBluetoothMode()) {
                Toast.makeText(requireContext(), R.string.voice_bt_hint, Toast.LENGTH_SHORT).show();
            }
            reload();
        } catch (Exception e) {
            voice.stopRecordingDiscard();
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private int durationFor(LocalStore.ChatMessage m) {
        if (m == null || m.audioPath == null) return 0;
        Integer cached = durationCache.get(m.id);
        if (cached != null) return cached;
        int d = VoiceIo.durationMs(new File(m.audioPath));
        if (d > 0) durationCache.put(m.id, d);
        return d;
    }

    private void clearPlaybackState() {
        playingMsgId = null;
        playPosMs = 0;
        playDurMs = 0;
        adapter.setPlayback(null, 0, 0, false);
    }

    private void toggleVoice(LocalStore.ChatMessage m) {
        if (m.audioPath == null) {
            Toast.makeText(requireContext(), "Audio indisponible", Toast.LENGTH_SHORT).show();
            return;
        }
        File f = new File(m.audioPath);
        if (!f.exists()) {
            Toast.makeText(requireContext(), "Fichier audio manquant", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            voice.play(f, new VoiceIo.ProgressListener() {
                @Override
                public void onProgress(int positionMs, int durationMs) {
                    if (!isAdded()) return;
                    playingMsgId = m.id;
                    playPosMs = positionMs;
                    playDurMs = durationMs;
                    if (durationMs > 0) durationCache.put(m.id, durationMs);
                    adapter.setPlayback(playingMsgId, playPosMs, playDurMs, voice.isPlaying());
                }

                @Override
                public void onComplete() {
                    if (!isAdded()) return;
                    int dur = playDurMs;
                    playingMsgId = null;
                    playPosMs = 0;
                    adapter.setPlayback(null, 0, dur, false);
                }
            });
            playingMsgId = m.id;
            adapter.setPlayback(playingMsgId, playPosMs, Math.max(playDurMs, durationFor(m)), voice.isPlaying());
        } catch (Exception e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void reload() {
        data.clear();
        for (LocalStore.ChatMessage m : SecApp.get().store().inbox()) {
            if (peer.equals(m.peer)) data.add(m);
        }
        Collections.sort(data, (a, b) -> Long.compare(a.ts, b.ts));
        adapter.notifyDataSetChanged();
        empty.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
        if (!data.isEmpty()) list.scrollToPosition(data.size() - 1);
        SecApp.get().store().markPeerRead(peer);
        NostrService nostr = ((MainActivity) requireActivity()).nostr();
        nostr.sendReadReceipt(peer);
        nostr.notifyInboxUpdated();
    }

    private static String formatMs(long ms) {
        long total = Math.max(0, ms) / 1000L;
        return String.format(Locale.US, "%d:%02d", total / 60L, total % 60L);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(requireContext(), R.string.hold_mic_hint, Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onResume() {
        super.onResume();
        ((MainActivity) requireActivity()).nostr().addUiListener(this);
        reload();
    }

    @Override public void onPause() {
        super.onPause();
        voice.stopPlayback();
        clearPlaybackState();
        if (recording) finishRecording(false);
        ((MainActivity) requireActivity()).nostr().removeUiListener(this);
    }

    @Override public void onDestroyView() {
        stopRecTicks();
        voice.stopPlayback();
        voice.stopRecordingDiscard();
        composerIdle = null;
        composerRecording = null;
        composerBar = null;
        recTimer = null;
        recLabel = null;
        recWave = null;
        super.onDestroyView();
    }

    @Override public void onFeedUpdated() {}
    @Override public void onInboxUpdated() { reload(); }
    @Override public void onStatus(String label, String kind) {}
    @Override public void onRelaysChanged() {}

    interface PlayVoice { void play(LocalStore.ChatMessage m); }
    interface DurationLookup { int durationMs(LocalStore.ChatMessage m); }

    static class BubbleAdapter extends RecyclerView.Adapter<BubbleAdapter.VH> {
        private final List<LocalStore.ChatMessage> data;
        private final PlayVoice play;
        private final DurationLookup durations;
        private String playingId;
        private int posMs;
        private int durMs;
        private boolean playing;

        BubbleAdapter(List<LocalStore.ChatMessage> data, PlayVoice play, DurationLookup durations) {
            this.data = data;
            this.play = play;
            this.durations = durations;
        }

        void setPlayback(String id, int pos, int dur, boolean isPlaying) {
            String prev = playingId;
            boolean same = id != null && id.equals(prev);
            boolean stateChanged = !same || playing != isPlaying || (prev != null && id == null);
            playingId = id;
            posMs = pos;
            durMs = dur;
            playing = isPlaying;
            if (stateChanged) {
                if (prev != null) {
                    int i = indexOf(prev);
                    if (i >= 0) notifyItemChanged(i, "playback");
                }
                if (id != null && !same) {
                    int i = indexOf(id);
                    if (i >= 0) notifyItemChanged(i, "playback");
                }
            } else if (id != null) {
                int i = indexOf(id);
                if (i >= 0) notifyItemChanged(i, "playback");
            }
        }

        private int indexOf(String id) {
            for (int i = 0; i < data.size(); i++) {
                if (id.equals(data.get(i).id)) return i;
            }
            return -1;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_bubble, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position, @NonNull List<Object> payloads) {
            if (!payloads.isEmpty() && payloads.contains("playback")) {
                bindPlayback(h, data.get(position));
                return;
            }
            super.onBindViewHolder(h, position, payloads);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            LocalStore.ChatMessage m = data.get(position);
            boolean out = "out".equals(m.direction);
            boolean voiceMsg = "voice".equals(m.kind);
            boolean showDay = position == 0 || !TimeFmt.sameDay(data.get(position - 1).ts, m.ts);
            h.dayChip.setVisibility(showDay ? View.VISIBLE : View.GONE);
            if (showDay) h.dayChip.setText(TimeFmt.dayLabel(m.ts));

            h.row.setGravity(out ? Gravity.END : Gravity.START);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) h.cluster.getLayoutParams();
            lp.gravity = out ? Gravity.END : Gravity.START;
            h.cluster.setLayoutParams(lp);

            h.avatar.setVisibility(View.GONE);
            h.author.setVisibility(View.GONE);
            h.body.setBackgroundResource(out ? R.drawable.bg_bubble_out : R.drawable.bg_bubble_in);

            if (voiceMsg) {
                h.text.setVisibility(View.GONE);
                h.voiceRow.setVisibility(View.VISIBLE);
                if (h.linkEmbed != null) h.linkEmbed.setVisibility(View.GONE);
                h.play.setBackgroundResource(out ? R.drawable.bg_voice_play : R.drawable.bg_voice_play_in);
                h.play.setColorFilter(h.itemView.getContext().getColor(out ? R.color.bg : R.color.accent));
                h.voiceLabel.setTextColor(h.itemView.getContext().getColor(
                        out ? R.color.accent : R.color.muted));
                View.OnClickListener tap = v -> play.play(m);
                h.play.setOnClickListener(tap);
                h.voiceRow.setOnClickListener(tap);
                bindPlayback(h, m);
            } else {
                h.text.setVisibility(View.VISIBLE);
                h.voiceRow.setVisibility(View.GONE);
                BubbleUi.bind(h.text, h.linkEmbed, h.embedImage, h.embedCard,
                        h.embedHost, h.embedPath, m.text);
                h.play.setOnClickListener(null);
                h.voiceRow.setOnClickListener(null);
            }

            h.time.setText(TimeFmt.clock(m.ts));

            if (out) {
                h.status.setVisibility(View.VISIBLE);
                boolean read = "read".equals(m.status);
                h.status.setText(read ? ">>" : ">");
                h.status.setTextColor(h.itemView.getContext().getColor(
                        read ? R.color.accent : R.color.muted));
            } else {
                h.status.setVisibility(View.GONE);
            }
        }

        private void bindPlayback(VH h, LocalStore.ChatMessage m) {
            boolean active = m.id != null && m.id.equals(playingId);
            int dur = active && durMs > 0 ? durMs : durations.durationMs(m);
            int pos = active ? posMs : 0;
            boolean isPlaying = active && playing;

            h.play.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
            h.play.setContentDescription(h.itemView.getContext().getString(
                    isPlaying ? R.string.pause_voice : R.string.play_voice));

            int progress = dur > 0 ? (int) Math.min(1000, Math.round(pos * 1000f / dur)) : 0;
            h.progress.setProgress(progress);

            if (active && (isPlaying || pos > 0)) {
                h.duration.setText(formatMs(pos));
                h.voiceLabel.setText(isPlaying ? "PLAY" : "PAUSE");
            } else {
                h.duration.setText(formatMs(dur));
                h.voiceLabel.setText(R.string.voice_sig);
            }
        }

        @Override public int getItemCount() { return data.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView dayChip, author, text, time, status, duration, voiceLabel, embedHost, embedPath;
            ShapeableImageView avatar;
            ImageButton play;
            ProgressBar progress;
            ImageView embedImage;
            View body;
            View voiceRow;
            View linkEmbed;
            View embedCard;
            LinearLayout row, cluster;

            VH(View v) {
                super(v);
                dayChip = v.findViewById(R.id.dayChip);
                author = v.findViewById(R.id.bubbleAuthor);
                text = v.findViewById(R.id.bubbleText);
                time = v.findViewById(R.id.bubbleTime);
                status = v.findViewById(R.id.bubbleStatus);
                avatar = v.findViewById(R.id.bubbleAvatar);
                play = v.findViewById(R.id.bubblePlay);
                progress = v.findViewById(R.id.voiceProgress);
                duration = v.findViewById(R.id.voiceDuration);
                voiceLabel = v.findViewById(R.id.voiceLabel);
                body = v.findViewById(R.id.bubbleBody);
                voiceRow = v.findViewById(R.id.voiceRow);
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
