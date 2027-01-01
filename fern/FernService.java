package de.flori.updater;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

/** Hält die Fernhilfe offen: höchstens 2 Stunden, immer sichtbar auf dem Bildschirm. */
public class FernService extends Service {
    static final long DAUER_MS = 2 * 60 * 60 * 1000L;
    static volatile boolean laeuft;
    static volatile String status = "Aus";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile FernKern kern;
    private volatile boolean aus;
    private Thread faden;
    private TextView marke;
    private PowerManager.WakeLock wach;

    private final Runnable ende = this::stopSelf;
    private final Runnable erinnere = new Runnable() {
        private int runde;

        @Override
        public void run() {
            zeigeMarke();
            // ohne Schild-Erlaubnis alle 5 Minuten ein Hinweis; die Erlaubnis kann jederzeit dazukommen
            if (marke == null && runde++ % 30 == 0) Toast.makeText(FernService.this, "Fernhilfe ist an", Toast.LENGTH_LONG).show();
            ui.postDelayed(this, 10_000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(
                    new NotificationChannel("fern", "Fernhilfe", NotificationManager.IMPORTANCE_LOW));
            startForeground(2, new Notification.Builder(this, "fern").setContentTitle("Fernhilfe ist an")
                    .setSmallIcon(android.R.drawable.stat_sys_download).build());
        }
        wach = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "updater:fern");
        wach.acquire(DAUER_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (faden != null) return START_NOT_STICKY;
        SharedPreferences p = getSharedPreferences("fern", MODE_PRIVATE);
        String host = p.getString("host", ""), geheim = p.getString("geheim", null), abdruck = p.getString("abdruck", null);
        if (geheim == null) { stopSelf(); return START_NOT_STICKY; }
        laeuft = true;
        status = "Verbinde …";
        faden = new Thread(() -> {
            // Lässt das Gerät keinen Zugriff auf sich selbst zu, kommt Claude von außen per VPN
            if (Build.VERSION.SDK_INT >= 24 && !FernKern.selbstErreichbar(5555)) {
                vpn(p, host, geheim, abdruck);
                return;
            }
            while (!aus) {
                kern = new FernKern(host, 7301, geheim, abdruck, 5555, t -> status = t);
                if (aus) break;
                try {
                    kern.sitzung();
                } catch (Exception e) {
                    status = "Keine Verbindung: " + e.getMessage();
                }
                try { Thread.sleep(3000); } catch (InterruptedException x) { break; }
            }
        });
        faden.start();
        ui.postDelayed(ende, DAUER_MS);
        ui.post(erinnere);
        return START_NOT_STICKY;
    }

    private void vpn(SharedPreferences p, String host, String geheim, String abdruck) {
        while (!aus) {
            try {
                String angaben = p.getString("vpn", null);
                if (angaben == null) {
                    angaben = android.text.TextUtils.join(" ", FernKern.holeVpn(host, 7301, geheim, abdruck));
                    p.edit().putString("vpn", angaben).apply();
                }
                FernVpn.an(this, host, angaben.split(" "));
                if (aus) FernVpn.aus();                      // inzwischen ausgeschaltet
                else status = "VPN an – Claude kann jetzt zugreifen";
                return;
            } catch (Exception e) {
                status = "VPN geht nicht: " + e.getMessage();
            }
            try { Thread.sleep(10_000); } catch (InterruptedException x) { return; }
        }
    }

    /** Schild oben rechts, sobald "über anderen Apps anzeigen" erlaubt ist (Fire TV: nur per adb). */
    private void zeigeMarke() {
        if (marke != null || (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this))) return;
        TextView t = new TextView(this);
        t.setText("● Fernhilfe an");
        t.setTextColor(0xFFFFFFFF);
        t.setBackgroundColor(0xCCB91C1C);
        t.setPadding(24, 10, 24, 10);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-2, -2,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(t, lp);
            marke = t;
        } catch (Exception ignored) { }
    }

    @Override
    public void onDestroy() {
        aus = true;
        ui.removeCallbacksAndMessages(null);
        FernKern k = kern;
        if (k != null) new Thread(k::stop).start();      // Netzwerk nicht im UI-Thread
        if (faden != null) faden.interrupt();
        if (Build.VERSION.SDK_INT >= 24) new Thread(FernVpn::aus).start();
        if (marke != null) try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(marke); } catch (Exception ignored) { }
        if (wach != null && wach.isHeld()) wach.release();
        laeuft = false;
        status = "Aus";
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
