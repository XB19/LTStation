package com.ltstation.center.sw.forms;

import com.ltstation.center.legacy.Conv;
import com.ltstation.center.sw.core.ErrorJournal;
import com.ltstation.center.sw.form.SwForm;
import com.ltstation.center.sw.form.SwWindow;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Diagnostic (administrateurs) : erreurs de tous les postes, avec leur explication en français et le détail technique, et accès au
 * contrôle du lecteur de cartes de ce PC.
 */
@SwWindow("Diagnostic")
public class Diagnostic extends SwForm {

    private static final List<String> LEVELS = List.of("Tout", "Erreur", "Avertissement", "Message");
    private static final List<String> PERIODS = List.of("Aujourd'hui", "7 jours", "30 jours", "60 jours");
    private static final int[] DAYS = {1, 7, 30, 60};

    private List<Map<String, Object>> rows = new ArrayList<>();

    @Override
    protected void init() {
        c("LevelBox").Items(LEVELS);
        c("LevelBox").SelectedIndex(0);
        c("PeriodBox").Items(PERIODS);
        c("PeriodBox").SelectedIndex(1);
        List<String> postes = new ArrayList<>(List.of("Tous les PC"));
        try {
            postes.addAll(ErrorJournal.postes());
        } catch (RuntimeException e) {
            c("InfoLabel").Text("Erreurs des autres PC indisponibles : " + e.getMessage());
        }
        if (!postes.contains(ErrorJournal.POSTE)) {
            postes.add(ErrorJournal.POSTE);
        }
        c("PosteBox").Items(postes);
        c("PosteBox").SelectedIndex(0);
    }

    public void Diagnostic_Load() {
        Search();
    }

    public void SearchBtn_Click() {
        Search();
    }

    private void Search() {
        try {
            int poste = c("PosteBox").SelectedIndex();
            int level = c("LevelBox").SelectedIndex();
            rows = ErrorJournal.list(poste <= 0 ? "" : c("PosteBox").Text(), level <= 0 ? "" : LEVELS.get(level), c("SearchBox").Text(),
                DAYS[Math.max(0, c("PeriodBox").SelectedIndex())]);
            g("ErrorView").RowsClear();
            for (Map<String, Object> r : rows) {
                int i = g("ErrorView").RowsAdd(Conv.toDateTime(r.get("survenue")).format(Conv.STD), s(r, "niveau"),
                    s(r, "explication").isEmpty() ? s(r, "message") : s(r, "explication"), r.get("nombre"), s(r, "poste"), s(r, "utilisateur"), s(r, "origine"));
                if ("Erreur".equals(s(r, "niveau"))) {
                    g("ErrorView").RowForeColor(i, "red");
                }
            }
            c("InfoLabel").Text(rows.isEmpty() ? "Aucune erreur sur cette période." : rows.size() + " ligne(s), la plus récente en haut. Cliquer sur une ligne pour le détail.");
            c("DetailText").Text("");
        } catch (RuntimeException ex) {
            c("InfoLabel").Text(ex.getMessage());
        }
    }

    private static String s(Map<String, Object> r, String k) {
        return r.get(k) == null ? "" : r.get(k).toString();
    }

    private static String describe(Map<String, Object> r) {
        StringBuilder b = new StringBuilder();
        b.append(Conv.toDateTime(r.get("survenue")).format(Conv.STD)).append("  ").append(s(r, "niveau")).append("  PC ").append(s(r, "poste"));
        if (!s(r, "utilisateur").isEmpty()) {
            b.append("  Utilisateur ").append(s(r, "utilisateur"));
        }
        b.append("  Origine ").append(s(r, "origine")).append("  (").append(r.get("nombre")).append(" fois)\n");
        if (!s(r, "explication").isEmpty()) {
            b.append("\nExplication : ").append(s(r, "explication")).append('\n');
        }
        b.append("\nMessage : ").append(s(r, "message")).append('\n');
        if (!s(r, "detail").isEmpty()) {
            b.append("\nDétail technique :\n").append(s(r, "detail"));
        }
        return b.toString();
    }

    public void ErrorView_CellClick() {
        int i = e.i("RowIndex");
        if (i >= 0 && i < rows.size()) {
            c("DetailText").Text(describe(rows.get(i)));
        }
    }

    public void ReaderBtn_Click() {
        ShowDialog("DiagnosticLecteur", r -> Search());
    }

    /** Fichier texte à envoyer au fournisseur : les erreurs affichées, avec leur détail. */
    public void ExportBtn_Click() {
        StringBuilder b = new StringBuilder("Erreurs LCT, exportées depuis " + ErrorJournal.POSTE + "\n\n");
        for (Map<String, Object> r : rows) {
            b.append(describe(r)).append("\n----------------------------------------\n\n");
        }
        Download("Erreurs-LCT.txt", "text/plain", ("\uFEFF" + b.toString().replace("\r\n", "\n").replace("\n", "\r\n")).getBytes(StandardCharsets.UTF_8));
    }
}
