package com.ltstation.center.sw.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.io.ClassPathResource;

/**
 * Tables propres à LTStation dans la base Station (database/station/schema_extra.sql), créées au premier usage par le PC de la
 * station. Un poste de bureau ne les crée jamais : il n'en serait pas propriétaire avec les bons droits.
 */
public final class StationTables {

    private static final Set<String> READY = ConcurrentHashMap.newKeySet();

    private StationTables() {
    }

    public static boolean exists(String table) {
        if (READY.contains(table)) {
            return true;
        }
        Boolean found = SW.db().jdbc().queryForObject("SELECT to_regclass(:t) IS NOT NULL", Map.of("t", "public." + table), Boolean.class);
        if (Boolean.TRUE.equals(found)) {
            READY.add(table);
            return true;
        }
        return false;
    }

    public static void ensure(String table) {
        if (exists(table)) {
            return;
        }
        if (IniInfo.PosteBureau) {
            throw new IllegalStateException("Le PC de la station doit d'abord être mis à jour (table « " + table + " » absente)");
        }
        synchronized (StationTables.class) {
            try (InputStream in = new ClassPathResource("station/db/schema_extra.sql").getInputStream()) {
                SW.db().jdbc().getJdbcTemplate().execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IllegalStateException("Tables de la station introuvables : " + e.getMessage());
            }
        }
        READY.add(table);
    }
}
