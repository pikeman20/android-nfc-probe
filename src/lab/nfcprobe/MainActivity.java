package lab.nfcprobe;

import android.app.Activity;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.MifareClassic;
import android.nfc.tech.NfcA;
import android.nfc.tech.TagTechnology;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

public final class MainActivity extends Activity {
    private static final String TAG = "NFCProbe";
    private static final int METADATA = 0, CONNECT_NFCA = 1, CONNECT_MFC = 2;

    private NfcAdapter adapter;
    private TextView output;
    private ScrollView scroll;
    private CheckBox allTech, skipNdef;
    private Spinner mode;
    private boolean resumed;
    private volatile ReaderSession activeSession;

    private static final class ReaderSession {
        final int mode;
        final long startMs = SystemClock.elapsedRealtime();
        final AtomicInteger callbacks = new AtomicInteger();
        ReaderSession(int mode) { this.mode = mode; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        adapter = NfcAdapter.getDefaultAdapter(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24, 48, 24, 24);
        TextView title = new TextView(this);
        title.setText("NFC Reader Probe V3 — read-only");
        title.setTextSize(20);
        layout.addView(title);
        allTech = new CheckBox(this);
        allTech.setText("Poll all standard tag technologies (A/B/F/V)");
        layout.addView(allTech);
        skipNdef = new CheckBox(this);
        skipNdef.setText("Skip NDEF check");
        skipNdef.setChecked(true);
        layout.addView(skipNdef);
        mode = new Spinner(this);
        ArrayAdapter<String> choices = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item,
            new String[] {"Metadata only", "NfcA connect only", "MifareClassic connect only"});
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mode.setAdapter(choices);
        mode.setSelection(METADATA);
        layout.addView(mode);
        Button restart = new Button(this);
        restart.setText("Apply / restart reader");
        restart.setOnClickListener(v -> startReader());
        layout.addView(restart);
        Button clear = new Button(this);
        clear.setText("Clear display");
        clear.setOnClickListener(v -> output.setText(""));
        layout.addView(clear);
        scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextIsSelectable(true);
        scroll.addView(output);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(layout);
        report("NFC Reader Probe V3");
        report("Adapter present: " + (adapter != null));
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        report("Activity resumed");
        startReader();
    }

    @Override protected void onPause() {
        resumed = false;
        stopReader();
        report("Activity paused");
        super.onPause();
    }

    private void startReader() {
        if (!resumed) return;
        stopReader();
        if (adapter == null) { report("No NFC adapter"); return; }
        report("Adapter enabled: " + adapter.isEnabled());
        if (!adapter.isEnabled()) { report("Turn on NFC in Settings"); return; }
        int flags = NfcAdapter.FLAG_READER_NFC_A;
        if (allTech.isChecked()) {
            flags |= NfcAdapter.FLAG_READER_NFC_B | NfcAdapter.FLAG_READER_NFC_F
                  | NfcAdapter.FLAG_READER_NFC_V;
        }
        if (skipNdef.isChecked()) flags |= NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK;
        ReaderSession session = new ReaderSession(mode.getSelectedItemPosition());
        activeSession = session;
        try {
            adapter.enableReaderMode(this, tag -> handleTag(session, tag), flags, null);
            report("Reader requested; flags=0x" + Integer.toHexString(flags)
                + "; mode=" + mode.getSelectedItem());
            report("Waiting for test tag...");
        } catch (RuntimeException ex) {
            activeSession = null;
            report("Reader error: " + ex.getClass().getSimpleName());
        }
    }

    private void stopReader() {
        ReaderSession prior = activeSession;
        activeSession = null;
        if (prior != null && adapter != null) {
            try { adapter.disableReaderMode(this); }
            catch (RuntimeException ex) { report("Stop error: " + ex.getClass().getSimpleName()); }
        }
    }

    private void handleTag(ReaderSession session, Tag tag) {
        if (activeSession != session) return;
        int n = session.callbacks.incrementAndGet();
        String prefix = "Tag #" + n + ": ";
        emit(session, prefix + Arrays.toString(tag.getTechList())
            + "; elapsed since reader request=" + (SystemClock.elapsedRealtime() - session.startMs) + " ms");
        try {
            NfcA nfca = NfcA.get(tag);
            MifareClassic mfc = MifareClassic.get(tag);
            if (nfca != null) {
                emit(session, prefix + "NfcA ATQA=" + hex(nfca.getAtqa())
                    + "; SAK=" + String.format(Locale.ROOT, "%02X", nfca.getSak() & 0xFF));
            }
            if (mfc != null) {
                emit(session, prefix + "MifareClassic type=" + typeName(mfc.getType())
                    + "; size=" + mfc.getSize() + " bytes; sectors=" + mfc.getSectorCount()
                    + "; blocks=" + mfc.getBlockCount());
            }
            if (session.mode == CONNECT_NFCA) connectionTest(session, prefix, "NfcA", nfca);
            else if (session.mode == CONNECT_MFC) connectionTest(session, prefix, "MifareClassic", mfc);
        } catch (RuntimeException ex) {
            emit(session, prefix + "Metadata error: " + ex.getClass().getSimpleName());
        }
    }

    // Only exercise the public Android transport connection. No tag commands,
    // memory reads, authentication, identifiers, writes or emulation.
    private void connectionTest(ReaderSession session, String prefix, String name, TagTechnology tech) {
        if (activeSession != session) return;
        if (tech == null) {
            emit(session, prefix + name + " unavailable");
            return;
        }
        long start = SystemClock.elapsedRealtime();
        try {
            tech.connect();
            emit(session, prefix + name + " connect returned; isConnected=" + tech.isConnected()
                + "; elapsed=" + (SystemClock.elapsedRealtime() - start) + " ms");
        } catch (IOException | RuntimeException ex) {
            emit(session, prefix + name + " connect failed: " + ex.getClass().getSimpleName()
                + "; elapsed=" + (SystemClock.elapsedRealtime() - start) + " ms");
        } finally {
            try { tech.close(); }
            catch (IOException | RuntimeException ex) {
                emit(session, prefix + name + " close error: " + ex.getClass().getSimpleName());
            }
        }
    }

    private static String typeName(int type) {
        switch (type) {
            case MifareClassic.TYPE_CLASSIC: return "Classic";
            case MifareClassic.TYPE_PLUS: return "Plus";
            case MifareClassic.TYPE_PRO: return "Pro";
            default: return "Unknown (" + type + ")";
        }
    }

    private static String hex(byte[] bytes) {
        if (bytes == null) return "unavailable";
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        }
        return sb.toString();
    }

    private void emit(ReaderSession session, String message) {
        runOnUiThread(() -> { if (activeSession == session) report(message); });
    }

    private void report(String message) {
        Log.i(TAG, message);
        if (output != null) {
            output.append(message + "\n");
            scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
        }
    }
}
