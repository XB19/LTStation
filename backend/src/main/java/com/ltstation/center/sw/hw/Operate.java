package com.ltstation.center.sw.hw;

import java.util.ArrayList;
import java.util.List;

/**
 * SmartCard.Operate : lecteur de cartes à puce PC/SC (winscard), par le processus séparé {@link ReaderWorker}. Sans
 * lecteur branché, toutes les opérations échouent proprement (false / statut d'erreur), comme
 * l'original dont les appels winscard renvoient un code d'erreur.
 */
public class Operate {

    /** Statut renvoyé par ScardCommand quand aucune carte n'est connectée (SCARD_E_INVALID_HANDLE). */
    public static final String NOT_CONNECTED = "6";

    private static final java.util.concurrent.atomic.AtomicLong NEXT = new java.util.concurrent.atomic.AtomicLong();

    /** Numéro de la connexion à la carte dans le processus du lecteur, null sans carte connectée. */
    private String card;
    private String atr = "";
    private String connectedOn = "";

    /** Code PC/SC du dernier accès aux lecteurs ("" = réussi), ex. SCARD_E_NO_SERVICE. */
    private static volatile String accessCode = "";

    /** Noms des lecteurs branchés. Accès perdu (service redémarré, lecteur rebranché, pilote bloqué) : lecteur relancé, puis second essai. */
    private static List<String> terminals() {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                List<String> l = List.of(ReaderLink.call(6_000, "list"));
                accessCode = "";
                return l;
            } catch (ReaderLink.Failure e) {
                accessCode = e.code;
                if ("SCARD_E_NO_READERS_AVAILABLE".equals(accessCode) || attempt > 0) {
                    return List.of();
                }
                ReaderLink.reset();
            }
        }
        return List.of();
    }

    /** Code PC/SC d'une exception Java (« SCARD_E_… » ou « 0x80100027 »), sinon son message. */
    static String code(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("SCARD_[A-Z_]+|LECTEUR_[A-Z]+|0x[0-9A-Fa-f]+").matcher(String.valueOf(t.getMessage()));
            if (m.find()) {
                return switch (m.group().toUpperCase()) {
                    case "0X80100027" -> "SCARD_E_NO_ACCESS";
                    case "0X8010002E" -> "SCARD_E_NO_READERS_AVAILABLE";
                    case "0X8010002F" -> "SCARD_E_COMM_DATA_LOST";
                    case "0X8010006A" -> "SCARD_W_SECURITY_VIOLATION";
                    case "0X5" -> "ERROR_ACCESS_DENIED";
                    case "0X6" -> "SCARD_E_INVALID_HANDLE";
                    default -> m.group();
                };
            }
        }
        return e == null || e.getMessage() == null ? "inconnu" : e.getMessage();
    }

    /** L'accès a-t-il été refusé au logiciel (et non un simple débranchement) ? */
    public static boolean accessRemoved(String code) {
        return List.of("SCARD_E_NO_ACCESS", "SCARD_W_SECURITY_VIOLATION", "ERROR_ACCESS_DENIED", "SCARD_E_NO_SERVICE").contains(code);
    }

    /** Sens d'un code PC/SC, en français. */
    public static String french(String code) {
        String t = switch (code) {
            case "SCARD_E_NO_SERVICE" -> "le service Windows « Cartes à puce » ne répond pas : arrêté, désactivé, ou accès retiré";
            case "SCARD_E_SERVICE_STOPPED" -> "le service Windows « Cartes à puce » vient d'être arrêté";
            case "SCARD_E_NO_ACCESS", "SCARD_W_SECURITY_VIOLATION", "ERROR_ACCESS_DENIED" ->
                "Windows REFUSE l'accès au lecteur : une autorisation a été retirée à ce compte Windows";
            case "SCARD_E_SHARING_VIOLATION" -> "un AUTRE PROGRAMME utilise la carte en ce moment : le fermer, puis réessayer";
            case "SCARD_E_NO_READERS_AVAILABLE" -> "aucun lecteur de cartes n'est branché ou reconnu par Windows";
            case "SCARD_E_READER_UNAVAILABLE", "SCARD_E_UNKNOWN_READER" -> "le lecteur a été débranché ou désactivé pendant l'opération";
            case "SCARD_E_NO_SMARTCARD", "SCARD_W_REMOVED_CARD" -> "la carte a été retirée trop tôt : la laisser posée à plat";
            case "SCARD_W_RESET_CARD" -> "la carte a été réinitialisée par un autre programme pendant la lecture : fermer les autres logiciels de carte";
            case "SCARD_W_UNRESPONSIVE_CARD" -> "la carte ne répond pas : mal posée, abîmée ou d'un autre type";
            case "SCARD_W_UNSUPPORTED_CARD", "SCARD_E_PROTO_MISMATCH" -> "ce type de carte n'est pas accepté par le lecteur";
            case "SCARD_W_UNPOWERED_CARD" -> "la carte n'est plus alimentée : la reposer sur le lecteur";
            case "SCARD_E_NOT_TRANSACTED", "SCARD_E_COMM_DATA_LOST", "SCARD_F_COMM_ERROR" -> "la communication avec la carte a été coupée : câble USB, ou carte bougée";
            case "SCARD_E_TIMEOUT" -> "le lecteur n'a pas répondu à temps";
            case "SCARD_E_INVALID_HANDLE" -> "l'accès au lecteur a été fermé par Windows : réessayer";
            case ReaderLink.HUNG, ReaderLink.LOST -> "le lecteur ne répondait plus, il a été relancé automatiquement";
            default -> "erreur du lecteur";
        };
        return t + " (code " + code + ")";
    }

    static String capital(String t) {
        return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /** Sens d'un code PC/SC en phrase complète. */
    static String sentence(String code) {
        return capital(french(code)) + ".";
    }

    /** Lecteurs vus et code du dernier accès, pour le diagnostic. */
    public record Access(String code, List<String> readers) {
    }

    public static Access access() {
        List<String> names = terminals();
        return new Access(names.isEmpty() && accessCode.isEmpty() ? "SCARD_E_NO_READERS_AVAILABLE" : accessCode, names);
    }

    /** Aucun lecteur utilisable : cause donnée par Windows (service, autorisation, lecteur désactivé…), sinon sens du code PC/SC. */
    public static void noReader() {
        String code = access().code();
        String cause = ReaderDiagnostic.cause(code);
        setLastError(cause.isEmpty() ? french(code) : cause);
    }

    public boolean EstablishContext() {
        terminals();
        return accessCode.isEmpty() || "SCARD_E_NO_READERS_AVAILABLE".equals(accessCode);
    }

    /** Noms des lecteurs PC/SC branchés ; null sans lecteur (SCardListReaders échoue alors) ou sans service de cartes à puce. */
    public String[] GetReaders() {
        if (!EstablishContext()) {
            return null;
        }
        List<String> names = terminals();
        return names.isEmpty() ? null : names.toArray(new String[0]);
    }

    /**
     * Lecteur réellement branché correspondant au nom attendu. Le nom exact est préféré ; sinon (autre modèle
     * d'ACR1281, ex. ACR1281U, ou numéro différent « PICC 1 » quand plusieurs lecteurs sont branchés) l'interface
     * sans contact (PICC) d'un lecteur ACS, puis tout lecteur qui n'est pas une interface SAM.
     */
    public static String resolve(String readerName, List<String> names) {
        if (names.contains(readerName)) {
            return readerName;
        }
        String up = readerName == null ? "" : readerName.toUpperCase();
        boolean wantPicc = up.contains("PICC");
        for (String n : names) {
            String u = n.toUpperCase();
            if (wantPicc && u.contains("PICC") && (u.contains("ACS") || u.contains("ACR"))) {
                return n;
            }
        }
        for (String n : names) {
            if (wantPicc && n.toUpperCase().contains("PICC")) {
                return n;
            }
        }
        for (String n : names) {
            String u = n.toUpperCase();
            if (!u.contains("SAM") && (u.contains("ACS") || u.contains("ACR"))) {
                return n;
            }
        }
        return names.size() == 1 && !names.get(0).toUpperCase().contains("SAM") ? names.get(0) : readerName;
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(Operate.class);

    /** Cause précise du dernier échec (lecteur absent, pas de carte, carte muette…), affichée avec « lecteur déconnecté ». */
    private static volatile String lastError = "";

    private static volatile long lastErrorAt;

    public static void setLastError(String why) {
        lastError = why == null ? "" : why;
        lastErrorAt = System.currentTimeMillis();
        if (!lastError.isEmpty()) {
            LOG.warn("Lecteur de cartes : {}", lastError);
        }
    }

    /** Lecteur prêt, mais rien n'est posé dessus. */
    static final String NO_CARD = "Aucune carte sur le lecteur";

    /** Message d'erreur complété par la cause précise du dernier échec, s'il y en a une. */
    public static String why(String message) {
        String w = lastError;
        // Une cause ancienne (autre opération) n'est jamais rattachée au message en cours
        if (System.currentTimeMillis() - lastErrorAt > 30_000L) {
            w = "";
        }
        if (w != null && w.startsWith(NO_CARD)) {
            // Le lecteur fonctionne : ne pas annoncer « lecteur déconnecté »
            return w;
        }
        return w == null || w.isEmpty() ? message : message + " : " + w;
    }

    /** Erreur rencontrée en cherchant une carte (accès refusé, service arrêté…), "" si le lecteur répond. */
    private static volatile String presenceCode = "";

    private static boolean present(String reader) {
        try {
            boolean p = "true".equals(ReaderLink.call(5_000, "present", reader)[0]);
            presenceCode = "";
            return p;
        } catch (ReaderLink.Failure e) {
            presenceCode = e.code;
            return false;
        }
    }

    /**
     * Connexion à la carte posée sur le lecteur nommé (protocole T=0 ou T=1). Si la carte n'est pas sur cette interface
     * (ex. insérée dans la fente « ICC » au lieu d'être posée sur la zone sans contact « PICC »), l'interface du même
     * lecteur où la carte se trouve est utilisée ; jamais l'interface SAM.
     */
    public boolean SCardConnect(String readerName) {
        SCardDisconnect();
        setLastError("");
        List<String> names = terminals();
        if (names.isEmpty()) {
            noReader();
            return false;
        }
        String target = resolve(readerName, names);
        if (!target.equals(readerName)) {
            LOG.info("Lecteur « {} » absent : utilisation de « {} » (lecteurs : {})", readerName, target, names);
        }
        String chosen = target;
        if (!names.contains(target)) {
            setLastError("lecteur « " + readerName + " » introuvable (lecteurs vus : " + names + ")");
            return false;
        }
        if (!present(chosen)) {
            for (String t : names) {
                if (!t.equals(chosen) && !t.toUpperCase().contains("SAM") && present(t)) {
                    LOG.info("Carte absente de « {} », trouvée sur « {} » : lecture sur cette interface", chosen, t);
                    chosen = t;
                    break;
                }
            }
        }
        if (!present(chosen)) {
            // Carte en train d'être posée, ou détection lente du sans contact : on attend un peu avant d'abandonner
            for (int w = 0; w < 8 && !present(chosen); w++) {
                for (String t : names) {
                    if (!t.equals(chosen) && !t.toUpperCase().contains("SAM") && present(t)) {
                        chosen = t;
                        break;
                    }
                }
                if (!present(chosen)) {
                    try {
                        ReaderLink.call(5_000, "wait", "250", chosen);
                    } catch (ReaderLink.Failure ignored) {
                        // lecteur occupé : nouvel essai
                    }
                }
            }
        }
        if (!present(chosen)) {
            if (!presenceCode.isEmpty()) {
                String cause = ReaderDiagnostic.cause(presenceCode);
                setLastError(cause.isEmpty() ? french(presenceCode) : cause);
                return false;
            }
            LOG.info("Lecteurs vus : {}", names);
            setLastError(NO_CARD + " : poser la carte à plat sur le dessus du lecteur, la laisser en place, puis réessayer");
            return false;
        }
        // Rien n'est encore écrit sur la carte : après un blocage, la connexion est retentée une fois sur le lecteur relancé
        for (int attempt = 0; ; attempt++) {
            try {
                open(chosen);
                ReaderDiagnostic.working();
                return true;
            } catch (ReaderLink.Failure e) {
                if (attempt == 0 && stopped(e.code)) {
                    continue;
                }
                setLastError(french(e.code) + " ; lecteur « " + chosen + " »");
                return false;
            }
        }
    }

    private static boolean stopped(String code) {
        return ReaderLink.HUNG.equals(code) || ReaderLink.LOST.equals(code);
    }

    private void open(String reader) throws ReaderLink.Failure {
        String id = String.valueOf(NEXT.incrementAndGet());
        String[] r = ReaderLink.call(10_000, "connect", id, reader);
        card = id;
        atr = r[1];
        connectedOn = reader;
        LOG.info("Carte connectée sur « {} » ({})", reader, r[0]);
    }

    private boolean close(boolean reset) {
        if (card == null) {
            return false;
        }
        try {
            ReaderLink.call(5_000, "close", card, String.valueOf(reset));
            return true;
        } catch (ReaderLink.Failure e) {
            return false;
        } finally {
            card = null;
        }
    }

    public boolean SCardReconnect() {
        if (card == null) {
            return false;
        }
        for (String t : terminals()) {
            if (present(t)) {
                return SCardConnect(t);
            }
        }
        return false;
    }

    public boolean SCardDisconnect() {
        return close(true);
    }

    /** Interface où la carte est connectée (pour les messages d'erreur). */
    public String where() {
        return connectedOn.isEmpty() ? "non connectée" : "lue sur « " + connectedOn + " »";
    }

    public boolean connected() {
        return card != null;
    }

    /** ATR de la carte. */
    public boolean SCardStatus(String reader, String[] recvData) {
        recvData[0] = "";
        if (card == null) {
            return false;
        }
        recvData[0] = atr;
        return true;
    }

    /**
     * Envoie une commande APDU (hexadécimal) ; renvoie le mot d'état SW1SW2 (ex. "9000") et place
     * les données de la réponse dans recvData[0].
     */
    public String ScardCommand(String apdu, String[] recvData) {
        recvData[0] = "";
        if (card == null) {
            return NOT_CONNECTED;
        }
        apdu = apdu.replace(" ", "").replace("　", "");
        String hex = SerialClass.byteToHexStr(SerialClass.strToToHexByte(apdu));
        // Windows (« Carte à puce Plug and Play ») accède parfois à la carte juste après sa pose : la commande échoue
        // (carte réinitialisée ou occupée). On attend un peu, on se reconnecte et on réessaie avant d'abandonner.
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                String[] r = ReaderLink.call(20_000, "send", card, hex);
                recvData[0] = r[1];
                return r[0];
            } catch (ReaderLink.Failure e) {
                LOG.warn("Commande carte échouée ({}), essai {} : {}", connectedOn, attempt + 1, french(e.code));
                if (stopped(e.code)) {
                    // La carte a peut-être déjà été modifiée : jamais de second envoi automatique
                    card = null;
                    setLastError(french(e.code) + ". Vérifier la carte (solde) AVANT de recommencer");
                    return NOT_CONNECTED;
                }
                if (attempt == 3) {
                    setLastError(french(e.code));
                    return NOT_CONNECTED;
                }
                String previous = card;
                try {
                    Thread.sleep(300L * (attempt + 1));
                    close(false);
                    open(connectedOn);
                } catch (ReaderLink.Failure e2) {
                    card = previous;
                    LOG.warn("Reconnexion à la carte impossible : {}", french(e2.code));
                } catch (InterruptedException e2) {
                    Thread.currentThread().interrupt();
                    card = previous;
                }
            }
        }
        return NOT_CONNECTED;
    }
}
