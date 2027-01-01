package de.flori.updater;

import android.content.Context;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;

import java.io.ByteArrayInputStream;

/**
 * VPN-Zugang für Geräte, die ihr eigenes adb nicht erreichen (Fire OS 8): WireGuard direkt im Updater.
 * Nur die Adresse des Pi läuft durch den Tunnel, alles andere wie sonst. Ab Android 7.
 */
final class FernVpn {
    private static GoBackend backend;
    private static final Tunnel TUNNEL = new Tunnel() {
        public String getName() { return "fernhilfe"; }
        public void onStateChange(State s) { }
    };

    static synchronized void an(Context c, String host, String[] v) throws Exception {
        String conf = "[Interface]\nPrivateKey = " + v[0] + "\nAddress = " + v[3] + "/32\n"
                + "[Peer]\nPublicKey = " + v[1] + "\nPresharedKey = " + v[2] + "\nAllowedIPs = 10.66.0.1/32\n"
                + "Endpoint = " + host + ":" + v[4] + "\nPersistentKeepalive = 25\n";
        if (backend == null) backend = new GoBackend(c.getApplicationContext());
        backend.setState(TUNNEL, Tunnel.State.UP, Config.parse(new ByteArrayInputStream(conf.getBytes("US-ASCII"))));
    }

    static synchronized void aus() {
        if (backend != null) try { backend.setState(TUNNEL, Tunnel.State.DOWN, null); } catch (Exception ignored) { }
    }
}
