package com.ltstation.center.sw.hw;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** État du lecteur affiché en haut du logiciel, relance automatique, et boutons « Réinitialiser » / « Réparer ». */
public final class ReaderStatus {

    private static final Logger LOG = LoggerFactory.getLogger(ReaderStatus.class);

    /** state : PRET, CARTE, ABSENT ou BLOQUE. */
    public record State(String state, String text, int restarts) {
    }

    private static State last = new State("ABSENT", "", 0);
    private static long checkedAt;
    private static long resetAt;
    private static long pause = 3_000;

    private ReaderStatus() {
    }

    /** Dernier état ; revérifié au plus toutes les 2 secondes, jamais pendant une opération sur une carte. */
    public static synchronized State get() {
        long now = System.currentTimeMillis();
        if (now - checkedAt > 2_000) {
            State s = check(false);
            if (s != null) {
                if (!s.state().equals(last.state()) && !("CARTE".equals(s.state()) || "CARTE".equals(last.state()) && "PRET".equals(s.state()))) {
                    LOG.info("Lecteur de cartes : {}", s.text());
                }
                last = s;
            }
            checkedAt = System.currentTimeMillis();
        }
        return last;
    }

    /** wait : attend la fin de l'opération en cours au lieu de renoncer (null). */
    private static State check(boolean wait) {
        try {
            String[] names = wait ? ReaderLink.call(5_000, "list") : ReaderLink.tryCall(5_000, "list");
            if (names == null) {
                return null;
            }
            String name = null;
            for (String n : names) {
                if (n.toUpperCase().contains("SAM")) {
                    continue;
                }
                name = name == null ? n : name;
                String[] p = wait ? ReaderLink.call(5_000, "present", n) : ReaderLink.tryCall(5_000, "present", n);
                if (p == null) {
                    return null;
                }
                if ("true".equals(p[0])) {
                    pause = 3_000;
                    return new State("CARTE", "Une carte est posée sur le lecteur.", ReaderLink.restarts());
                }
            }
            pause = 3_000;
            return name == null ? absent() : new State("PRET", "Le lecteur est prêt : " + name + ".", ReaderLink.restarts());
        } catch (ReaderLink.Failure e) {
            if ("SCARD_E_NO_READERS_AVAILABLE".equals(e.code)) {
                pause = 3_000;
                return absent();
            }
            // Accès perdu (service redémarré, lecteur rebranché, pilote bloqué) : relance automatique, de plus en plus espacée
            long now = System.currentTimeMillis();
            if (now - resetAt > pause) {
                resetAt = now;
                pause = Math.min(pause * 2, 60_000);
                ReaderLink.reset();
            }
            return new State("BLOQUE", Operate.sentence(e.code), ReaderLink.restarts());
        }
    }

    private static State absent() {
        return new State("ABSENT", "Aucun lecteur de cartes n'est branché ou reconnu par Windows.", ReaderLink.restarts());
    }

    /** Bouton « Réinitialiser le lecteur » : débloque aussi une opération en cours restée figée. */
    public static State reset() {
        LOG.info("Lecteur de cartes : réinitialisation demandée");
        ReaderLink.reset();
        Mifare.reset();
        synchronized (ReaderStatus.class) {
            State s = check(true);
            last = s;
            checkedAt = System.currentTimeMillis();
            if ("BLOQUE".equals(s.state()) || "ABSENT".equals(s.state())) {
                String cause = ReaderDiagnostic.cause(Operate.access().code());
                if (!cause.isEmpty()) {
                    s = new State(s.state(), Operate.capital(cause), s.restarts());
                }
            }
            return s;
        }
    }

    /**
     * Réparation avec les droits administrateur (question de Windows à l'écran) : redémarre le service « Cartes à puce » et le lecteur
     * ACS, comme si on le débranchait. Un service désactivé par quelqu'un n'est pas réactivé : c'est à l'administrateur d'en décider.
     */
    public static String repair() {
        String elevated = "$s = Get-Service SCardSvr -ErrorAction SilentlyContinue; if (-not $s) { exit 3 }; if ($s.StartType -eq 'Disabled') { exit 2 }; "
            + "$ids = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { $_.InstanceId -like 'USB\\VID_072F*' } | ForEach-Object { $_.InstanceId }); "
            + "foreach ($i in $ids) { & pnputil.exe /restart-device \"$i\" | Out-Null }; "
            + "try { Restart-Service SCardSvr -Force -ErrorAction Stop } catch { exit 4 }; exit 0";
        String launcher = "try { $p = Start-Process powershell.exe -Verb RunAs -WindowStyle Hidden -Wait -PassThru -ArgumentList '-NoProfile','-NonInteractive','-EncodedCommand','"
            + encoded(elevated) + "'; exit $p.ExitCode } catch { exit 9 }";
        LOG.info("Lecteur de cartes : réparation administrateur demandée");
        int code;
        try {
            Process p = new ProcessBuilder(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded(launcher)))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                code = 8;
            } else {
                code = p.exitValue();
            }
            Thread.sleep(code == 0 ? 2_000 : 0);
        } catch (IOException e) {
            code = 9;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            code = 8;
        }
        LOG.info("Lecteur de cartes : réparation terminée (code {})", code);
        return switch (code) {
            case 0 -> "";
            case 2 -> "Le service Windows « Cartes à puce » a été DÉSACTIVÉ : l'administrateur du PC doit le remettre sur Automatique.";
            case 3 -> "Le service Windows « Cartes à puce » n'existe pas sur ce PC.";
            case 4 -> "Windows n'a pas pu redémarrer le service « Cartes à puce » : redémarrer le PC.";
            case 8 -> "Windows n'a pas terminé la réparation à temps : réessayer, ou redémarrer le PC.";
            default -> "La réparation a été refusée ou annulée dans la question de Windows.";
        };
    }

    private static String encoded(String script) {
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }
}
