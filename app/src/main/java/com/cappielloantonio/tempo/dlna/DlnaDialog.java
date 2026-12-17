package com.cappielloantonio.tempo.dlna;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;

import com.cappielloantonio.tempo.App;
import com.cappielloantonio.tempo.subsonic.Subsonic;
import com.cappielloantonio.tempo.util.Constants;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Experimental remote transport; local and Cast players are not replaced. */
@UnstableApi
public final class DlnaDialog {
    private final Context context;
    private final MediaBrowser browser;
    private final List<MediaItem> queue = new ArrayList<>();
    private final List<Button> controls = new ArrayList<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Subsonic server;
    private final URL serverUrl;
    private int index;
    private AlertDialog dialog;
    private EditText port;
    private CheckBox mp3;
    private TextView selected;
    private TextView status;
    private boolean closed;
    private boolean busy;

    private DlnaDialog(Context context, MediaBrowser browser) throws Exception {
        this.context = context;
        this.browser = browser;
        server = App.getSubsonicClientInstance(false);
        serverUrl = new URL(server.getUrl());
        if (!isPrivateIpv4(serverUrl.getHost()) || serverUrl.getUserInfo() != null
                || !("http".equals(serverUrl.getProtocol()) || "https".equals(serverUrl.getProtocol()))) {
            throw new IllegalArgumentException("Cette version DLNA exige l'adresse IPv4 privée du Jelly Star dans Tempo.");
        }
        if (!browser.isCommandAvailable(Player.COMMAND_GET_TIMELINE)
                || !browser.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
            throw new IllegalArgumentException("Le lecteur n'est pas encore disponible.");
        }
        index = browser.getCurrentMediaItemIndex();
        for (int i = 0; i < browser.getMediaItemCount(); i++) queue.add(browser.getMediaItemAt(i));
        if (queue.isEmpty() || index < 0 || index >= queue.size())
            throw new IllegalArgumentException("Choisis d'abord un morceau dans Tempo.");
    }

    public static void show(Context context, MediaBrowser browser) {
        try {
            new DlnaDialog(context, browser).open();
        } catch (IllegalArgumentException ex) {
            new MaterialAlertDialogBuilder(context).setTitle("DLNA")
                    .setMessage(ex.getMessage()).setPositiveButton("OK", null).show();
        } catch (Exception ex) {
            new MaterialAlertDialogBuilder(context).setTitle("DLNA")
                    .setMessage("Impossible de préparer le lecteur DLNA. Vérifie le serveur et le morceau.")
                    .setPositiveButton("OK", null).show();
        }
    }

