package com.ltstation.center.sw.hw;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pannes du lecteur de cartes simulées à partir de la réponse de diagnostic-lecteur.ps1. */
class ReaderDiagnosticTest {

    private static final String ACL = "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCLCSWLOCRRC;;;IU)";
    private static final String READY = "[{\"name\":\"ACR1281U\",\"code\":0,\"filters\":\"\"}]";

    private static JsonNode w(String start, String acl, String devices, String policies, String changes) throws Exception {
        return new ObjectMapper().readTree("{\"scard\":{\"status\":\"Running\",\"start\":\"" + start + "\",\"acl\":\"" + acl + "\"},\"enum\":{\"start\":\"Manual\"},"
            + "\"certprop\":{\"status\":\"Stopped\"},\"devices\":" + devices + ",\"known\":[\"USB\\\\VID_072F\"],\"policies\":" + policies
            + ",\"classFilters\":\"scfilter\",\"classSecurity\":\"\",\"scpnp\":\"\",\"remote\":false,\"winscard\":[],\"serviceChanges\":" + changes + ",\"installed\":[],\"pnp\":[]}");
    }

    private static String first(JsonNode w, String pcsc, JsonNode before) {
        List<ReaderDiagnostic.Check> l = ReaderDiagnostic.analyse(w, pcsc, List.of(), before == null ? null
            : new ReaderDiagnostic.Reference("20/12/2026 08:00", ReaderDiagnostic.settings(before)));
        StringBuilder b = new StringBuilder();
        for (ReaderDiagnostic.Check k : l) {
            if (k.level() == ReaderDiagnostic.Level.ERREUR) {
                b.append(k.title()).append(" : ").append(k.finding()).append('\n');
            }
        }
        return b.toString();
    }

    @Test
    void everythingWorks() throws Exception {
        JsonNode ok = w("Manual", ACL, READY, "{}", "[]");
        assertEquals("", first(ok, "", ok));
        assertEquals(ReaderDiagnostic.Level.OK, ReaderDiagnostic.analyse(ok, "", List.of("ACR1281U"), null).get(0).level());
    }

    @Test
    void serviceDisabledTellsWhoAndWhen() throws Exception {
        String t = first(w("Disabled", ACL, READY, "{}", "[{\"at\":\"21/12/2026 14:05\",\"service\":\"SCardSvr\",\"from\":\"manuel\",\"to\":\"désactivé\",\"by\":\"PC\\\\technicien\"}]"),
            "SCARD_E_NO_SERVICE", w("Manual", ACL, READY, "{}", "[]"));
        assertTrue(t.contains("DÉSACTIVÉ (changé le 21/12/2026 14:05 par PC\\technicien)"), t);
        assertTrue(t.contains("CHANGEMENT depuis le 20/12/2026 08:00") && t.contains("« manuel » devenu « désactivé »"), t);
    }

    @Test
    void permissionRemoved() throws Exception {
        String t = first(w("Manual", "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)", READY, "{}", "[]"), "SCARD_E_NO_SERVICE", w("Manual", ACL, READY, "{}", "[]"));
        assertTrue(t.contains("autorisation des utilisateurs a été RETIRÉE"), t);
        assertTrue(t.contains("accès RETIRÉ aux utilisateurs connectés"), t);
    }

    @Test
    void readerDisabledOrWithoutDriver() throws Exception {
        assertTrue(first(w("Manual", ACL, READY.replace("\"code\":0", "\"code\":22"), "{}", "[]"), "SCARD_E_NO_READERS_AVAILABLE", null).contains("DÉSACTIVÉ dans le Gestionnaire"));
        assertTrue(first(w("Manual", ACL, READY.replace("\"code\":0", "\"code\":28"), "{}", "[]"), "SCARD_E_NO_READERS_AVAILABLE", null).contains("PAS DE PILOTE"));
    }

    @Test
    void usbPolicy() throws Exception {
        String t = first(w("Manual", ACL, "[]", "{\"DeviceInstall\\\\Restrictions\\\\DenyUnspecified\":\"1\"}", "[]"), "SCARD_E_NO_READERS_AVAILABLE", w("Manual", ACL, READY, "{}", "[]"));
        assertTrue(t.contains("INTERDIT des appareils USB") && t.contains("n'est plus branché"), t);
    }

    /** PowerShell rend un objet au lieu d'un tableau quand il n'y a qu'un élément. */
    @Test
    void singleItemsAreRead() throws Exception {
        String one = READY.substring(1, READY.length() - 1).replace("\"code\":0", "\"code\":22");
        assertTrue(first(w("Manual", ACL, one, "{}", "[]"), "SCARD_E_NO_READERS_AVAILABLE", null).contains("DÉSACTIVÉ dans le Gestionnaire"));
        JsonNode busy = new ObjectMapper().readTree(w("Manual", ACL, READY, "{}", "[]").toString().replace("\"winscard\":[]", "\"winscard\":{\"name\":\"autre.exe\",\"pid\":\"1\"}"));
        assertTrue(ReaderDiagnostic.analyse(busy, "", List.of(), null).stream().anyMatch(k -> k.finding().contains("autre.exe")));
    }

    /** Lecteur prêt sans carte : le message ne doit pas dire que le lecteur est déconnecté. */
    @Test
    void noCardIsNotDisconnected() {
        Operate.setLastError(Operate.NO_CARD + " : poser la carte");
        assertTrue(Operate.why("Lecteur de cartes déconnecté").startsWith("Aucune carte sur le lecteur"));
        Operate.setLastError("service arrêté");
        assertTrue(Operate.why("Lecteur de cartes déconnecté").startsWith("Lecteur de cartes déconnecté : service"));
        Operate.setLastError("");
    }

    @Test
    void unplugged() throws Exception {
        assertTrue(first(w("Manual", ACL, "[]", "{}", "[]"), "SCARD_E_NO_READERS_AVAILABLE", null).contains("a déjà fonctionné sur ce PC"));
    }

    @Test
    void accessDeniedWhileReaderIsReady() throws Exception {
        assertTrue(first(w("Manual", ACL, READY, "{}", "[]"), "SCARD_E_NO_ACCESS", null).contains("autorisation a été retirée à ce compte Windows"));
    }

    @Test
    void codesFromJavaExceptions() {
        assertEquals("SCARD_E_NO_ACCESS", Operate.code(new RuntimeException("x", new Exception("Unknown error 0x80100027"))));
        assertEquals("SCARD_E_SHARING_VIOLATION", Operate.code(new Exception("sun.security.smartcardio.PCSCException: SCARD_E_SHARING_VIOLATION")));
    }
}
