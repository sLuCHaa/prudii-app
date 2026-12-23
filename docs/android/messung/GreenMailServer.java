import com.icegreen.greenmail.util.DummySSLServerSocketFactory;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;

/**
 * Startet GreenMail als IMAP-Server mit TLS auf 127.0.0.1, für den Gerätetest (statt eines eigenen testimap.py).
 *
 * Aufruf: java -cp <greenmail, jakarta.mail, angus-mail, angus-activation, jakarta.activation-api, slf4j-api>
 *         GreenMailServer.java <port> <keystore.p12> <passwort> <benutzer> <kennwort>
 *
 * GreenMail kann APPEND, UID SEARCH HEADER und legt Ordner an. Es lauscht nur auf 127.0.0.1. Alle Inhalte erfunden.
 */
public class GreenMailServer {
    public static void main(String[] a) throws Exception {
        System.setProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_FILE_PROPERTY, a[1]);
        System.setProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_PASSWORD_PROPERTY, a[2]);
        ServerSetup imaps = new ServerSetup(Integer.parseInt(a[0]), "127.0.0.1", ServerSetup.PROTOCOL_IMAPS);
        GreenMail server = new GreenMail(imaps);
        server.setUser(a[3] + "@example.test", a[3], a[4]);
        server.start();
        System.out.println("IMAPS auf 127.0.0.1:" + a[0]);
        Thread.currentThread().join();
    }
}
