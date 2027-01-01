package de.flori.updater;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Fernhilfe ohne Android: baut die verschlüsselte Verbindung zum Pi auf und reicht dessen adb an das
 * adb dieses Geräts weiter. Geprüft wird der Pi über den beim Koppeln gemerkten Fingerabdruck.
 */
public class FernKern {
    public interface Anzeige { void zeige(String text); }

    private final String host, geheim, abdruck;
    private final int port, adbPort;
    private final Anzeige anzeige;
    private volatile boolean aus;
    private volatile Socket tunnel, lokal;

    public FernKern(String host, int port, String geheim, String abdruck, int adbPort, Anzeige anzeige) {
        this.host = host; this.port = port; this.geheim = geheim; this.abdruck = abdruck;
        this.adbPort = adbPort; this.anzeige = anzeige;
    }

    /** Sofort alles trennen. */
    public void stop() {
        aus = true;
        schliesse(lokal);
        schliesse(tunnel);
    }

    /** Eine Anmeldung: warten, bis der Pi adb braucht, durchreichen, Ende. */
    public void sitzung() throws IOException {
        SSLSocket s = tls(host, port);
        tunnel = s;
        try {
            if (aus) return;
            if (!abdruck.equals(abdruckVon(s))) throw new IOException("Das ist nicht dein Pi (Zertifikat passt nicht)");
            s.setSoTimeout(60_000);                                  // der Pi meldet sich alle 20 s
            schreibe(s, "auth " + geheim + " fern");
            if (!"ok".equals(zeile(s.getInputStream()))) throw new IOException("Pi lehnt ab – neu koppeln");
            // erst über sich selbst, dann über die eigene WLAN-Adresse
            String ziel = null;
            StringBuilder befund = new StringBuilder();
            for (String adr : eigeneAdressen()) {
                String e = selbstTest(adr, adbPort);
                befund.append(adr.equals("127.0.0.1") ? "intern " : "wlan ").append(e).append(' ');
                if (e.equals("ja")) { ziel = adr; break; }
            }
            schreibe(s, "selbst " + befund.toString().trim());
            anzeige.zeige("Verbunden, wartet auf Claude");
            while (true) {
                String z = zeile(s.getInputStream());
                if (z == null) return;
                if (z.equals("ping")) schreibe(s, "ok");
                if (z.equals("verbinde")) break;
            }
            Socket a = ziel != null ? oeffneAdb(ziel) : null;
            if (a == null) {
                schreibe(s, "fehler adb gesperrt");
                anzeige.zeige(befund.toString().contains("gesperrt") || befund.toString().contains("stumm")
                        ? "Dieses Gerät lässt den Zugriff auf sich selbst nicht zu"
                        : "ADB-Debugging ist aus: Einstellungen → Mein Fire TV → Entwickleroptionen");
                return;
            }
            lokal = a;
            schreibe(s, "verbunden");
            anzeige.zeige("Claude ist verbunden");
            s.setSoTimeout(0);
            Thread hin = new Thread(() -> pumpe(s, a));
            hin.start();
            pumpe(a, s);
            try { hin.join(2000); } catch (InterruptedException ignored) { }
        } finally {
            schliesse(lokal);
            schliesse(s);
        }
    }

