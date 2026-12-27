package lab.nfcprobe;

import android.app.Activity;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.MifareClassic;
import android.nfc.tech.NfcA;
import android.nfc.tech.Ndef;
import android.nfc.tech.NdefFormatable;
import android.nfc.tech.TagTechnology;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final String TAG = "NFCProbe";
    private static final AtomicInteger NEXT_SESSION_ID = new AtomicInteger();
    private static final int METADATA = 0, CONNECT_NFCA = 1, CONNECT_MFC = 2;

    private NfcAdapter adapter;
    private TextView output;
    private ScrollView scroll;
    private CheckBox allTech, skipNdef;
    private Spinner mode;
    private boolean resumed;
    private volatile ReaderSession activeSession;
    private final Handler handler = new Handler(Looper.getMainLooper());
    // Binder requests may be slow. Serialize start/stop on one worker.
    private final ExecutorService readerWorker = Executors.newSingleThreadExecutor();
    private boolean destroyed;
    private static final long AUTO_DISCOVERY_TIMEOUT_MS = 12000;
    private static final long AUTO_RESTART_DELAY_MS = 1000;
    private static final String[] CASE_NAMES = {
        "NfcA / Skip NDEF ON", "NfcA / Skip NDEF OFF",
        "MifareClassic / Skip NDEF ON", "MifareClassic / Skip NDEF OFF"
    };
    private final String[] autoResults = new String[CASE_NAMES.length];
    private boolean autoRunning;
    private int autoIndex, autoRunId;
    private Button autoButton, restartButton;

    private static final class ReaderSession {
        final int id = NEXT_SESSION_ID.incrementAndGet();
        final int mode;
        final int flags;
        volatile long startMs = SystemClock.elapsedRealtime();
        final AtomicInteger callbacks = new AtomicInteger();
        final int autoCase;
        final AtomicBoolean claimed = new AtomicBoolean();
        ReaderSession(int mode, int autoCase, int flags) { this.mode = mode; this.autoCase = autoCase; this.flags = flags; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        adapter = NfcAdapter.getDefaultAdapter(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24, 48, 24, 24);
        TextView title = new TextView(this);
        title.setText("NFC Reader Probe V4.3 — read-only");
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
            new String[] {"Tag profile (metadata only)", "NfcA connect only", "MifareClassic connect only"});
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mode.setAdapter(choices);
        mode.setSelection(METADATA);
        layout.addView(mode);
        restartButton = new Button(this);
        restartButton.setText("Apply / restart reader");
        restartButton.setOnClickListener(v -> startReader());
        layout.addView(restartButton);
        autoButton = new Button(this);
        autoButton.setText("Run all 4 connection tests");
        autoButton.setOnClickListener(v -> {
            if (autoRunning) cancelAuto();
            else startAuto();
        });
        layout.addView(autoButton);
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
        report("NFC Reader Probe V4.3");
        report("Adapter present: " + (adapter != null));
        report("Android API=" + Build.VERSION.SDK_INT + "; release=" + Build.VERSION.RELEASE);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        report("Activity resumed; reader idle. Tap Apply or Run all 4 tests.");
    }

    @Override protected void onPause() {
        resumed = false;
        if (autoRunning) cancelAuto();
        stopReader();
        report("Activity paused");
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        readerWorker.shutdown();
        super.onDestroy();
    }

    private void startReader() {
        if (!resumed || autoRunning) return;
        stopReader();
        if (adapter == null) { report("No NFC adapter"); return; }
        int flags = NfcAdapter.FLAG_READER_NFC_A;
        if (allTech.isChecked()) {
            flags |= NfcAdapter.FLAG_READER_NFC_B | NfcAdapter.FLAG_READER_NFC_F
                  | NfcAdapter.FLAG_READER_NFC_V;
        }
        if (skipNdef.isChecked()) flags |= NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK;
        openReader(mode.getSelectedItemPosition(), flags, -1);
    }

    private void openReader(int selectedMode, int flags, int autoCase) {
        ReaderSession session = new ReaderSession(selectedMode, autoCase, flags);
        activeSession = session;
        report("session=" + session.id + " Reader request queued; flags=0x" + Integer.toHexString(flags)
            + "; mode=" + modeName(selectedMode));
        readerWorker.execute(() -> {
            if (activeSession != session) return;
            session.startMs = SystemClock.elapsedRealtime();
            try {
                long stateStart = SystemClock.elapsedRealtime();
                boolean enabled = adapter.isEnabled();
                Log.i(TAG, "session=" + session.id + " adapter.isEnabled=" + enabled
                    + "; elapsed=" + (SystemClock.elapsedRealtime() - stateStart) + " ms");
                if (!enabled) {
                    handler.post(() -> readerFailed(session, "NFC disabled"));
                    return;
                }
                if (activeSession != session) return;
                long enableStart = SystemClock.elapsedRealtime();
                Log.i(TAG, "session=" + session.id + " enableReaderMode BEGIN; flags=0x"
                    + Integer.toHexString(flags));
                adapter.enableReaderMode(this, tag -> handleTag(session, tag), flags, null);
                long elapsed = SystemClock.elapsedRealtime() - enableStart;
                Log.i(TAG, "session=" + session.id + " enableReaderMode END; elapsed=" + elapsed + " ms");
                handler.post(() -> readerReady(session, flags, elapsed));
            } catch (RuntimeException ex) {
                long elapsed = SystemClock.elapsedRealtime() - session.startMs;
                Log.w(TAG, "session=" + session.id + " Reader request error after " + elapsed + " ms", ex);
                handler.post(() -> readerFailed(session,
                    ex.getClass().getSimpleName() + " after " + elapsed + " ms"));
            }
        });
    }

    private void readerReady(ReaderSession session, int flags, long elapsed) {
        if (destroyed || activeSession != session) return;
        report("session=" + session.id + " Reader requested; flags=0x" + Integer.toHexString(flags)
            + "; mode=" + modeName(session.mode) + "; enable elapsed=" + elapsed + " ms");
        if (session.callbacks.get() == 0) report("Waiting for test tag...");
        if (session.autoCase >= 0) {
            // Timeout starts after the controller accepts the reader request.
            handler.postDelayed(() -> {
                if (activeSession == session && session.claimed.compareAndSet(false, true)) {
                    completeAuto(session, "NO TAG CALLBACK within " + AUTO_DISCOVERY_TIMEOUT_MS + " ms");
                }
            }, AUTO_DISCOVERY_TIMEOUT_MS);
        }
    }

    private void readerFailed(ReaderSession session, String reason) {
        if (destroyed || activeSession != session) return;
        report("session=" + session.id + " Reader error: " + reason);
        if (session.autoCase >= 0) completeAuto(session, "READER ERROR: " + reason);
        else stopReader();
    }

    private static String modeName(int selectedMode) {
        if (selectedMode == CONNECT_NFCA) return "NfcA connect only";
        if (selectedMode == CONNECT_MFC) return "MifareClassic connect only";
        return "Tag profile (metadata only)";
    }

    private void setAutoControls(boolean running) {
        autoButton.setText(running ? "Cancel automatic tests" : "Run all 4 connection tests");
        restartButton.setEnabled(!running);
        allTech.setEnabled(!running);
        skipNdef.setEnabled(!running);
        mode.setEnabled(!running);
    }

    private void startAuto() {
        if (!resumed || autoRunning) return;
        if (adapter == null) {
            report("Automatic tests require an NFC adapter");
            return;
        }
        stopReader();
        Arrays.fill(autoResults, "NOT RUN");
        autoRunning = true;
        autoIndex = 0;
        int runId = ++autoRunId;
        setAutoControls(true);
        report("AUTO START: hold one test tag steady; re-present if discovery stalls.");
        handler.postDelayed(() -> startAutoCase(runId), AUTO_RESTART_DELAY_MS);
    }

    private void startAutoCase(int runId) {
        if (!autoRunning || !resumed || runId != autoRunId) return;
        if (autoIndex >= CASE_NAMES.length) {
            autoRunning = false;
            setAutoControls(false);
            report("AUTO SUMMARY BEGIN");
            for (int i = 0; i < CASE_NAMES.length; i++) {
                report("AUTO " + (i + 1) + "/4 " + CASE_NAMES[i] + ": " + autoResults[i]);
            }
            report("AUTO SUMMARY END");
            return;
        }
        final int index = autoIndex;
        final boolean skip = index % 2 == 0;
        final int selectedMode = index < 2 ? CONNECT_NFCA : CONNECT_MFC;
        int flags = NfcAdapter.FLAG_READER_NFC_A;
        if (skip) flags |= NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK;
        report("AUTO CASE " + (index + 1) + "/4: " + CASE_NAMES[index]);
        openReader(selectedMode, flags, index);
    }

    private void completeAuto(ReaderSession session, String result) {
        if (!autoRunning || activeSession != session || session.autoCase != autoIndex) return;
        advanceAuto(autoRunId, session.autoCase, result);
    }

    private void advanceAuto(int runId, int index, String result) {
        if (!autoRunning || runId != autoRunId || index != autoIndex) return;
        autoResults[index] = result;
        report("AUTO RESULT " + (index + 1) + "/4 " + CASE_NAMES[index] + ": " + result);
        stopReader();
        autoIndex++;
        handler.postDelayed(() -> startAutoCase(runId), AUTO_RESTART_DELAY_MS);
    }

    private void cancelAuto() {
        autoRunning = false;
        autoRunId++;
        stopReader();
        setAutoControls(false);
        report("AUTO CANCELLED");
    }

    private void stopReader() {
        ReaderSession prior = activeSession;
        activeSession = null;
        if (prior != null && adapter != null) {
            readerWorker.execute(() -> {
                long stopStart = SystemClock.elapsedRealtime();
                Log.i(TAG, "session=" + prior.id + " disableReaderMode BEGIN");
                try {
                    adapter.disableReaderMode(this);
                    Log.i(TAG, "session=" + prior.id + " disableReaderMode END; elapsed="
                        + (SystemClock.elapsedRealtime() - stopStart) + " ms");
                } catch (RuntimeException ex) {
                    Log.w(TAG, "session=" + prior.id + " Stop reader error", ex);
                    handler.post(() -> {
                        if (!destroyed) report("Stop error: " + ex.getClass().getSimpleName());
                    });
                }
            });
        }
    }

    private void handleTag(ReaderSession session, Tag tag) {
        if (activeSession != session) return;
        if (session.autoCase >= 0 && !session.claimed.compareAndSet(false, true)) return;
        String result = "METADATA ONLY";
        int n = session.callbacks.incrementAndGet();
        String prefix = "session=" + session.id + " Tag #" + n + ": ";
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
            if (session.mode == CONNECT_NFCA) result = connectionTest(session, prefix, "NfcA", nfca);
            else if (session.mode == CONNECT_MFC) result = connectionTest(session, prefix, "MifareClassic", mfc);
            else reportTagProfile(session, prefix, tag, nfca, mfc);
        } catch (RuntimeException ex) {
            result = "ERROR " + ex.getClass().getSimpleName();
            Log.w(TAG, prefix + "Metadata error", ex);
            emit(session, prefix + "Metadata error: " + ex.getClass().getSimpleName());
        }
        if (session.autoCase >= 0) {
            final String summary = result;
            runOnUiThread(() -> completeAuto(session, summary));
        }
    }

    // The Android technology list and cached properties describe compatibility,
    // not the physical IC manufacturer, model or generation. No unique identifiers,
    // NDEF payloads, card memory, authentication or commands are collected.
    private void reportTagProfile(ReaderSession session, String prefix, Tag tag,
                                  NfcA nfca, MifareClassic mfc) {
        boolean skip = (session.flags & NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK) != 0;
        emit(session, prefix + "PROFILE BEGIN; skipNdef=" + skip);
        if (mfc != null) {
            emit(session, prefix + "PROFILE compatible family=MIFARE Classic-compatible"
                + "; Android type=" + typeName(mfc.getType())
                + "; advertised capacity=" + mfc.getSize() + " bytes");
        } else if (nfca != null) {
            emit(session, prefix + "PROFILE compatible family=NFC-A; exact chip not determined");
        } else {
            emit(session, prefix + "PROFILE technologies=" + Arrays.toString(tag.getTechList()));
        }
        if (skip) {
            emit(session, prefix + "PROFILE NDEF=not checked (reader flag)");
        } else {
            Ndef ndef = Ndef.get(tag);
            if (ndef != null) {
                emit(session, prefix + "PROFILE NDEF type=" + ndef.getType()
                    + "; advertised max NDEF size=" + ndef.getMaxSize() + " bytes");
            } else {
                emit(session, prefix + "PROFILE NDEF=not enumerated; NdefFormatable="
                    + (NdefFormatable.get(tag) != null));
            }
        }
        emit(session, prefix + "PROFILE physical manufacturer/model/generation=UNKNOWN");
        emit(session, prefix + "PROFILE END");
    }

    // Only exercise the public Android transport connection. No tag commands,
    // memory reads, authentication, identifiers, writes or emulation.
    private String connectionTest(ReaderSession session, String prefix, String name, TagTechnology tech) {
        if (activeSession != session) return "CANCELLED";
        if (tech == null) {
            emit(session, prefix + name + " unavailable");
            return "UNAVAILABLE";
        }
        long start = SystemClock.elapsedRealtime();
        String result;
        String stage = "connect";
        Log.i(TAG, prefix + name + ".connect BEGIN; thread=" + Thread.currentThread().getName()
            + "; uptimeMs=" + start);
        try {
            tech.connect();
            long connectElapsed = SystemClock.elapsedRealtime() - start;
            Log.i(TAG, prefix + name + ".connect END; elapsed=" + connectElapsed + " ms");
            stage = "isConnected";
            long checkStart = SystemClock.elapsedRealtime();
            boolean connected = tech.isConnected();
            Log.i(TAG, prefix + name + ".isConnected=" + connected + "; elapsed="
                + (SystemClock.elapsedRealtime() - checkStart) + " ms");
            result = (connected ? "PASS" : "FAIL not connected")
                + " (" + connectElapsed + " ms)";
        } catch (IOException | RuntimeException ex) {
            long elapsed = SystemClock.elapsedRealtime() - start;
            result = "FAIL " + ex.getClass().getSimpleName() + " at " + stage
                + " (" + elapsed + " ms)";
            // Full stack and cause chain to the device log, with no tag data.
            Log.w(TAG, prefix + name + "." + stage + " FAILED; elapsed=" + elapsed
                + " ms; exception=" + ex.getClass().getName(), ex);
        } finally {
            long closeStart = SystemClock.elapsedRealtime();
            Log.i(TAG, prefix + name + ".close BEGIN");
            try {
                tech.close();
                Log.i(TAG, prefix + name + ".close END; elapsed="
                    + (SystemClock.elapsedRealtime() - closeStart) + " ms");
            } catch (IOException | RuntimeException ex) {
                Log.w(TAG, prefix + name + ".close FAILED; elapsed="
                    + (SystemClock.elapsedRealtime() - closeStart) + " ms", ex);
                emit(session, prefix + name + " close error: " + ex.getClass().getSimpleName());
            }
        }
        emit(session, prefix + name + " connect: " + result);
        return result;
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
