package com.cappielloantonio.tempo.dlna;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.Observer;
import com.cappielloantonio.tempo.App;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Setup and volume only. Transport controls are Tempo's existing MediaController. */
public final class DlnaModeDialog {
    private DlnaModeDialog() {}

    public static void show(Context context, LifecycleOwner owner) {
        SharedPreferences prefs = context.getSharedPreferences("dlna_v2", Context.MODE_PRIVATE);
        int dp = Math.round(20 * context.getResources().getDisplayMetrics().density);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp, dp / 2, dp, dp / 2);
        String host;
        try { host = Uri.parse(App.getSubsonicClientInstance(false).getUrl()).getHost(); }
        catch (Exception e) { host = "unavailable"; }
        label(content, "Receiver: " + host);
        label(content, "AirReceiver port");
        EditText port = new EditText(context);
        port.setSingleLine(true);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(prefs.getInt("port", 3500)));
        content.addView(port);
        CheckBox mp3 = new CheckBox(context);
        mp3.setText("Request MP3");
        mp3.setChecked(prefs.getBoolean("mp3", false));
        content.addView(mp3);
        TextView status = label(content, "");
        Button mode = button(content, "");
        mode.setOnClickListener(v -> {
            DlnaMode.Status current = DlnaMode.current();
            if (current != null && current.active) {
                DlnaMode.disable();
                return;
            }
            int value;
            try {
                value = Integer.parseInt(port.getText().toString().trim());
                if (value < 1 || value > 65535) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                port.setError("Invalid port");
                return;
            }
            prefs.edit().putInt("port", value).putBoolean("mp3", mp3.isChecked()).apply();
            DlnaMode.enable(value, mp3.isChecked());
        });
        LinearLayout volumeRow = new LinearLayout(context);
        volumeRow.setOrientation(LinearLayout.HORIZONTAL);
        content.addView(volumeRow);
        Button minus = button(volumeRow, "Volume −");
        Button plus = button(volumeRow, "Volume +");
        minus.setOnClickListener(v -> DlnaMode.volume(-5));
        plus.setOnClickListener(v -> DlnaMode.volume(5));
        label(content, "Tempo playback controls operate the receiver when DLNA is enabled. "
                + "The Subsonic token is reusable and unencrypted over HTTP. Use a trusted local network only.");
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content);
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle("Audio output").setView(scroll)
                .setNeutralButton("Force local playback", null)
                .setNegativeButton("Close", null).create();
        Observer<DlnaMode.Status> observer = s -> {
            if (s == null) return;
            status.setText(s.message + (s.active && s.volume >= 0 ? "\nVolume: " + s.volume + "%" : ""));
            mode.setText(s.active ? "Return to local playback" : "Enable DLNA");
            mode.setEnabled(!s.switching);
            port.setEnabled(!s.active && !s.switching);
            mp3.setEnabled(!s.active && !s.switching);
            // The emergency action is in the fixed dialog footer, not in the scroll
            // content, and remains usable during a pending network operation.
            Button force = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            force.setVisibility(s.active ? View.VISIBLE : View.GONE);
            force.setEnabled(s.active);
            minus.setEnabled(s.active && !s.switching);
            plus.setEnabled(s.active && !s.switching);
        };
        dialog.setOnDismissListener(d -> DlnaMode.observe().removeObserver(observer));
        dialog.show();
        DlnaMode.Status initial = DlnaMode.current();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(
                initial != null && initial.active ? View.VISIBLE : View.GONE);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v ->
                new MaterialAlertDialogBuilder(context)
                        .setTitle("Leave remote playback?")
                        .setMessage("Tempo will immediately return to local playback, paused, without waiting for AirReceiver. "
                                + "The receiver may keep playing. A command already sent may still complete.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Return paused", (d, w) -> DlnaMode.forceDisable())
                        .show());
        DlnaMode.observe().observe(owner, observer);
    }

    private static TextView label(LinearLayout parent, String text) {
        TextView v = new TextView(parent.getContext());
        v.setText(text);
        v.setPadding(0, 6, 0, 6);
        parent.addView(v);
        return v;
    }

    private static Button button(LinearLayout parent, String caption) {
        Button b = new Button(parent.getContext());
        b.setText(caption);
        b.setAllCaps(false);
        if (parent.getOrientation() == LinearLayout.HORIZONTAL)
            parent.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        else parent.addView(b, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return b;
    }
}
