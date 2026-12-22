package com.ltstation.center.sw.hw;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.smartcardio.Card;
import javax.smartcardio.CardException;
import javax.smartcardio.CardTerminal;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;
import javax.smartcardio.TerminalFactory;

/**
 * Processus séparé qui parle au lecteur PC/SC (lancé et surveillé par {@link ReaderLink}). Un pilote bloqué ne se débloque qu'en
 * arrêtant le processus : ici c'est celui-ci qui est relancé, pas le logiciel. Une commande par ligne, champs séparés par des
 * tabulations, une réponse par ligne : « ok … » ou « err code ».
 *   ping | list | present nom | wait ms nom | connect id nom | send id apdu | close id reset
 * Cette classe est lancée seule (sans Spring ni les autres classes du logiciel) : JDK uniquement, aucune classe interne.
 */
public final class ReaderWorker {

    private static final Map<String, Card> CARDS = new ConcurrentHashMap<>();

    private ReaderWorker() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("sun.security.smartcardio.t0GetResponse", "true");
        System.setProperty("sun.security.smartcardio.t1GetResponse", "true");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        // Fin de l'entrée = logiciel fermé : le processus s'arrête aussi
        for (String line = in.readLine(); line != null; line = in.readLine()) {
            out.println(exec(line));
        }
        System.exit(0);
    }

    static String exec(String line) {
        String[] p = line.split("\t", -1);
        try {
            switch (p[0]) {
                case "ping":
                    return "ok";
                case "list": {
                    StringBuilder b = new StringBuilder("ok");
                    for (CardTerminal t : TerminalFactory.getInstance("PC/SC", null).terminals().list()) {
                        b.append('\t').append(t.getName());
                    }
                    return b.toString();
                }
                case "present":
                    return "ok\t" + terminal(p[1]).isCardPresent();
                case "wait":
                    return "ok\t" + terminal(p[2]).waitForCardPresent(Long.parseLong(p[1]));
                case "connect": {
                    Card c = terminal(p[2]).connect("*");
                    CARDS.put(p[1], c);
                    return "ok\t" + c.getProtocol() + "\t" + HexFormat.of().withUpperCase().formatHex(c.getATR().getBytes());
                }
                case "send": {
                    Card c = CARDS.get(p[1]);
                    if (c == null) {
                        return "err\tSCARD_E_INVALID_HANDLE";
                    }
                    ResponseAPDU r = c.getBasicChannel().transmit(new CommandAPDU(HexFormat.of().parseHex(p[2])));
                    return String.format("ok\t%02X%02X\t", r.getSW1(), r.getSW2()) + HexFormat.of().withUpperCase().formatHex(r.getData());
                }
                case "close": {
                    Card c = CARDS.remove(p[1]);
                    if (c != null) {
                        c.disconnect(Boolean.parseBoolean(p[2]));
                    }
                    return "ok";
                }
                default:
                    return "err\tcommande inconnue";
            }
        } catch (Exception e) {
            // Messages de toute la chaîne : le code SCARD_… est souvent dans la cause
            StringBuilder b = new StringBuilder();
            for (Throwable t = e; t != null; t = t.getCause()) {
                b.append(t.getMessage()).append(' ');
            }
            return "err\t" + b.toString().replaceAll("[\\t\\r\\n]", " ").trim();
        }
    }

    private static CardTerminal terminal(String name) throws Exception {
        for (CardTerminal t : TerminalFactory.getInstance("PC/SC", null).terminals().list()) {
            if (t.getName().equals(name)) {
                return t;
            }
        }
        throw new CardException("SCARD_E_READER_UNAVAILABLE");
    }
}
