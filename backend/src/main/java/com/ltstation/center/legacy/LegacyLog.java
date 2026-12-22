package com.ltstation.center.legacy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Journal texte de l'original (classe Log : un dossier Log/&lt;nom&gt; avec un fichier par jour).
 * Les fichiers sont écrits sous ./logs/&lt;nom&gt;/ ; les messages passent aussi par SLF4J.
 */
public class LegacyLog {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static volatile Path root = Path.of("logs");

    private final String name;
    private final Logger log;

    public LegacyLog(String name) {
        this.name = name;
        this.log = LoggerFactory.getLogger("legacy." + name);
    }

    public static void setRoot(Path dir) {
        root = dir;
    }

    private static final java.util.regex.Pattern FAILURE = java.util.regex.Pattern.compile("error|failed|exception|échec|impossible", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Libellés anglais de l'original, traduits pour la fenêtre Diagnostic. */
    private static final String[][] FRENCH = {
        {"Message Send", "Envoi de message"},
        {"EFD Registration Receive Error", "Réponse du boîtier fiscal en erreur"},
        {"EFD Registration Error", "Enregistrement du boîtier fiscal en erreur"},
        {"EFD Report Error", "Rapport du boîtier fiscal en erreur"},
        {"EFD Thread Error", "Boîtier fiscal en erreur"},
        {"EFD Error", "Boîtier fiscal en erreur"},
        {"DowloadTankCable Error", "Table de jaugeage non reçue"},
        {"Load Error：", "Ouverture de la station en erreur : "},
        {"Transaction Tank Deal Error", "Mise à jour des cuves après une vente impossible"},
        {"Transaction Upload Error", "Envoi des transactions au Center impossible"},
        {"Transaction Error", "Transactions refusées par le Center"},
        {"Upload TankStatue Error", "Envoi de l'état des cuves au Center impossible"},
        {"Card Info Error", "Lecture des informations de carte en erreur"},
        {"DowloadCmdError", "Commande du Center non reçue"},
        {"TankWatch Error", "Surveillance des cuves en erreur"},
        {"FoRan Upload Error", "Envoi FoRan en erreur"},
        {"FoRanCyDetialDowload Error", "Réception FoRan en erreur"},
        {"Old Oil Insert Error", "Ancienne transaction non enregistrée : "},
        {"Oil Insert Error", "Transaction non enregistrée : "},
        {"PreSet Error", "Préréglage de la pompe en erreur"},
        {"App Error", "Commande de l'application en erreur"},
        {"Init Error", "Initialisation en erreur"},
        {"Cmd Insert Error", "Commande non enregistrée"},
        {"Insert Error", "Enregistrement impossible"},
        {"Print Error", "Impression en erreur"},
        {"Port Open Failed", "Le port ne s'ouvre pas"},
        {"TCP Start Error", "Démarrage du réseau en erreur"},
        {"UserProcessing Error", "Traitement en erreur"}};

    private static String french(String text) {
        for (String[] f : FRENCH) {
            if (text.contains(f[0])) {
                return text.replace(f[0], f[1]);
            }
        }
        return text.startsWith("Error:") ? "Erreur : " + text.substring(6) : text;
    }

    public synchronized void writeLog(String text) {
        // Pannes des équipements (port d'une pompe, sonde…) : visibles aussi dans la fenêtre Diagnostic
        if (text != null && FAILURE.matcher(text).find() && !text.stripTrailing().endsWith("Error:")) {
            log.warn(french(text));
        } else {
            log.debug(text);
        }
        LocalDateTime now = LocalDateTime.now();
        Path dir = root.resolve(name);
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(now.format(DAY) + ".txt"), now.format(TIME) + "  " + text + System.lineSeparator(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.warn("Écriture du journal impossible : {}", e.getMessage());
        }
    }
}
