package com.ltstation.center.sw.hw;

import java.util.ArrayList;
import java.util.List;
import javax.smartcardio.Card;
import javax.smartcardio.CardChannel;
import javax.smartcardio.CardException;
import javax.smartcardio.CardTerminal;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;
import javax.smartcardio.TerminalFactory;

/**
 * SmartCard.Operate : lecteur de cartes à puce PC/SC (winscard), par javax.smartcardio. Sans
 * lecteur branché, toutes les opérations échouent proprement (false / statut d'erreur), comme
 * l'original dont les appels winscard renvoient un code d'erreur.
 */
public class Operate {

    /** Statut renvoyé par ScardCommand quand aucune carte n'est connectée (SCARD_E_INVALID_HANDLE). */
    public static final String NOT_CONNECTED = "6";

    private Card card;
    private String connectedOn = "";
    private CardTerminal connectedTerminal;
    private CardChannel channel;

    static {
        // Réponses 61xx : GET RESPONSE automatique (comme Operate.ScardCommand)
        System.setProperty("sun.security.smartcardio.t0GetResponse", "true");
        System.setProperty("sun.security.smartcardio.t1GetResponse", "true");
    }

    /** Code PC/SC du dernier accès aux lecteurs ("" = réussi), ex. SCARD_E_NO_SERVICE. */
    private static volatile String accessCode = "";

