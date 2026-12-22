package com.ltstation.center.sw.hw;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Le lecteur se remet en marche sans redémarrer le logiciel, et une commande de carte n'est jamais envoyée deux fois après un blocage. */
class ReaderLinkTest {

    private static final String PICC = "ACS ACR1281 1S Dual Reader PICC 0";

    @TempDir
    Path dir;

    @BeforeEach
    void fake() throws Exception {
        ReaderLink.reset();
        String classes = new File(FakeReader.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        ReaderLink.command = List.of(System.getProperty("java.home") + "/bin/java", "-cp", classes, FakeReader.class.getName(), dir.toString());
    }

    @AfterEach
    void real() {
        ReaderLink.command = null;
        ReaderLink.reset();
    }

    private void fault(String name) throws Exception {
        Files.createFile(dir.resolve(name));
    }

    private Operate connected() {
        Operate o = new Operate();
        assertTrue(o.SCardConnect(PICC));
        return o;
    }

    @Test
    void readsNormally() {
        Operate o = connected();
        String[] r = {""};
        assertEquals("9000", o.ScardCommand("00 A4 00 00", r));
        assertEquals("ABCD", r[0]);
        assertTrue(ReaderLink.separate());
        assertTrue(o.SCardDisconnect());
    }

    @Test
    void serviceRestartedOrReaderReplugged() throws Exception {
        connected();
        fault("service-list");
        connected();
    }

    @Test
    void frozenDriverRecovers() throws Exception {
        fault("fige-list");
        connected();
    }

    @Test
    void processDiesWhileConnecting() throws Exception {
        fault("mort-connect");
        connected();
    }

    @Test
    void interruptedWriteIsNotSentTwice() throws Exception {
        Operate o = connected();
        fault("mort-send");
        String[] r = {""};
        assertEquals(Operate.NOT_CONNECTED, o.ScardCommand("805200000B", r));
        assertEquals(1, Files.readAllLines(dir.resolve("envois")).size());
        assertTrue(Operate.why("Erreur").contains("AVANT de recommencer"));
        assertEquals("9000", connected().ScardCommand("00A40000", r));
    }

    @Test
    void resetButtonFreesFrozenCommand() throws Exception {
        Operate o = connected();
        fault("fige-send");
        String[] r = {""};
        String[] sw = {null};
        Thread t = new Thread(() -> sw[0] = o.ScardCommand("00A40000", r));
        t.start();
        Thread.sleep(700);
        long start = System.currentTimeMillis();
        assertEquals("CARTE", ReaderStatus.reset().state());
        t.join(3_000);
        assertEquals(Operate.NOT_CONNECTED, sw[0]);
        assertTrue(System.currentTimeMillis() - start < 6_000);
    }

    /** Le vrai processus démarre et répond, avec ou sans lecteur branché. */
    @Test
    void realProcessStarts() {
        ReaderLink.command = null;
        ReaderLink.reset();
        Operate.access();
        assertTrue(ReaderLink.separate());
    }
}
