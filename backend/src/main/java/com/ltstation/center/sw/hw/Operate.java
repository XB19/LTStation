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

    private static List<CardTerminal> terminals() {
        try {
            return TerminalFactory.getDefault().terminals().list();
        } catch (CardException | RuntimeException e) {
            return List.of();
        }
    }

    public boolean EstablishContext() {
        try {
            TerminalFactory.getDefault().terminals().list();
            return true;
        } catch (CardException | RuntimeException e) {
            return false;
        }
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

    /** Message d'erreur complété par la cause précise du dernier échec, s'il y en a une. */
    public static String why(String message) {
        String w = lastError;
        // Une cause ancienne (autre opération) n'est jamais rattachée au message en cours
        if (System.currentTimeMillis() - lastErrorAt > 30_000L) {
            w = "";
        }
        return w == null || w.isEmpty() ? message : message + " : " + w;
    }

    private static boolean present(CardTerminal t) {
        try {
            return t.isCardPresent();
        } catch (CardException | RuntimeException e) {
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
            setLastError("aucun lecteur de cartes vu par l'application (pilote, câble USB, ou relancer LTStation après avoir branché le lecteur)");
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
            setLastError("aucune carte détectée : poser la carte à plat sur le dessus du lecteur (lecteurs vus : " + names + ")");
            return false;
        }
        try {
            card = chosen.connect("*");
            channel = card.getBasicChannel();
            connectedOn = chosen.getName();
            connectedTerminal = chosen;
            LOG.info("Carte connectée sur « {} » ({})", chosen.getName(), card.getProtocol());
            return true;
        } catch (CardException | RuntimeException e) {
            card = null;
            channel = null;
            setLastError("connexion à la carte impossible sur « " + chosen.getName() + " » : " + e.getMessage());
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
                LOG.warn("Commande carte échouée ({}), essai {} : {}", connectedOn, attempt + 1, e.getMessage());
                if (attempt == 3 || connectedTerminal == null) {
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
                    LOG.warn("Reconnexion à la carte impossible : {}", e2.getMessage());
                }
            }
        }
        return NOT_CONNECTED;
    }
}