    /**
     * Lecteurs branchés. TerminalFactory.getDefault() n'est pas utilisé : si le service « Cartes à puce » était arrêté au premier appel,
     * il ne verrait plus aucun lecteur jusqu'au redémarrage du logiciel. L'accès est donc redemandé à chaque fois, et rouvert quand
     * Windows a fermé l'ancien (service redémarré, lecteur débranché puis rebranché).
     */
    private static List<CardTerminal> terminals() {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                List<CardTerminal> l = TerminalFactory.getInstance("PC/SC", null).terminals().list();
                accessCode = "";
                return l;
            } catch (CardException | java.security.NoSuchAlgorithmException | RuntimeException e) {
                accessCode = code(e);
                if ("SCARD_E_NO_READERS_AVAILABLE".equals(accessCode) || attempt > 0 || !reopenContext()) {
                    return List.of();
                }
            }
        }
        return List.of();
    }

    /** Rouvre l'accès PC/SC gardé par Java, devenu invalide (autorisé par Add-Opens dans le manifeste du serveur). */
    private static synchronized boolean reopenContext() {
        try {
            java.lang.reflect.Method establish = Class.forName("sun.security.smartcardio.PCSC").getDeclaredMethod("SCardEstablishContext", int.class);
            java.lang.reflect.Field id = Class.forName("sun.security.smartcardio.PCSCTerminals").getDeclaredField("contextId");
            java.lang.reflect.Field known = Class.forName("sun.security.smartcardio.PCSCTerminals").getDeclaredField("terminals");
            establish.setAccessible(true);
            id.setAccessible(true);
            known.setAccessible(true);
            id.setLong(null, (long) establish.invoke(null, 0));
            ((java.util.Map<?, ?>) known.get(null)).clear();
            LOG.info("Accès aux lecteurs de cartes rouvert");
            return true;
        } catch (java.lang.reflect.InvocationTargetException e) {
            accessCode = code(e.getCause());
            return false;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Code PC/SC d'une exception Java (« SCARD_E_… » ou « 0x80100027 »), sinon son message. */
    static String code(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("SCARD_[A-Z_]+|0x[0-9A-Fa-f]+").matcher(String.valueOf(t.getMessage()));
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
            default -> "erreur du lecteur";
        };
        return t + " (code " + code + ")";
    }

    /** Lecteurs vus et code du dernier accès, pour le diagnostic. */
    public record Access(String code, List<String> readers) {
    }

    public static Access access() {
        List<String> names = new ArrayList<>();
        for (CardTerminal t : terminals()) {
            names.add(t.getName());
        }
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
        List<String> names = new ArrayList<>();
        for (CardTerminal t : terminals()) {
            names.add(t.getName());
        }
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

    private static boolean present(CardTerminal t) {
        try {
            boolean p = t.isCardPresent();
            presenceCode = "";
            return p;
        } catch (CardException | RuntimeException e) {
            presenceCode = code(e);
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
        List<CardTerminal> all = terminals();
        List<String> names = new ArrayList<>();
        for (CardTerminal t : all) {
            names.add(t.getName());
        }
        if (names.isEmpty()) {
            noReader();
            return false;
        }
        String target = resolve(readerName, names);
        if (!target.equals(readerName)) {
            LOG.info("Lecteur « {} » absent : utilisation de « {} » (lecteurs : {})", readerName, target, names);
        }
        CardTerminal chosen = null;
        for (CardTerminal t : all) {
            if (t.getName().equals(target)) {
                chosen = t;
            }
        }
        if (chosen == null) {
            setLastError("lecteur « " + readerName + " » introuvable (lecteurs vus : " + names + ")");
            return false;
        }
        if (!present(chosen)) {
            for (CardTerminal t : all) {
                if (t != chosen && !t.getName().toUpperCase().contains("SAM") && present(t)) {
                    LOG.info("Carte absente de « {} », trouvée sur « {} » : lecture sur cette interface", chosen.getName(), t.getName());
                    chosen = t;
                    break;
                }
            }
        }
        if (!present(chosen)) {
            // Carte en train d'être posée, ou détection lente du sans contact : on attend un peu avant d'abandonner
            for (int w = 0; w < 8 && !present(chosen); w++) {
                for (CardTerminal t : all) {
                    if (t != chosen && !t.getName().toUpperCase().contains("SAM") && present(t)) {
                        chosen = t;
                        break;
                    }
                }
                if (!present(chosen)) {
                    try {
                        chosen.waitForCardPresent(250);
                    } catch (CardException | RuntimeException ignored) {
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
        try {
            card = chosen.connect("*");
            channel = card.getBasicChannel();
            connectedOn = chosen.getName();
            connectedTerminal = chosen;
            LOG.info("Carte connectée sur « {} » ({})", chosen.getName(), card.getProtocol());
            ReaderDiagnostic.working();
            return true;
        } catch (CardException | RuntimeException e) {
            card = null;
            channel = null;
            setLastError(french(code(e)) + " ; lecteur « " + chosen.getName() + " »");
            return false;
        }
    }

    public boolean SCardReconnect() {
        if (card == null) {
            return false;
        }
        try {
            String name = null;
            for (CardTerminal t : terminals()) {
                if (t.isCardPresent()) {
                    name = t.getName();
                    break;
                }
            }
            return name != null && SCardConnect(name);
        } catch (CardException e) {
            return false;
        }
    }

    public boolean SCardDisconnect() {
        if (card == null) {
            return false;
        }
        try {
            card.disconnect(true);
            return true;
        } catch (CardException | RuntimeException e) {
            return false;
        } finally {
            card = null;
            channel = null;
        }
    }

    /** Interface où la carte est connectée (pour les messages d'erreur). */
    public String where() {
        return connectedOn.isEmpty() ? "non connectée" : "lue sur « " + connectedOn + " »";
    }

    public boolean connected() {
        return channel != null;
    }

    /** ATR de la carte. */
    public boolean SCardStatus(String reader, String[] recvData) {
        recvData[0] = "";
        if (card == null) {
            return false;
        }
        recvData[0] = SerialClass.byteToHexStr(card.getATR().getBytes());
        return true;
    }

    /**
     * Envoie une commande APDU (hexadécimal) ; renvoie le mot d'état SW1SW2 (ex. "9000") et place
     * les données de la réponse dans recvData[0].
     */
    public String ScardCommand(String apdu, String[] recvData) {
        recvData[0] = "";
        if (channel == null) {
            return NOT_CONNECTED;
        }
        apdu = apdu.replace(" ", "").replace("　", "");
        byte[] bytes = SerialClass.strToToHexByte(apdu);
        // Windows (« Carte à puce Plug and Play ») accède parfois à la carte juste après sa pose : la commande échoue
        // (carte réinitialisée ou occupée). On attend un peu, on se reconnecte et on réessaie avant d'abandonner.
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                ResponseAPDU r = channel.transmit(new CommandAPDU(bytes));
                recvData[0] = SerialClass.byteToHexStr(r.getData());
                return String.format("%02X%02X", r.getSW1(), r.getSW2());
            } catch (CardException | RuntimeException e) {
                LOG.warn("Commande carte échouée ({}), essai {} : {}", connectedOn, attempt + 1, french(code(e)));
                if (attempt == 3 || connectedTerminal == null) {
                    setLastError(french(code(e)));
                    return NOT_CONNECTED;
                }
                try {
                    Thread.sleep(300L * (attempt + 1));
                    try {
                        card.disconnect(false);
                    } catch (CardException | RuntimeException ignored) {
                        // carte déjà réinitialisée
                    }
                    card = connectedTerminal.connect("*");
                    channel = card.getBasicChannel();
                } catch (CardException | RuntimeException | InterruptedException e2) {
                    LOG.warn("Reconnexion à la carte impossible : {}", french(code(e2)));
                }
            }
        }
        return NOT_CONNECTED;
    }
}
