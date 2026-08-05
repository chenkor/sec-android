package com.sec.vault.ui;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.sec.vault.R;
import com.sec.vault.net.BtDebugLog;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class DebugFragment extends Fragment implements BtDebugLog.Listener {
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private final StringBuilder logBuf = new StringBuilder();

    private LinearLayout chips;
    private TextView meta;
    private TextView peers;
    private TextView connecting;
    private TextView servers;
    private TextView logView;
    private TextView logCount;
    private ScrollView logScroll;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_debug, container, false);
        chips = v.findViewById(R.id.debugChips);
        meta = v.findViewById(R.id.debugMeta);
        peers = v.findViewById(R.id.debugPeers);
        connecting = v.findViewById(R.id.debugConnecting);
        servers = v.findViewById(R.id.debugServers);
        logView = v.findViewById(R.id.debugLog);
        logCount = v.findViewById(R.id.debugLogCount);
        logScroll = v.findViewById(R.id.debugLogScroll);
        v.findViewById(R.id.debugClear).setOnClickListener(view -> BtDebugLog.get().clear());
        return v;
    }

    @Override
    public void onResume() {
        super.onResume();
        BtDebugLog dbg = BtDebugLog.get();
        dbg.addListener(this);
        rebuildLog(dbg.snapshotLog());
        renderState(dbg.snapshotState());
    }

    @Override
    public void onPause() {
        BtDebugLog.get().removeListener(this);
        super.onPause();
    }

    @Override
    public void onDebug(BtDebugLog.Entry entry) {
        if (!isAdded()) return;
        if ("clear".equals(entry.phase) && "info".equals(entry.kind)) {
            rebuildLog(BtDebugLog.get().snapshotLog());
            return;
        }
        appendEntry(entry);
        logCount.setText(String.valueOf(BtDebugLog.get().snapshotLog().size()));
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onState(BtDebugLog.State state) {
        if (!isAdded()) return;
        renderState(state);
    }

    private void rebuildLog(List<BtDebugLog.Entry> entries) {
        logBuf.setLength(0);
        for (BtDebugLog.Entry e : entries) {
            logBuf.append(formatEntry(e)).append('\n');
        }
        if (logBuf.length() == 0) {
            logView.setText(R.string.debug_log_empty);
        } else {
            logView.setText(logBuf.toString());
        }
        logCount.setText(String.valueOf(entries.size()));
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void appendEntry(BtDebugLog.Entry e) {
        CharSequence cur = logView.getText();
        if (cur != null && cur.toString().equals(getString(R.string.debug_log_empty))) {
            logBuf.setLength(0);
        }
        logBuf.append(formatEntry(e)).append('\n');
        // Keep UI bounded.
        if (logBuf.length() > 48_000) {
            int cut = logBuf.indexOf("\n", logBuf.length() - 40_000);
            if (cut > 0) logBuf.delete(0, cut + 1);
        }
        logView.setText(logBuf.toString());
    }

    private String formatEntry(BtDebugLog.Entry e) {
        String t = timeFmt.format(new Date(e.ts));
        String dev = e.device == null || e.device.isEmpty() ? "" : " [" + e.device + "]";
        return t + ". " + pad(e.kind, 8) + ". " + pad(e.phase, 10) + ". " + e.msg + dev;
    }

    private static String pad(String s, int n) {
        if (s == null) s = "";
        if (s.length() >= n) return s.substring(0, n);
        StringBuilder b = new StringBuilder(s);
        while (b.length() < n) b.append(' ');
        return b.toString();
    }

    private void renderState(BtDebugLog.State s) {
        chips.removeAllViews();
        addChip("mesh " + (s.running ? "on" : "off"), s.running);
        addChip("SDP " + (s.advertising ? "adv" : "off"), s.advertising);
        addChip("scan " + (s.discovering ? "live" : "idle"), s.discovering);
        addChip("peers " + s.peers.size(), !s.peers.isEmpty());
        addChip("connecting " + s.connecting.size(), !s.connecting.isEmpty());
        int serversWithService = 0;
        for (BtDebugLog.DeviceInfo d : s.servers) if (d.hasService) serversWithService++;
        addChip("servers " + serversWithService, serversWithService > 0);
        addChip(s.phase, "linked".equals(s.phase));

        meta.setText("UUID a7c3e901-… · service DataLink · phase " + s.phase);

        if (s.peers.isEmpty()) {
            peers.setText(R.string.debug_none);
            peers.setTextColor(ContextCompat.getColor(requireContext(), R.color.muted));
        } else {
            StringBuilder b = new StringBuilder();
            for (BtDebugLog.PeerInfo p : s.peers) {
                b.append("• ").append(p.name).append('\n').append(". ").append(p.id).append('\n');
            }
            peers.setText(b.toString().trim());
            peers.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent));
        }

        if (s.connecting.isEmpty()) {
            connecting.setText(R.string.debug_none_connecting);
            connecting.setTextColor(ContextCompat.getColor(requireContext(), R.color.muted));
        } else {
            StringBuilder b = new StringBuilder();
            for (BtDebugLog.DeviceInfo d : s.connecting) {
                b.append("• ").append(d.name.isEmpty() ? d.id : d.name).append('\n');
            }
            connecting.setText(b.toString().trim());
            connecting.setTextColor(Color.parseColor("#D2B15A"));
        }

        if (s.servers.isEmpty()) {
            servers.setText(R.string.debug_none_servers);
            servers.setTextColor(ContextCompat.getColor(requireContext(), R.color.muted));
        } else {
            StringBuilder b = new StringBuilder();
            int n = 0;
            for (BtDebugLog.DeviceInfo d : s.servers) {
                if (n++ >= 20) break;
                String tags = (d.hasService ? "DataLink" : "seen")
                        + (d.paired ? " · paired" : "");
                b.append("• ").append(d.name.isEmpty() ? "unnamed" : d.name)
                       .append(". (").append(tags).append(")\n. ").append(d.id).append('\n');
            }
            servers.setText(b.toString().trim());
            servers.setTextColor(ContextCompat.getColor(requireContext(), R.color.ink));
        }

        View parent = (View) chips.getParent();
        if (parent instanceof HorizontalScrollView) {
            parent.post(() -> ((HorizontalScrollView) parent).scrollTo(0, 0));
        }
    }

    private void addChip(String label, boolean on) {
        TextView chip = new TextView(requireContext());
        chip.setText(label);
        chip.setTextSize(11f);
        chip.setTypeface(Typeface.MONOSPACE);
        chip.setPadding(dp(10), dp(5), dp(10), dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        chip.setLayoutParams(lp);
        if (on) {
            chip.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent));
            chip.setBackgroundResource(R.drawable.bg_chip_on);
        } else {
            chip.setTextColor(ContextCompat.getColor(requireContext(), R.color.muted));
            chip.setBackgroundResource(R.drawable.bg_chip);
        }
        chips.addView(chip);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
