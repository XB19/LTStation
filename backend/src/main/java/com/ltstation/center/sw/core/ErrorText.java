package com.ltstation.center.sw.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Explication en français des erreurs techniques (PostgreSQL, réseau, ports série, Java) pour la fenêtre Diagnostic.
 * Le message d'origine reste toujours visible à côté.
 */
public final class ErrorText {

    private static final Map<Pattern, String> RULES = new LinkedHashMap<>();

    private static void rule(String regex, String french) {
        RULES.put(Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.DOTALL), french);
    }

    static {
        // Ports série (pompes, sonde des cuves, afficheurs) : 5 = accès refusé, 2 = port absent
        rule("port (COM\\d+)[^\\n]*erreur Windows 5\\b",
            "Accès refusé au port $1 : un autre programme l'utilise, ou l'autorisation a été retirée. Fermer l'autre programme.");
        rule("port (COM\\d+)[^\\n]*erreur Windows 2\\b", "Port $1 absent : câble ou convertisseur USB débranché, désactivé, ou numéro de port changé.");
        rule("port (COM\\d+)[^\\n]*erreur Windows 87\\b", "Réglage du port $1 refusé par son pilote (vitesse, bits ou parité).");
        rule("Impossible d'ouvrir le port (COM\\d+)", "Le port $1 ne s'ouvre pas : appareil débranché, désactivé ou utilisé par un autre programme.");
        rule("Envoi de .* au Center impossible", "Le Center n'a pas accepté l'envoi : pas de réseau, adresse du Center erronée ou Center arrêté. Les pompes continuent de fonctionner.");
        // Base de données
        rule("password authentication failed for user \"([^\"]+)\"|authentification par mot de passe .*«?\\s*([\\w]+)",
            "Mot de passe de la base de données refusé : il a été changé sur le PC de la station.");
        rule("permission denied for (?:table|relation|sequence|schema|database) ([\\w.]+)|droit refus|must be owner of",
            "Droit retiré ou manquant dans la base de données pour le compte de ce poste.");
        rule("no pg_hba.conf entry|pg_hba", "La station refuse la connexion de ce PC : accès retiré dans pg_hba.conf (relancer site-acces-bureaux.ps1).");
        rule("Connection to ([\\w.:-]+) refused|connexion .*refus", "La base de données ne répond pas ($1) : PostgreSQL arrêté, PC de la station éteint ou VPN coupé.");
        rule("connection attempt failed|Connection timed out|connect timed out|Read timed out|HttpConnectTimeout|HttpTimeout|request timed out",
            "Délai dépassé : le réseau, le VPN ou le PC de la station ne répond pas.");
        rule("Connection is not available|too many connections|remaining connection slots", "Toutes les connexions à la base sont occupées : fermer LCT sur un poste inutilisé, puis réessayer.");
        rule("An I/O error occurred while sending to the backend|terminating connection|connection has been closed|This connection has been closed",
            "Connexion à la base coupée pendant l'opération (réseau ou redémarrage de PostgreSQL). Réessayer.");
        rule("relation \"([^\"]+)\" does not exist|column \"([^\"]+)\" .*does not exist", "Base de données pas à jour : une table ou une colonne manque. Mettre à jour le PC de la station.");
        rule("duplicate key value|violates unique constraint", "Cet enregistrement existe déjà dans la base.");
        rule("violates foreign key constraint", "Enregistrement encore utilisé ailleurs, ou lié à une donnée absente.");
        rule("value too long for type", "Texte trop long pour ce champ.");
        rule("violates not-null constraint", "Une information obligatoire manque.");
        // Réseau
        rule("UnknownHost|UnresolvedAddress|No such host", "Adresse introuvable : pas de réseau, ou adresse du serveur erronée.");
        rule("ConnectException|Connection refused", "Le serveur ne répond pas : il est arrêté, ou un pare-feu bloque la connexion.");
        rule("SSLHandshake|PKIX|certificate", "Certificat de sécurité refusé : vérifier la date du PC et le certificat de la station.");
        rule("Address already in use|Port \\d+ was already in use", "Le port du serveur est déjà utilisé : une autre copie du logiciel est ouverte sur ce PC.");
        // Fichiers et mémoire
        rule("AccessDeniedException|Access is denied|Accès refusé|Permission denied", "Windows refuse l'accès à ce fichier ou à cet appareil : autorisation retirée ou fichier ouvert ailleurs.");
        rule("NoSuchFileException|FileNotFoundException", "Fichier introuvable.");
        rule("No space left|espace insuffisant", "Disque plein.");
        rule("OutOfMemoryError|Java heap space", "Mémoire insuffisante : fermer d'autres programmes et relancer le logiciel.");
        // Java
        rule("NullPointerException|because \".*\" is null|Cannot invoke", "Une donnée attendue manque (fiche incomplète ou réponse vide du serveur).");
        rule("NumberFormatException|For input string", "Un nombre est attendu à cet endroit, la valeur reçue n'en est pas un.");
    }

    private ErrorText() {
    }

    /** Explication française, ou "" si le message est déjà lisible. */
    public static String explain(String technical) {
        if (technical == null || technical.isBlank()) {
            return "";
        }
        for (Map.Entry<Pattern, String> r : RULES.entrySet()) {
            Matcher m = r.getKey().matcher(technical);
            if (m.find()) {
                String out = r.getValue();
                for (int i = 1; i <= Math.min(m.groupCount(), 9); i++) {
                    out = out.replace("$" + i, m.group(i) == null ? "" : m.group(i));
                }
                return out.replace("$1", "").replace(" ()", "");
            }
        }
        return "";
    }
}
