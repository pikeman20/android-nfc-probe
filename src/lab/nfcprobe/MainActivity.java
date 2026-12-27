package lab.nfcprobe;

import android.app.Activity;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Arrays;

public final class MainActivity extends Activity implements NfcAdapter.ReaderCallback {
    private static final String TAG = "NFCProbe";
    private NfcAdapter adapter;
    private TextView output;
    private CheckBox allTech;
    private CheckBox skipNdef;
    private boolean resumed;
    private boolean readerEnabled;
    private int callbacks;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        adapter = NfcAdapter.getDefaultAdapter(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24, 48, 24, 24);
        TextView title = new TextView(this);
        title.setText("NFC Reader Probe V2 — read-only");
        title.setTextSize(20);
        layout.addView(title);
        allTech = new CheckBox(this);
        allTech.setText("Poll all standard tag technologies (A/B/F/V)");
        allTech.setChecked(false);
        layout.addView(allTech);
        skipNdef = new CheckBox(this);
        skipNdef.setText("Skip NDEF check");
        skipNdef.setChecked(true);
        layout.addView(skipNdef);
        Button restart = new Button(this);
        restart.setText("Apply / restart reader");
        restart.setOnClickListener(v -> startReader());
        layout.addView(restart);
        ScrollView scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextIsSelectable(true);
        scroll.addView(output);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(layout);
        report("NFC Reader Probe V2");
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
        callbacks = 0;
        try {
            adapter.enableReaderMode(this, this, flags, null);
            readerEnabled = true;
            report("Reader requested; flags=0x" + Integer.toHexString(flags));
            report("Waiting for test tag...");
        } catch (RuntimeException ex) {
            report("Reader error: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private void stopReader() {
        if (readerEnabled && adapter != null) {
            try { adapter.disableReaderMode(this); }
            catch (RuntimeException ex) { report("Stop error: " + ex.getClass().getSimpleName()); }
            readerEnabled = false;
        }
    }

    @Override public void onTagDiscovered(Tag tag) {
        final String technologies = Arrays.toString(tag.getTechList());
        runOnUiThread(() -> report("Tag callback #" + (++callbacks) + ": " + technologies));
    }

    private void report(String message) {
        Log.i(TAG, message);
        if (output != null) output.append(message + "\n");
    }
}
