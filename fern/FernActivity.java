package de.flori.updater;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Fernhilfe koppeln, ein- und ausschalten. */
public class FernActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences p;
    private TextView status, meldung;
    private EditText host, code;
    private Button koppeln, schalter;

    private final Runnable takt = new Runnable() {
        @Override
        public void run() {
            boolean gekoppelt = p.contains("geheim");
            status.setText(FernService.laeuft ? "Fernhilfe: " + FernService.status
                    : gekoppelt ? "Fernhilfe: aus" : "Noch nicht gekoppelt");
            schalter.setText(FernService.laeuft ? "Ausschalten" : "Einschalten (2 Stunden)");
            schalter.setEnabled(gekoppelt);
            ui.postDelayed(this, 700);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("fern", MODE_PRIVATE);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int r = (int) (48 * getResources().getDisplayMetrics().density);
        l.setPadding(r, r / 2, r, r / 2);
        l.setBackgroundResource(R.drawable.bg_main);

        status = text(l, "", 24);
        schalter = knopf(l, "Einschalten");
        schalter.setOnClickListener(v -> {
            Intent i = new Intent(this, FernService.class);
            if (FernService.laeuft) stopService(i);
            else einschalten();
        });
        text(l, "Koppeln (nur einmal): Adresse deines Pi und der Code, den Claude dir nennt.", 16);
        host = feld(l, "Adresse", p.getString("host", ""));
        code = feld(l, "Code", "");
        koppeln = knopf(l, "Koppeln");
        koppeln.setOnClickListener(v -> koppeln());
        meldung = text(l, "Solange die Fernhilfe an ist, kann Claude diesen Fire TV sehen und bedienen. "
                + "Dafür muss „ADB-Debugging“ eingeschaltet sein.", 15);
        setContentView(l);
        (p.contains("geheim") ? schalter : host).requestFocus();
    }

    /** Vor dem ersten Mal fragt Fire TV, ob der Updater ein VPN aufbauen darf. */
    private void einschalten() {
        if (Build.VERSION.SDK_INT >= 24) {
            Intent frage = com.wireguard.android.backend.GoBackend.VpnService.prepare(this);
            if (frage != null) {
                try { startActivityForResult(frage, 1); return; }
                catch (Exception e) { meldung.setText("Fire TV zeigt die VPN-Erlaubnis nicht an."); }
            }
        }
        starte();
    }

    @Override
    protected void onActivityResult(int anfrage, int ergebnis, Intent daten) {
        if (anfrage != 1) return;
        if (ergebnis == RESULT_OK) starte();
        else meldung.setText("Ohne die VPN-Erlaubnis geht es auf diesem Gerät nicht.");
    }

    private void starte() {
        Intent i = new Intent(this, FernService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    private void koppeln() {
        String h = host.getText().toString().trim(), c = code.getText().toString().trim();
        if (h.isEmpty() || c.isEmpty()) { meldung.setText("Bitte Adresse und Code eintragen."); return; }
        stopService(new Intent(this, FernService.class));
        koppeln.setEnabled(false);
        meldung.setText("Kopple …");
        new Thread(() -> {
            String text;
            try {
                String[] k = FernKern.paare(h, 7301, c);
                p.edit().remove("vpn").putString("host", h).putString("geheim", k[0]).putString("abdruck", k[1]).apply();
                text = "Gekoppelt. Jetzt „Einschalten“ drücken.";
            } catch (Exception e) {
                text = "Koppeln ging nicht: " + e.getMessage();
            }
            String t = text;
            ui.post(() -> {
                meldung.setText(t);
                koppeln.setEnabled(true);
                if (p.contains("geheim")) { schalter.setEnabled(true); schalter.requestFocus(); }
            });
        }).start();
    }

    private TextView text(LinearLayout l, String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(0xFFF1F5F9);
        t.setPadding(0, 12, 0, 12);
        l.addView(t);
        return t;
    }

    private EditText feld(LinearLayout l, String hint, String wert) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(wert);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTextColor(0xFFF1F5F9);
        e.setHintTextColor(0xFF94A3B8);
        l.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private Button knopf(LinearLayout l, String s) {
        Button k = new Button(this);
        k.setText(s);
        k.setAllCaps(false);
        k.setTextSize(18);
        k.setTextColor(0xFFF1F5F9);
        k.setBackgroundResource(R.drawable.btn_secondary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = 12;
        l.addView(k, lp);
        return k;
    }

    @Override
    protected void onResume() { super.onResume(); takt.run(); }

    @Override
    protected void onPause() { ui.removeCallbacks(takt); super.onPause(); }
}
