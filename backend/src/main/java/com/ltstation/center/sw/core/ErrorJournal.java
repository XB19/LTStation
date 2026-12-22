package com.ltstation.center.sw.core;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;
import java.net.InetAddress;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Erreurs de tous les postes, pour la fenêtre Diagnostic des administrateurs. Chaque erreur du journal est gardée en mémoire et
 * enregistrée dans la base Station (table erreur_poste, partagée) : l'administrateur voit aussi celles des autres PC.
 * Base injoignable : les erreurs restent visibles sur ce poste et sont envoyées au retour de la base.
 */
@Component
public class ErrorJournal {

    /** Une erreur ; count = répétitions rapprochées regroupées sur une ligne. */
    public static final class Entry {
        public LocalDateTime at = LocalDateTime.now();
        public String level;
        public String source;
        public String message;
        public String explain = "";
        public String detail = "";
        public String user = "";
        public int count = 1;
        Long id;
        boolean stored;
    }

    private static final int MAX_MEMORY = 500;
    private static final int MAX_PENDING = 1000;
    private static final String WRITER = "erreurs-poste";

    /** Nom du PC, comme Windows l'affiche. */
    public static final String POSTE = host();

    private static final Deque<Entry> MEMORY = new ArrayDeque<>();
    private static final LinkedBlockingQueue<Entry> PENDING = new LinkedBlockingQueue<>(MAX_PENDING);
    private static volatile boolean ready;

    private static String host() {
        String n = System.getenv("COMPUTERNAME");
        try {
            return n != null && !n.isBlank() ? n : InetAddress.getLocalHost().getHostName();
        } catch (java.io.IOException e) {
            return "PC inconnu";
        }
    }

