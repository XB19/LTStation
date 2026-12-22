package com.ltstation.center.sw.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * État en direct de la station pour les postes de bureau (table station_direct, une ligne). Le PC de la station l'écrit toutes les
 * 2 secondes ; les bureaux le lisent par la base, déjà ouverte à travers le VPN : aucun autre port ni service.
 */
public final class LiveState {

    private static final Logger LOG = LoggerFactory.getLogger("Bureaux");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** Au-delà, la station est considérée comme injoignable et les tuiles l'affichent. */
    private static final int STALE_SECONDS = 15;

    public static final Map<String, Map<String, Object>> OFFLINE = Map.of("FuelType", Map.of("Text", "Station injoignable", "BackColor", "Firebrick"));

    private static String sent = "";
    private static long sentAt;
    private static boolean sendFailed;

    private static volatile Map<String, Object> state = Map.of();
    private static volatile double age = -1;
    private static volatile long readAt;
    private static volatile String problem = "";

    private LiveState() {
    }

    // ------------------------------------------------------------ PC de la station

    /** Écrit l'état s'il a changé, sinon seulement un signe de vie toutes les 6 secondes. */
    public static void send(Map<String, Object> nozzles, String shift, String error) {
        try {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("poste", ErrorJournal.POSTE);
            s.put("shift", shift);
            s.put("error", error);
            s.put("nozzles", nozzles);
            String json = JSON.writeValueAsString(s);
            boolean changed = !json.equals(sent);
            if (!changed && System.currentTimeMillis() - sentAt < 6000) {
                return;
            }
            StationTables.ensure("station_direct");
            SW.db().jdbc().update("INSERT INTO station_direct (id, contenu, envoye) VALUES (1, :c, now()) "
                + "ON CONFLICT (id) DO UPDATE SET contenu = EXCLUDED.contenu, envoye = EXCLUDED.envoye", Map.of("c", json));
            sent = json;
            sentAt = System.currentTimeMillis();
            sendFailed = false;
        } catch (JsonProcessingException | RuntimeException e) {
            if (!sendFailed) {
                sendFailed = true;
                LOG.warn("Envoi de l'état de la station aux bureaux impossible : {}", e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------ poste de bureau

    /** Lit l'état ; l'âge est calculé par la base (les horloges des PC peuvent différer). Vrai si un état récent a été lu. */
    public static boolean receive() {
        if (!StationTables.exists("station_direct")) {
            problem = "le PC de la station doit être mis à jour";
            age = -1;
            readAt = System.currentTimeMillis();
            return false;
        }
        List<Map<String, Object>> rows = SW.db().jdbc().queryForList(
            "SELECT contenu, extract(epoch FROM now() - envoye) AS age FROM station_direct WHERE id = 1", Map.of());
        readAt = System.currentTimeMillis();
        if (rows.isEmpty()) {
            problem = "la station n'a encore rien envoyé";
            age = -1;
            return false;
        }
        try {
            state = JSON.readValue(String.valueOf(rows.get(0).get("contenu")), new TypeReference<Map<String, Object>>() { });
        } catch (JsonProcessingException e) {
            problem = "état de la station illisible";
            age = -1;
            return false;
        }
        age = ((Number) rows.get(0).get("age")).doubleValue();
        problem = "";
        return fresh();
    }

    public static void failed(RuntimeException e) {
        if (problem.isEmpty()) {
            LOG.warn("État de la station illisible depuis ce poste : {}", e.getMessage());
        }
        problem = "la base de la station ne répond pas (VPN ou PC de la station éteint)";
        age = -1;
    }

    public static boolean fresh() {
        return problem.isEmpty() && age >= 0 && age < STALE_SECONDS && System.currentTimeMillis() - readAt < STALE_SECONDS * 1000L;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Map<String, Object>> nozzle(int id) {
        return state.get("nozzles") instanceof Map<?, ?> m ? (Map<String, Map<String, Object>>) m.get(String.valueOf(id)) : null;
    }

    public static String text(String key) {
        Object v = fresh() ? state.get(key) : null;
        return v == null ? "" : v.toString();
    }

    /** Barre du bas du poste de bureau. */
    public static String label() {
        if (fresh()) {
            return "Poste de bureau : station en direct, reçu à " + LocalTime.now().minusSeconds(Math.round(age)).format(TIME);
        }
        if (!problem.isEmpty()) {
            return "Poste de bureau : " + problem;
        }
        return age < 0 ? "Poste de bureau : attente de la station…" : "Poste de bureau : la station n'envoie plus rien depuis " + duration(Math.round(age));
    }

    private static String duration(long s) {
        return s < 120 ? s + " secondes" : s < 7200 ? s / 60 + " minutes" : s / 3600 + " heures";
    }
}
