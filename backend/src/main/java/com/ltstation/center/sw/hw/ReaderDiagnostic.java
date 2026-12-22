package com.ltstation.center.sw.hw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ltstation.center.sw.core.ErrorJournal;
import com.ltstation.center.sw.core.IniInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Diagnostic du lecteur de cartes : demande à Windows ce qui bloque (service arrêté ou désactivé, lecteur débranché, désactivé ou
 * sans pilote, stratégie de sécurité, session à distance…) et compare avec l'état enregistré la dernière fois que le lecteur
 * fonctionnait. Une autorisation retirée entre-temps apparaît ainsi clairement, avec sa date et son auteur si Windows les donne.
 * Lecture seule : aucun réglage n'est modifié.
 */
public final class ReaderDiagnostic {

    public enum Level { OK, INFO, ATTENTION, ERREUR }

    /** Un point contrôlé : constat, puis ce qu'il faut faire ("" si rien). */
    public record Check(Level level, String title, String finding, String action) {
    }

    private static final Logger LOG = LoggerFactory.getLogger("Lecteur");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private static String cachedCause = "";
    private static long cachedAt;
    private static volatile boolean referenceDone;

    private ReaderDiagnostic() {
    }

    // ------------------------------------------------------------ interrogation de Windows

    static JsonNode windows(boolean quick) throws IOException {
        Path script = Files.createTempFile("lct-lecteur", ".ps1");
        try {
            try (InputStream in = ReaderDiagnostic.class.getResourceAsStream("/station/diagnostic-lecteur.ps1")) {
                Files.write(script, in.readAllBytes());
            }
            // ScriptBlock::Create : fonctionne même si une stratégie interdit les fichiers .ps1
            String cmd = "& ([ScriptBlock]::Create([IO.File]::ReadAllText('" + script.toString().replace("'", "''") + "')))" + (quick ? " rapide" : "");
            Path out = Files.createTempFile("lct-lecteur", ".json");
            try {
                Process p = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", cmd)
                    .redirectOutput(out.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                p.getOutputStream().close();
                if (!p.waitFor(quick ? 12 : 60, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    throw new IOException("Windows n'a pas répondu à temps");
                }
                String json = Files.readString(out, StandardCharsets.UTF_8).replace("\uFEFF", "").trim();
                if (json.isEmpty()) {
                    throw new IOException("PowerShell est bloqué sur ce PC : l'état de Windows ne peut pas être lu");
                }
                return JSON.readTree(json);
            } finally {
                Files.deleteIfExists(out);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("diagnostic interrompu");
        } finally {
            Files.deleteIfExists(script);
        }
    }

    // ------------------------------------------------------------ état de référence (dernière fois que le lecteur fonctionnait)

    private static Path referenceFile() {
        Path dir = IniInfo.FILE == null ? Path.of("station") : IniInfo.FILE.toAbsolutePath().getParent();
        return dir.resolve("lecteur-reference.json");
    }

    /** Réglages comparés : clé lisible → valeur. */
    static Map<String, String> settings(JsonNode w) {
        Map<String, String> s = new TreeMap<>();
        s.put("Démarrage du service « Cartes à puce »", start(w.path("scard").path("start").asText("")));
        s.put("Autorisations du service « Cartes à puce »", w.path("scard").path("acl").asText(""));
        s.put("Démarrage du service « Énumération des lecteurs »", start(w.path("enum").path("start").asText("")));
        s.put("Autorisations de la classe « Lecteurs de cartes »", w.path("classSecurity").asText(""));
        s.put("Filtres installés sur les lecteurs de cartes", w.path("classFilters").asText(""));
        s.put("Option Windows « Carte à puce Plug and Play »", w.path("scpnp").asText(""));
        w.path("policies").fields().forEachRemaining(e -> s.put("Stratégie " + e.getKey(), e.getValue().asText()));
        for (JsonNode d : items(w, "devices")) {
            s.put("Lecteur « " + d.path("name").asText() + " »", problem(d.path("code").asInt()));
            if (!d.path("filters").asText("").isEmpty()) {
                s.put("Filtres du lecteur « " + d.path("name").asText() + " »", d.path("filters").asText());
            }
        }
        return s;
    }

    /** Le lecteur vient de fonctionner : son état est enregistré une fois par lancement, en arrière-plan. */
    static void working() {
        if (referenceDone) {
            return;
        }
        referenceDone = true;
        Thread t = new Thread(() -> {
            try {
                JsonNode w = windows(true);
                Map<String, String> now = settings(w);
                Reference old = reference();
                if (old != null) {
                    List<String> diff = differences(old.settings(), now);
                    if (!diff.isEmpty()) {
                        LOG.warn("Réglages de Windows modifiés depuis le {} (le lecteur fonctionne) : {}", old.at(), String.join(" ; ", diff));
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("date", LocalDateTime.now().format(MINUTE));
                out.put("reglages", now);
                Files.createDirectories(referenceFile().getParent());
                Files.writeString(referenceFile(), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out));
            } catch (IOException | RuntimeException e) {
                referenceDone = false;
                LOG.info("État de référence du lecteur non enregistré : {}", e.getMessage());
            }
        }, "lecteur-reference");
        t.setDaemon(true);
        t.start();
    }

    record Reference(String at, Map<String, String> settings) {
    }

    private static Reference reference() {
        try {
            JsonNode n = JSON.readTree(Files.readString(referenceFile()));
            Map<String, String> s = new TreeMap<>();
            n.path("reglages").fields().forEachRemaining(e -> s.put(e.getKey(), e.getValue().asText()));
            return new Reference(n.path("date").asText(), s);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Réglages qui ont changé, en phrases. */
    static List<String> differences(Map<String, String> before, Map<String, String> now) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> b : before.entrySet()) {
            String a = now.get(b.getKey());
            if (b.getValue().equals(a)) {
                continue;
            }
            if (a == null) {
                out.add(b.getKey() + " : " + (b.getKey().startsWith("Lecteur ") ? "n'est plus branché ou n'est plus reconnu" : "supprimé"));
            } else if (b.getKey().startsWith("Autorisations")) {
                out.add(b.getKey() + " : " + (a.isEmpty() ? "retirées" : removedRights(b.getValue(), a)));
            } else {
                out.add(b.getKey() + " : « " + show(b.getValue()) + " » devenu « " + show(a) + " »");
            }
        }
        for (Map.Entry<String, String> a : now.entrySet()) {
            if (!before.containsKey(a.getKey()) && !a.getKey().startsWith("Lecteur ")) {
                out.add(a.getKey() + " : ajouté (« " + show(a.getValue()) + " »)");
            }
        }
        return out;
    }

    private static String show(String v) {
        return v.isEmpty() ? "non défini" : v;
    }

    /** Comptes Windows qui ont perdu leurs droits entre deux descripteurs de sécurité SDDL. */
    static String removedRights(String before, String after) {
        List<String> lost = new ArrayList<>();
        for (Map.Entry<String, String> who : Map.of("IU", "utilisateurs connectés", "BA", "administrateurs", "SY", "système", "BU", "utilisateurs",
            "AU", "utilisateurs authentifiés", "WD", "tout le monde", "SU", "services").entrySet()) {
            String token = ";;;" + who.getKey() + ")";
            if (before.contains(token) && !after.contains(token)) {
                lost.add(who.getValue());
            }
        }
        if (!lost.isEmpty()) {
            return "accès RETIRÉ aux " + String.join(", ", lost.stream().sorted().toList());
        }
        return after.contains("(D;") && !before.contains("(D;") ? "une INTERDICTION a été ajoutée" : "modifiées";
    }

    // ------------------------------------------------------------ analyse

    /** Liste d'éléments : PowerShell rend l'élément seul, sans tableau, quand il n'y en a qu'un. */
    private static List<JsonNode> items(JsonNode w, String key) {
        JsonNode n = w.path(key);
        List<JsonNode> out = new ArrayList<>();
        if (n.isArray()) {
            n.forEach(out::add);
        } else if (!n.isMissingNode() && !n.isNull() && !(n.isObject() && n.isEmpty())) {
            out.add(n);
        }
        return out;
    }

    private static String start(String s) {
        return switch (s) {
            case "Automatic" -> "automatique";
            case "Manual" -> "manuel";
            case "Disabled" -> "désactivé";
            default -> s;
        };
    }

    private static String problem(int code) {
        return switch (code) {
            case 0 -> "prêt";
            case 22 -> "désactivé";
            case 28, 1 -> "sans pilote";
            case 10, 31, 43 -> "en panne (code " + code + ")";
            case 39, 52 -> "pilote bloqué ou abîmé (code " + code + ")";
            case 48 -> "pilote interdit par Windows";
            default -> "en erreur (code " + code + ")";
        };
    }

    /** Points contrôlés, du plus grave au moins grave. pcsc = code PC/SC du dernier accès ("" si réussi), readers = lecteurs vus. */
    static List<Check> analyse(JsonNode w, String pcsc, List<String> readers, Reference ref) {
        List<Check> out = new ArrayList<>();
        JsonNode sc = w.path("scard");
        boolean blocked = false;
        if (sc.isNull() || sc.isMissingNode()) {
            blocked = true;
            out.add(new Check(Level.ERREUR, "Service Windows « Cartes à puce »", "Le service n'existe plus sur ce PC : il a été supprimé.",
                "Restaurer le service Windows « Cartes à puce » (SCardSvr), au besoin avec l'administrateur du PC."));
        } else if ("Disabled".equals(sc.path("start").asText())) {
            blocked = true;
            out.add(new Check(Level.ERREUR, "Service Windows « Cartes à puce »", "Le service est DÉSACTIVÉ" + lastChange(w, "SCardSvr") + ". Aucun logiciel ne peut lire de carte.",
                "Services Windows > « Carte à puce » > Type de démarrage : Automatique > Démarrer (droits administrateur)."));
        } else if (!sc.path("acl").asText("").isEmpty() && !sc.path("acl").asText().contains(";;;IU)") && !sc.path("acl").asText().contains(";;;BU)")
            && !sc.path("acl").asText().contains(";;;AU)") && !sc.path("acl").asText().contains(";;;WD)")) {
            blocked = true;
            out.add(new Check(Level.ERREUR, "Autorisation du service « Cartes à puce »", "L'autorisation des utilisateurs a été RETIRÉE sur le service : le logiciel n'a plus accès au lecteur.",
                "Un administrateur doit rendre l'accès aux utilisateurs connectés sur le service SCardSvr."));
        }
        if (w.path("remote").asBoolean()) {
            blocked = true;
            out.add(new Check(Level.ERREUR, "Session à distance", "Le logiciel est ouvert dans une session Bureau à distance : Windows y cache les lecteurs branchés sur ce PC.",
                "Ouvrir le logiciel directement sur le PC, ou utiliser un autre outil de prise en main (AnyDesk, TeamViewer)."));
        }
        // Lecteurs vus par Windows
        int ready = 0;
        int acs = 0;
        for (JsonNode d : items(w, "devices")) {
            int code = d.path("code").asInt();
            String name = d.path("name").asText().isEmpty() ? "Lecteur ACS" : d.path("name").asText();
            acs++;
            if (code == 0) {
                ready++;
                continue;
            }
            blocked = true;
            out.add(switch (code) {
                case 22 -> new Check(Level.ERREUR, name, "Le lecteur est DÉSACTIVÉ dans le Gestionnaire de périphériques : quelqu'un, ou un programme, l'a désactivé.",
                    "Gestionnaire de périphériques > Lecteurs de cartes à puce > clic droit > Activer l'appareil.");
                case 28, 1 -> new Check(Level.ERREUR, name, "Le lecteur est branché mais n'a PAS DE PILOTE.", "Installer le pilote ACS (ACR1281U, PC/SC Driver).");
                case 48 -> new Check(Level.ERREUR, name, "Windows INTERDIT le pilote du lecteur (logiciel de sécurité ou stratégie).", "Demander à l'administrateur du PC d'autoriser le pilote ACS.");
                default -> new Check(Level.ERREUR, name, "Le lecteur est " + problem(code) + ".", "Le débrancher, le rebrancher sur une autre prise USB, puis réinstaller le pilote ACS.");
            });
        }
        // Stratégies qui bloquent l'installation ou l'accès aux appareils
        List<String> deny = new ArrayList<>();
        w.path("policies").fields().forEachRemaining(e -> {
            String k = e.getKey().substring(e.getKey().lastIndexOf('\\') + 1);
            if (k.startsWith("Deny") && !"0".equals(e.getValue().asText())) {
                deny.add(k);
            }
        });
        if (!deny.isEmpty()) {
            out.add(new Check(blocked || ready == 0 ? Level.ERREUR : Level.ATTENTION, "Stratégie de sécurité Windows",
                "Une stratégie INTERDIT des appareils USB sur ce PC (" + String.join(", ", deny) + "). Elle a été posée par un administrateur ou un logiciel de sécurité.",
                "Demander à l'administrateur du PC d'autoriser le lecteur ACS (USB\\VID_072F)."));
            blocked = blocked || ready == 0;
        }
        if (acs == 0 && !blocked) {
            boolean known = !items(w, "known").isEmpty();
            blocked = true;
            out.add(new Check(Level.ERREUR, "Lecteur de cartes", known ? "Aucun lecteur n'est branché, alors qu'un lecteur ACS a déjà fonctionné sur ce PC."
                : "Aucun lecteur de cartes n'est branché sur ce PC.", "Brancher le lecteur ACS sur une prise USB du PC (sans multiprise USB), attendre 10 secondes, puis réessayer."));
        }
        // Lecteur prêt pour Windows, refusé au logiciel
        if (!pcsc.isEmpty() && !blocked) {
            blocked = true;
            out.add(new Check(Level.ERREUR, "Accès du logiciel au lecteur", Operate.french(pcsc),
                Operate.accessRemoved(pcsc) ? "Vérifier que rien n'a été retiré à ce compte Windows (" + w.path("account").asText() + "), puis redémarrer le PC."
                    : "Débrancher puis rebrancher le lecteur ; si cela continue, redémarrer le PC."));
        }
        // Changements depuis la dernière fois que le lecteur fonctionnait
        if (ref != null) {
            List<String> diff = differences(ref.settings(), settings(w));
            if (diff.isEmpty()) {
                out.add(new Check(Level.INFO, "Changements depuis le " + ref.at(), "Aucun réglage de Windows n'a changé depuis la dernière fois que le lecteur fonctionnait.", ""));
            }
            for (String d : diff) {
                out.add(new Check(blocked ? Level.ERREUR : Level.ATTENTION, "CHANGEMENT depuis le " + ref.at(), d + ".",
                    "Le lecteur fonctionnait avant ce changement : demander qui l'a fait, et le remettre comme avant."));
            }
        } else {
            out.add(new Check(Level.INFO, "Comparaison", "Le lecteur n'a pas encore fonctionné depuis cette version : aucun état précédent à comparer.", ""));
        }
        for (JsonNode c : items(w, "serviceChanges")) {
            out.add(new Check(Level.INFO, "Historique de Windows", "Le " + c.path("at").asText() + ", le service " + c.path("service").asText() + " est passé de « "
                + c.path("from").asText() + " » à « " + c.path("to").asText() + " » (par " + by(c) + ").", ""));
        }
        for (JsonNode c : items(w, "pnp")) {
            out.add(new Check(Level.INFO, "Historique de Windows", "Le " + c.path("at").asText() + ", Windows a signalé un problème ou un retrait du lecteur (événement "
                + c.path("id").asInt() + ").", ""));
        }
        // Programmes qui peuvent occuper la carte
        List<String> others = new ArrayList<>();
        for (JsonNode u : items(w, "winscard")) {
            String n = u.path("name").asText();
            if (!n.isEmpty() && !n.equalsIgnoreCase("java.exe") && !n.equalsIgnoreCase("svchost.exe") && !others.contains(n)) {
                others.add(n);
            }
        }
        if (!others.isEmpty()) {
            out.add(new Check(Level.ATTENTION, "Autres programmes", "Ces programmes peuvent aussi utiliser le lecteur et gêner la lecture : " + String.join(", ", others) + ".",
                "Les fermer si les lectures échouent par moments."));
        }
        if ("Running".equals(w.path("certprop").path("status").asText())) {
            out.add(new Check(Level.ATTENTION, "Propagation du certificat", "Ce service de Windows lit chaque carte posée et peut l'occuper pendant une seconde.",
                "Facultatif : mettre le service « Propagation du certificat » sur Manuel et l'arrêter."));
        }
        for (JsonNode i : items(w, "installed")) {
            out.add(new Check(Level.INFO, "Service installé récemment", i.path("name").asText() + ", le " + i.path("at").asText() + " (par " + by(i) + ")", ""));
        }
        for (JsonNode o : items(w, "other")) {
            out.add(new Check(Level.INFO, o.path("name").asText(), "Ce lecteur est branché, mais il n'est pas compatible avec le logiciel : il sert au contrôle d'accès (badges).",
                "Poser les cartes de carburant sur le lecteur ACS."));
        }
        if (!blocked) {
            out.add(0, new Check(Level.OK, "Lecteur de cartes", readers.isEmpty() ? "Windows voit le lecteur." : "Le logiciel voit : " + String.join(", ", readers) + ".", ""));
        }
        out.sort((a, b) -> rank(a.level()) - rank(b.level()));
        return out;
    }

    private static int rank(Level l) {
        return switch (l) {
            case ERREUR -> 0;
            case OK -> 1;
            case ATTENTION -> 2;
            case INFO -> 3;
        };
    }

    private static String by(JsonNode c) {
        String b = c.path("by").asText("");
        return b.isEmpty() ? "auteur inconnu" : b;
    }

    private static String lastChange(JsonNode w, String service) {
        for (JsonNode c : items(w, "serviceChanges")) {
            if (service.equals(c.path("service").asText())) {
                return " (changé le " + c.path("at").asText() + " par " + by(c) + ")";
            }
        }
        return "";
    }

    // ------------------------------------------------------------ utilisation

    /** Diagnostic complet (fenêtre Diagnostic). */
    public static List<Check> full() {
        Operate.Access a = Operate.access();
        try {
            return analyse(windows(false), a.code(), a.readers(), reference());
        } catch (IOException | RuntimeException e) {
            List<Check> out = new ArrayList<>();
            out.add(new Check(Level.ERREUR, "État de Windows", "Lecture impossible : " + e.getMessage(), "Lancer le logiciel avec un compte Windows normal, ou demander à l'administrateur du PC."));
            if (!a.code().isEmpty()) {
                out.add(new Check(Level.ERREUR, "Accès du logiciel au lecteur", Operate.french(a.code()), ""));
            }
            return out;
        }
    }

    /** Cause en une phrase pour le message à l'écran ; "" si Windows ne donne rien. Gardée 20 s (les écrans réessaient en boucle). */
    static synchronized String cause(String pcsc) {
        if (System.currentTimeMillis() - cachedAt < 20_000) {
            return cachedCause;
        }
        String c = "";
        try {
            List<Check> checks = analyse(windows(true), pcsc, List.of(), reference());
            StringBuilder b = new StringBuilder();
            for (Check k : checks) {
                if (k.level() == Level.ERREUR && b.length() < 400) {
                    b.append(b.length() == 0 ? "" : "\n").append(k.title().startsWith("CHANGEMENT") ? k.title() + " : " + k.finding() : k.finding()
                        + (k.action().isEmpty() ? "" : " " + k.action()));
                }
            }
            c = b.toString();
            if (!c.isEmpty()) {
                ErrorJournal.add("Erreur", "Lecteur de cartes", c, "");
            }
        } catch (IOException | RuntimeException e) {
            LOG.info("Diagnostic rapide du lecteur impossible : {}", e.getMessage());
        }
        cachedCause = c;
        cachedAt = System.currentTimeMillis();
        return c;
    }
}