    private void open() {
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * context.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding / 2, padding, padding / 2);
        addText(content, "Récepteur sur le serveur Navidrome : " + serverUrl.getHost());
        addText(content, "Port HTTP du descriptif AirReceiver");
        port = new EditText(context);
        port.setSingleLine(true);
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        port.setText("3500");
        content.addView(port);
        selected = addText(content, "");
        updateSelected();
        mp3 = new CheckBox(context);
        mp3.setText("Demander MP3 (si le format original ne passe pas)");
        content.addView(mp3);
        addText(content, "Utilise uniquement ton Jelly Star sur un réseau de confiance. Le récepteur reçoit une URL signée avec le jeton Subsonic de ton compte. Ce jeton est réutilisable ; sur HTTP il n'est pas chiffré.");
        status = addText(content, "Prêt — envoie la piste sélectionnée ou interroge le lecteur.");
        addButton(content, "Envoyer / lire la piste", () -> send(index));
        addButton(content, "Pause", () -> action("Pause", DlnaClient::pause));
        addButton(content, "Reprendre", () -> action("Lecture", DlnaClient::play));
        addButton(content, "Arrêter", () -> action("Arrêt", DlnaClient::stop));
        LinearLayout steps = row(content);
        addButton(steps, "Précédent", () -> send(index - 1));
        addButton(steps, "Suivant", () -> send(index + 1));
        LinearLayout volume = row(content);
        addButton(volume, "Volume −", () -> changeVolume(-5));
        addButton(volume, "Volume +", () -> changeVolume(5));
        addButton(content, "État / position", this::refresh);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content);
        dialog = new MaterialAlertDialogBuilder(context)
                .setTitle("Lecture distante DLNA · expérimental")
                .setView(scroll).setNegativeButton("Fermer", (d, w) -> { }).create();
        dialog.setOnDismissListener(d -> { closed = true; io.shutdownNow(); });
        dialog.show();
    }

    private TextView addText(LinearLayout layout, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setPadding(0, 6, 0, 6);
        layout.addView(view);
        return view;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        parent.addView(row);
        return row;
    }

    private void addButton(LinearLayout parent, String label, Runnable callback) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(v -> callback.run());
        if (parent.getOrientation() == LinearLayout.HORIZONTAL) {
            parent.addView(button, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        } else parent.addView(button, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        controls.add(button);
    }

    private void updateSelected() {
        MediaItem item = queue.get(index);
        selected.setText("Piste à envoyer : " + item.mediaMetadata.title + " · "
                + item.mediaMetadata.artist + " (" + (index + 1) + "/" + queue.size() + ")");
    }

    private interface Operation { String run(DlnaClient receiver) throws Exception; }
    private interface Command { void run(DlnaClient receiver) throws Exception; }

    private void action(String label, Command command) {
        execute(receiver -> { command.run(receiver); return label + " : commande acceptée."; }, null);
    }

    private void changeVolume(int delta) {
        execute(receiver -> {
            int volume = Math.max(0, Math.min(100, receiver.volume() + delta));
            receiver.setVolume(volume);
            return "Volume : " + receiver.volume() + "%";
        }, null);
    }

    private void refresh() {
        execute(receiver -> {
            String state = receiver.state();
            try { return state + " · " + receiver.position(); }
            catch (Exception ignored) { return state; }
        }, null);
    }

    private void send(int target) {
        if (target < 0 || target >= queue.size()) {
            status.setText("Aucune autre piste dans cette file.");
            return;
        }
        MediaItem item = queue.get(target);
        Bundle extras = item.mediaMetadata.extras;
        if (extras == null || !Constants.MEDIA_TYPE_MUSIC.equals(extras.getString("type"))
                || item.mediaId.isEmpty()) {
            status.setText("Seuls les morceaux musicaux de Navidrome sont pris en charge.");
            return;
        }
        Map<String, String> params = server.getParams();
        if (params.containsKey("p") || !params.containsKey("t") || !params.containsKey("s")) {
            status.setText("Authentification par jeton requise. Désactive le mode Legacy dans Tempo.");
            return;
        }
        // Never log the URL or put it in a message; t+s are reusable credentials.
        Uri.Builder uri = Uri.parse(server.getUrl() + "stream").buildUpon();
        for (String key : new String[]{"u", "t", "s", "v", "c"}) {
            if (params.get(key) != null) uri.appendQueryParameter(key, params.get(key));
        }
        uri.appendQueryParameter("id", item.mediaId);
        uri.appendQueryParameter("format", mp3.isChecked() ? "mp3" : "raw");
        String url = uri.build().toString();
        execute(receiver -> {
            receiver.load(url);
            receiver.play();
            return "Commande de lecture acceptée.";
        }, () -> {
            index = target;
            updateSelected();
            // Pause the local player only after the remote device accepted Play.
            if (browser.isConnected() && browser.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) browser.pause();
        });
    }

    private void execute(Operation operation, Runnable onSuccess) {
        if (closed || busy) return;
        int selectedPort;
        try {
            selectedPort = Integer.parseInt(port.getText().toString().trim());
            if (selectedPort < 1 || selectedPort > 65535) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            status.setText("Port invalide.");
            return;
        }
        busy = true;
        setEnabled(false);
        status.setText("Communication DLNA...");
        final int actualPort = selectedPort;
        io.execute(() -> {
            String result;
            boolean success = false;
            try {
                DlnaClient receiver = new DlnaClient(new URL("http", serverUrl.getHost(), actualPort, "/"));
                String name = receiver.discover();
                result = name + " · " + operation.run(receiver);
                success = true;
            } catch (Exception e) {
                // Do not display exception messages that could contain authenticated URLs.
                if (e instanceof java.net.ConnectException || e instanceof java.net.SocketTimeoutException) {
                    result = "AirReceiver inaccessible : vérifie le réseau et le port.";
                } else if (e instanceof java.io.IOException && e.getMessage() != null
                        && e.getMessage().startsWith("Réponse DLNA HTTP ")) {
                    result = e.getMessage();
                } else result = "Commande DLNA échouée (" + e.getClass().getSimpleName() + ").";
            }
            final String message = result;
            final boolean accepted = success;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (closed) return;
                busy = false;
                setEnabled(true);
                status.setText(message);
                if (accepted && onSuccess != null) onSuccess.run();
            });
        });
    }

    private void setEnabled(boolean enabled) {
        for (Button button : controls) button.setEnabled(enabled);
        port.setEnabled(enabled);
        mp3.setEnabled(enabled);
        dialog.setCancelable(enabled);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(enabled);
    }

    static boolean isPrivateIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) return false;
            octets[i] = Integer.parseInt(parts[i]);
            if (octets[i] > 255) return false;
        }
        return octets[0] == 10 || octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31
                || octets[0] == 192 && octets[1] == 168;
    }
}
