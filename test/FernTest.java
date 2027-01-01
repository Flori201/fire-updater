import de.flori.updater.FernKern;
import java.io.*;
import java.net.*;

/** Gegen ein echtes Test-Tor, Aufruf über test/fern.py */
public class FernTest {
    static void pruefe(boolean ok, String was) { if (!ok) throw new AssertionError(was); }

    /** Nachgestelltes adbd: antwortet auf CNXN mit AUTH und spiegelt danach. */
    static int attrappe(boolean gesperrt) throws Exception {
        ServerSocket s = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (true) try {
                Socket c = s.accept();
                if (gesperrt) { c.close(); continue; }
                new Thread(() -> { try {
                    byte[] b = new byte[4096]; int n;
                    while ((n = c.getInputStream().read(b)) > 0) {
                        if (n >= 4 && new String(b, 0, 4).equals("CNXN")) c.getOutputStream().write("AUTH".getBytes());
                        else c.getOutputStream().write(b, 0, n);
                    }
                } catch (IOException ignored) { } }).start();
            } catch (IOException e) { return; }
        });
        t.setDaemon(true); t.start();
        return s.getLocalPort();
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]), fernPort = Integer.parseInt(args[1]);
        String code = args[2];
        int offen = attrappe(false), zu = attrappe(true);
        pruefe(FernKern.selbstTest("127.0.0.1", offen).equals("ja"), "offenes adbd wird erkannt");
        pruefe(FernKern.selbstTest("127.0.0.1", zu).equals("gesperrt"), "gesperrtes adbd wird erkannt");
        int frei; try (ServerSocket x = new ServerSocket(0)) { frei = x.getLocalPort(); }
        pruefe(FernKern.selbstTest("127.0.0.1", frei).equals("aus"), "ausgeschaltetes Debugging wird erkannt");
        try { FernKern.paare("127.0.0.1", port, "AAAA-AAAA"); pruefe(false, "falscher Code"); } catch (IOException e) { }
        String[] k = FernKern.paare("127.0.0.1", port, code.toLowerCase().substring(0, 4) + " " + code.substring(4));
        pruefe(k[0].length() == 64 && k[1].length() == 64, "Geheimnis und Fingerabdruck");
        try { new FernKern("127.0.0.1", port, k[0], k[1].replace(k[1].charAt(0), k[1].charAt(0) == 'a' ? 'b' : 'a'), offen, t -> { }).sitzung();
            pruefe(false, "fremdes Zertifikat"); } catch (IOException e) { }

        FernKern kern = new FernKern("127.0.0.1", port, k[0], k[1], offen, t -> { });
        Thread s = new Thread(() -> { try { kern.sitzung(); } catch (IOException ignored) { } });
        s.start();
        Thread.sleep(800);
        try (Socket adb = new Socket("127.0.0.1", fernPort)) {
            adb.setSoTimeout(5000);
            adb.getOutputStream().write("CNXN".getBytes());
            byte[] a = new byte[4];
            new DataInputStream(adb.getInputStream()).readFully(a);
            pruefe(new String(a).equals("AUTH"), "adb kommt durch");
            byte[] gross = new byte[200_000];
            new java.util.Random(1).nextBytes(gross);
            new Thread(() -> { try { adb.getOutputStream().write(gross); } catch (IOException ignored) { } }).start();
            byte[] zurueck = new byte[gross.length];
            new DataInputStream(adb.getInputStream()).readFully(zurueck);
            pruefe(java.util.Arrays.equals(gross, zurueck), "Daten unverändert");
        }
        s.join(5000);
        pruefe(!s.isAlive(), "Sitzung endet mit adb");

        // Gesperrtes adbd: nie "verbunden" anzeigen, sondern sagen, woran es liegt
        java.util.List<String> texte = new java.util.ArrayList<>();
        FernKern g = new FernKern("127.0.0.1", port, k[0], k[1], zu, texte::add);
        Thread s3 = new Thread(() -> { try { g.sitzung(); } catch (IOException ignored) { } });
        s3.start(); Thread.sleep(800);
        try (Socket adb = new Socket("127.0.0.1", fernPort)) { adb.setSoTimeout(5000); pruefe(adb.getInputStream().read() < 0, "adb getrennt"); }
        s3.join(5000);
        pruefe(!texte.contains("Claude ist verbunden") && texte.get(texte.size() - 1).contains("nicht zu"), "Meldung bei Sperre: " + texte);

        // VPN-Zugang abholen, nur vom echten Pi
        String[] v = FernKern.holeVpn("127.0.0.1", port, k[0], k[1]);
        pruefe(v.length == 5 && v[0].equals("PRIV") && v[3].equals("10.66.0.3"), "VPN-Angaben");
        try { FernKern.holeVpn("127.0.0.1", port, k[0], "00".repeat(32)); pruefe(false, "fremdes Zertifikat beim VPN"); } catch (IOException e) { }

        // Not-Aus: stop() beendet eine wartende Sitzung sofort
        FernKern w = new FernKern("127.0.0.1", port, k[0], k[1], offen, t -> { });
        Thread s2 = new Thread(() -> { try { w.sitzung(); } catch (IOException ignored) { } });
        s2.start(); Thread.sleep(800); w.stop(); s2.join(3000);
        pruefe(!s2.isAlive(), "stop beendet");
        System.out.println("FernKern: alle Tests ok");
        System.exit(0);
    }
}
