package com.ltstation.center.sw.forms;

import com.ltstation.center.sw.core.ErrorJournal;
import com.ltstation.center.sw.form.SwForm;
import com.ltstation.center.sw.form.SwWindow;
import com.ltstation.center.sw.hw.ReaderDiagnostic;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** DiagnosticLecteur (administrateurs) : contrôle du lecteur de cartes de ce PC et de ce que Windows lui autorise. */
@SwWindow("DiagnosticLecteur")
public class DiagnosticLecteur extends SwForm {

    private List<ReaderDiagnostic.Check> checks = new ArrayList<>();

    public void DiagnosticLecteur_Load() {
        c("InfoLabel").Text("Contrôle de ce PC (" + ErrorJournal.POSTE + "). Cliquer sur « Contrôler le lecteur ».");
    }

    public void CheckBtn_Click() {
        checks = ReaderDiagnostic.full();
        g("CheckView").RowsClear();
        for (ReaderDiagnostic.Check k : checks) {
            int i = g("CheckView").RowsAdd(label(k.level()), k.title(), k.finding(), k.action());
            g("CheckView").RowForeColor(i, switch (k.level()) {
                case ERREUR -> "red";
                case ATTENTION -> "darkorange";
                case OK -> "green";
                case INFO -> "";
            });
        }
        // Problèmes et points à vérifier en toutes lettres (les cellules du tableau sont coupées)
        StringBuilder b = new StringBuilder();
        for (ReaderDiagnostic.Check k : checks) {
            if (k.level() == ReaderDiagnostic.Level.ERREUR || k.level() == ReaderDiagnostic.Level.ATTENTION) {
                b.append(describe(k)).append('\n');
            }
        }
        c("DetailText").Text(b.length() == 0 ? "Rien à régler." : b.toString());
        long bad = checks.stream().filter(k -> k.level() == ReaderDiagnostic.Level.ERREUR).count();
        c("InfoLabel").Text(bad == 0 ? "Aucun blocage trouvé : le lecteur peut être utilisé." : bad + " problème(s) à régler, en haut de la liste.");
        c("InfoLabel").ForeColor(bad == 0 ? "green" : "red");
    }

    private static String describe(ReaderDiagnostic.Check k) {
        return "[" + label(k.level()) + "] " + k.title() + "\n" + k.finding() + "\n" + (k.action().isEmpty() ? "" : "À faire : " + k.action() + "\n");
    }

    public void CheckView_CellClick() {
        int i = e.i("RowIndex");
        if (i >= 0 && i < checks.size()) {
            c("DetailText").Text(describe(checks.get(i)));
        }
    }

    private static String label(ReaderDiagnostic.Level l) {
        return switch (l) {
            case ERREUR -> "Problème";
            case ATTENTION -> "À vérifier";
            case OK -> "Bon";
            case INFO -> "Information";
        };
    }

    public void ExportBtn_Click() {
        if (checks.isEmpty()) {
            MessageBox("Lancez d'abord le contrôle avec « Contrôler le lecteur »");
            return;
        }
        StringBuilder b = new StringBuilder("Contrôle du lecteur de cartes, PC " + ErrorJournal.POSTE + ", " + LocalDateTime.now().withNano(0) + "\r\n\r\n");
        for (ReaderDiagnostic.Check k : checks) {
            b.append(describe(k).replace("\n", "\r\n")).append("\r\n");
        }
        Download("Controle-lecteur.txt", "text/plain", ("\uFEFF" + b).getBytes(StandardCharsets.UTF_8));
    }
}