    private static java.util.List<String> eigeneAdressen() {
        java.util.List<String> l = new java.util.ArrayList<>();
        l.add("127.0.0.1");
        try {
            for (java.net.NetworkInterface n : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : java.util.Collections.list(n.getInetAddresses()))
                    if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) l.add(a.getHostAddress());
        } catch (Exception ignored) { }
        return l;
    }

    private Socket oeffneAdb(String ziel) {
        Socket a = new Socket();
        try {
            a.connect(new InetSocketAddress(ziel, adbPort), 3000);
            return a;
        } catch (IOException e) {
            schliesse(a);
            return null;
        }
    }

    private static void pumpe(Socket von, Socket nach) {
        try {
            InputStream in = von.getInputStream();
            OutputStream out = nach.getOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) { out.write(b, 0, n); out.flush(); }
        } catch (IOException ignored) {
        } finally {
            schliesse(von);
            schliesse(nach);
        }
    }

    /** Antwortet das adb des Geräts auf eine Anfrage von ihm selbst? Fire OS 7 schließt sofort. */
    public static String selbstTest(String host, int port) {
        try (Socket s = new Socket()) {
            try { s.connect(new InetSocketAddress(host, port), 3000); } catch (IOException e) { return "aus"; }
            s.setSoTimeout(4000);
            byte[] daten = "host::\0".getBytes("US-ASCII");
            int summe = 0;
            for (byte x : daten) summe += x & 0xff;
            java.nio.ByteBuffer p = java.nio.ByteBuffer.allocate(24 + daten.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            p.putInt(0x4e584e43).putInt(0x01000000).putInt(4096).putInt(daten.length).putInt(summe)
                    .putInt(0x4e584e43 ^ 0xffffffff).put(daten);
            s.getOutputStream().write(p.array());
            return s.getInputStream().read() >= 0 ? "ja" : "gesperrt";
        } catch (java.net.SocketTimeoutException e) {
            return "stumm";
        } catch (IOException e) {
            return "gesperrt";
        }
    }

    /** Mit dem einmaligen Code koppeln. Ergebnis: {Geheimnis, Fingerabdruck}. */
    public static String[] paare(String host, int port, String code) throws IOException {
        byte[] key = schluessel(code.replaceAll("[^A-Za-z0-9]", "").toUpperCase(java.util.Locale.ROOT));
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        try (SSLSocket s = tls(host, port)) {
            s.setSoTimeout(15_000);
            String fp = abdruckVon(s);
            schreibe(s, "paar " + hex(nonce));
            String a = zeile(s.getInputStream());
            // Nur wer den Code kennt UND dieses Zertifikat hat, kann das ausrechnen: kein Mittelsmann
            if (a == null || !a.equals("paar " + beweis(key, "tor", nonce, fp)))
                throw new IOException("Code falsch oder abgelaufen");
            schreibe(s, beweis(key, "stick", nonce, fp));
            String g = zeile(s.getInputStream());
            if (g == null || !g.startsWith("geheim ")) throw new IOException("Pi hat die Kopplung abgelehnt");
            return new String[]{g.substring(7).trim(), fp};
        }
    }

    /** Kann dieses Gerät sein eigenes adb erreichen? Sonst braucht es den VPN-Zugang. */
    public static boolean selbstErreichbar(int port) {
        for (String adr : eigeneAdressen()) if (selbstTest(adr, port).equals("ja")) return true;
        return false;
    }

    /** VPN-Angaben über die gekoppelte Leitung: {privater Schlüssel, Schlüssel des Pi, Zusatzschlüssel, Adresse, Port}. */
    public static String[] holeVpn(String host, int port, String geheim, String abdruck) throws IOException {
        try (SSLSocket s = tls(host, port)) {
            s.setSoTimeout(15_000);
            if (!abdruck.equals(abdruckVon(s))) throw new IOException("Das ist nicht dein Pi (Zertifikat passt nicht)");
            schreibe(s, "auth " + geheim + " fern-vpn");
            String z = zeile(s.getInputStream());
            String[] t = z == null ? new String[0] : z.trim().split(" ");
            if (t.length != 6 || !t[0].equals("vpn")) throw new IOException("Der Pi hat keinen VPN-Zugang hinterlegt");
            return java.util.Arrays.copyOfRange(t, 1, 6);
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private static SSLSocket tls(String host, int port) throws IOException {
        IOException letzte = null;
        for (InetAddress adr : InetAddress.getAllByName(host)) {
            Socket roh = new Socket();
            try {
                roh.connect(new InetSocketAddress(adr, port), 8000);
                SSLContext c = SSLContext.getInstance("TLS");
                // Kein Zertifizierungsdienst: der Fingerabdruck wird selbst geprüft
                c.init(null, new TrustManager[]{new X509TrustManager() {
                    public void checkClientTrusted(X509Certificate[] k, String a) { }
                    public void checkServerTrusted(X509Certificate[] k, String a) { }
                    public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }}, null);
                SSLSocket s = (SSLSocket) c.getSocketFactory().createSocket(roh, host, port, true);
                s.setSoTimeout(10_000);
                s.startHandshake();
                return s;
            } catch (IOException e) {
                schliesse(roh);
                letzte = e;
            } catch (java.security.GeneralSecurityException e) {
                schliesse(roh);
                throw new IOException(e);
            }
        }
        throw letzte != null ? letzte : new IOException("Adresse nicht gefunden");
    }

    private static String abdruckVon(SSLSocket s) throws IOException {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(s.getSession().getPeerCertificates()[0].getEncoded()));
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    private static Mac mac(byte[] key) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** PBKDF2-HMAC-SHA256, ein Block, selbst gerechnet (alte Fire-Sticks kennen das Verfahren nicht). */
    private static byte[] schluessel(String code) throws IOException {
        if (code.isEmpty()) throw new IOException("Code fehlt");
        Mac m = mac(code.getBytes("US-ASCII"));
        m.update("fernhilfe".getBytes("US-ASCII"));
        byte[] u = m.doFinal(new byte[]{0, 0, 0, 1}), t = u.clone();
        for (int i = 1; i < 100_000; i++) {
            u = m.doFinal(u);
            for (int j = 0; j < t.length; j++) t[j] ^= u[j];
        }
        return t;
    }

    private static String beweis(byte[] key, String wer, byte[] nonce, String abdruck) throws IOException {
        Mac m = mac(key);
        m.update(wer.getBytes("US-ASCII"));
        m.update(nonce);
        byte[] fp = new byte[32];
        for (int i = 0; i < 32; i++) fp[i] = (byte) Integer.parseInt(abdruck.substring(2 * i, 2 * i + 2), 16);
        return hex(m.doFinal(fp));
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }

    private static synchronized void schreibe(Socket s, String z) throws IOException {
        s.getOutputStream().write((z + "\n").getBytes("US-ASCII"));
        s.getOutputStream().flush();
    }

    /** Byteweise, damit nichts von den folgenden adb-Daten mitgelesen wird. */
    private static String zeile(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (s.length() > 500) throw new IOException("Antwort zu lang");
            s.append((char) c);
        }
        return c < 0 ? null : s.toString();
    }

    private static void schliesse(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }
}