    @PostConstruct
    void start() {
        LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
        AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent e) {
                collect(e);
            }
        };
        appender.setContext(ctx);
        appender.setName("ERREURS");
        appender.start();
        ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(appender);
        Thread t = new Thread(ErrorJournal::store, WRITER);
        t.setDaemon(true);
        t.start();
    }

    private static void collect(ILoggingEvent e) {
        // Les échecs d'écriture de ce journal ne se journalisent pas eux-mêmes
        if (WRITER.equals(e.getThreadName()) || !e.getLevel().isGreaterOrEqual(Level.WARN)) {
            return;
        }
        String logger = e.getLoggerName();
        boolean ours = logger.startsWith("com.ltstation") || !logger.contains(".") || logger.startsWith("legacy.");
        if (!ours && !e.getLevel().isGreaterOrEqual(Level.ERROR)) {
            return;
        }
        String detail = e.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(e.getThrowableProxy());
        add(e.getLevel().isGreaterOrEqual(Level.ERROR) ? "Erreur" : "Avertissement",
            logger.substring(logger.lastIndexOf('.') + 1), e.getFormattedMessage(), detail);
    }

    /** Ajoute une erreur ; la même erreur répétée en moins de 2 minutes augmente seulement son compteur. */
    public static void add(String level, String source, String message, String detail) {
        String text = message == null || message.isBlank() ? firstLine(detail) : message;
        synchronized (MEMORY) {
            for (Entry p : MEMORY) {
                if (p.at.isBefore(LocalDateTime.now().minusMinutes(2))) {
                    break;
                }
                if (p.source.equals(source) && p.message.equals(cut(text, 1000))) {
                    p.count++;
                    p.at = LocalDateTime.now();
                    p.stored = false;
                    PENDING.offer(p);
                    return;
                }
            }
            Entry n = new Entry();
            n.level = level;
            n.source = cut(source, 80);
            n.message = cut(text, 1000);
            n.detail = cut(detail, 8000);
            n.explain = ErrorText.explain(text + "\n" + firstLine(detail) + "\n" + causes(detail));
            n.user = IniInfo.LoginName == null ? "" : IniInfo.LoginName;
            MEMORY.addFirst(n);
            while (MEMORY.size() > MAX_MEMORY) {
                MEMORY.removeLast();
            }
            PENDING.offer(n);
        }
    }

    private static String cut(String s, int max) {
        return s == null ? "" : s.length() > max ? s.substring(0, max) : s;
    }

    private static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("");
    }

    private static String causes(String detail) {
        StringBuilder b = new StringBuilder();
        if (detail != null) {
            detail.lines().filter(l -> l.startsWith("Caused by")).forEach(l -> b.append(l).append('\n'));
        }
        return b.toString();
    }

    // ------------------------------------------------------------ enregistrement dans la base Station

    private static void store() {
        while (true) {
            Entry e = null;
            try {
                e = PENDING.take();
                if (e.stored) {
                    continue;
                }
                write(e);
                e.stored = true;
            } catch (InterruptedException ex) {
                return;
            } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                // Ligne refusée par la base : gardée en mémoire seulement, jamais réessayée
                e.stored = true;
            } catch (RuntimeException ex) {
                // Base injoignable : l'erreur est remise en attente, nouvel essai dans 30 s
                ready = false;
                if (e != null) {
                    PENDING.offer(e);
                }
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    private static void write(Entry e) {
        var jdbc = SW.db().jdbc();
        if (!ready) {
            StationTables.ensure("erreur_poste");
            // 60 jours gardés
            jdbc.update("DELETE FROM erreur_poste WHERE poste = :p AND survenue < now() - interval '60 days'", Map.of("p", POSTE));
            ready = true;
        }
        Map<String, Object> p = new HashMap<>();
        p.put("at", Timestamp.valueOf(e.at));
        p.put("n", e.count);
        if (e.id != null) {
            p.put("id", e.id);
            jdbc.update("UPDATE erreur_poste SET survenue = :at, nombre = :n WHERE id = :id", p);
            return;
        }
        p.put("poste", POSTE);
        p.put("bureau", IniInfo.PosteBureau);
        p.put("user", e.user);
        p.put("level", e.level);
        p.put("source", e.source);
        p.put("message", e.message.replace("\0", ""));
        p.put("explain", e.explain);
        p.put("detail", e.detail.replace("\0", ""));
        e.id = jdbc.queryForObject("INSERT INTO erreur_poste (survenue, poste, poste_bureau, utilisateur, niveau, origine, message, explication, detail, "
            + "nombre) VALUES (:at, :poste, :bureau, :user, :level, :source, :message, :explain, :detail, :n) RETURNING id", p, Long.class);
    }

    // ------------------------------------------------------------ lecture (fenêtre Diagnostic)

    /** Erreurs les plus récentes d'abord ; poste "" = tous. Les erreurs pas encore enregistrées sont celles de ce poste. */
    public static List<Map<String, Object>> list(String poste, String level, String search, int days) {
        List<Map<String, Object>> out = new ArrayList<>();
        String q = search == null ? "" : search.trim();
        synchronized (MEMORY) {
            for (Entry e : MEMORY) {
                boolean match = (poste.isEmpty() || poste.equals(POSTE)) && (level.isEmpty() || level.equals(e.level))
                    && (q.isEmpty() || (e.message + " " + e.explain + " " + e.source + " " + e.user).toLowerCase().contains(q.toLowerCase()));
                if (e.id == null && match) {
                    Map<String, Object> m = new HashMap<>();
                    m.put("survenue", Timestamp.valueOf(e.at));
                    m.put("poste", POSTE);
                    m.put("utilisateur", e.user);
                    m.put("niveau", e.level);
                    m.put("origine", e.source);
                    m.put("message", e.message);
                    m.put("explication", e.explain);
                    m.put("detail", e.detail);
                    m.put("nombre", e.count);
                    out.add(m);
                }
            }
        }
        StationTables.ensure("erreur_poste");
        Map<String, Object> p = new HashMap<>();
        p.put("poste", poste);
        p.put("level", level);
        p.put("q", q);
        p.put("like", "%" + q + "%");
        p.put("days", days);
        out.addAll(SW.db().jdbc().queryForList("SELECT * FROM erreur_poste WHERE survenue > now() - make_interval(days => :days) "
            + "AND (:poste = '' OR poste = :poste) AND (:level = '' OR niveau = :level) AND (:q = '' OR message ILIKE :like OR explication ILIKE :like "
            + "OR origine ILIKE :like OR utilisateur ILIKE :like) ORDER BY survenue DESC LIMIT 500", p));
        return out;
    }

    /** PC qui ont envoyé au moins une erreur. */
    public static List<String> postes() {
        StationTables.ensure("erreur_poste");
        return SW.db().jdbc().queryForList("SELECT DISTINCT poste FROM erreur_poste ORDER BY 1", Map.of(), String.class);
    }
}
