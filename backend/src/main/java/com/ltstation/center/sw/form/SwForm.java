package com.ltstation.center.sw.form;

import com.ltstation.center.legacy.Conv;
import com.ltstation.center.legacy.Row;
import com.ltstation.center.legacy.Sugar;
import com.ltstation.center.sw.core.MultiLanguage;
import com.ltstation.center.sw.core.SW;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Fenêtre (Form) du logiciel Station exécutée côté serveur. Les gestionnaires d'événements du
 * C# d'origine sont des méthodes publiques sans paramètre portant le même nom (ex. SaveBtn_Click) ;
 * les contrôles sont manipulés comme en WinForms via {@link #c(String)} et {@link #g(String)}.
 *
 * <p>MessageBox Oui/Non et ShowDialog d'une sous-fenêtre suspendent l'événement : le client pose
 * la question (ou ouvre la sous-fenêtre) puis rejoue l'événement avec la réponse.
 */
public abstract class SwForm {

    /**
     * Interruption d'un gestionnaire en attente d'une réponse du client. Hérite de Error pour
     * traverser les « catch (Exception) » des gestionnaires d'origine, comme une attente modale.
     */
    public static final class Suspend extends Error {
        final Map<String, Object> request;

        Suspend(Map<String, Object> request) {
            super(null, null, false, false);
            this.request = request;
        }
    }

    String id;
    String formName;
    Layouts.Layout layout;
    final Map<String, Ctl> ctls = new LinkedHashMap<>();
    final Map<String, Grid> grids = new LinkedHashMap<>();
    final List<Map<String, Object>> messages = java.util.Collections.synchronizedList(new ArrayList<>());
    final Map<String, Integer> timers = new LinkedHashMap<>();
    Map<String, Object> answers = new LinkedHashMap<>();
    String handler = "";
    int suspendCounter;
    String closeResult;
    String title;
    /** Paramètres passés à l'ouverture (arguments du constructeur d'origine). */
    protected Map<String, Object> args = new LinkedHashMap<>();
    /** Contrôle à l'origine de l'événement (sender). */
    protected String sender = "";
    /** Arguments de l'événement (RowIndex, ColumnIndex, KeyChar…). */
    protected Row e = new Row();
    /** Session du poste (connexion de l'employé). */
    jakarta.servlet.http.HttpSession session;

    /** Employé connecté (IniInfo.LoginID) : la session du poste est ouverte. */
    protected void SessionLogin() {
        SessionLogin(com.ltstation.center.sw.core.IniInfo.LoginID);
    }

    protected void SessionLogin(int employeeId) {
        JOURNAL.info("Connexion de l'employé {} ({})", employeeId, com.ltstation.center.sw.core.IniInfo.LoginName);
        if (session != null) {
            session.setAttribute(com.ltstation.center.sw.web.SwBootController.SESSION_KEY, employeeId);
        }
    }

    /** Fenêtre propriétaire (base.Owner) : celle qui a ouvert cette fenêtre. */
    protected SwForm Owner;
    /** Fenêtres intégrées (Embed : tuiles des pistolets…) : leurs changements partent avec chaque réponse de cette fenêtre. */
    final java.util.List<SwForm> embedded = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Valeurs renvoyées à la fenêtre parente à la fermeture. */
    protected final Row result = new Row();

    // ------------------------------------------------------------ accès aux contrôles

    /** Contrôle par son nom d'origine. */
    public Ctl c(String name) {
        return ctls.computeIfAbsent(name, n -> {
            Ctl c = new Ctl(n);
            c.owner = this;
            return c;
        });
    }

    private int raiseDepth;

    /** Déclenche le gestionnaire d'origine d'un événement du contrôle (modification depuis le code). */
    void raise(String ctl, String... events) {
        if (layout == null || raiseDepth > 8) {
            return;
        }
        Map<String, String> ev = layout.events().getOrDefault(ctl, Map.of());
        Map<String, String> extra = extraEvents.getOrDefault(ctl, Map.of());
        for (String name : events) {
            String h = extra.containsKey(name) ? extra.get(name) : ev.get(name);
            if (h == null) {
                continue;
            }
            String prevSender = sender;
            raiseDepth++;
            try {
                sender = ctl;
                invoke(h);
            } finally {
                raiseDepth--;
                sender = prevSender;
            }
        }
    }

    /** Bouton radio coché : les autres boutons radio du même conteneur sont décochés (avant son propre événement). */
    void radioChecked(String name) {
        if (layout == null || !layout.types().getOrDefault(name, "").endsWith("RadioButton")) {
            return;
        }
        String parent = layout.parents().get(name);
        layout.types().forEach((n, t) -> {
            if (!n.equals(name) && t.endsWith("RadioButton") && parent.equals(layout.parents().get(n)) && c(n).Checked()) {
                c(n).Checked(false);
            }
        });
    }

    /** Appel d'un gestionnaire par son nom (méthode sans paramètre). */
    void invoke(String handler) {
        java.lang.reflect.Method m = SwFormController.method(this, handler);
        if (m == null) {
            return;
        }
        try {
            m.invoke(this);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            if (e.getCause() instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tableau (DataGridView) par son nom d'origine. */
    public Grid g(String name) {
        return grids.computeIfAbsent(name, n -> new Grid(n, layout == null ? List.of() : layout.columns().get(n)));
    }

    private static final class Mutex implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Verrou commun aux fenêtres d'une session : une seule action à la fois, comme le fil d'interface WinForms
     * (une fenêtre enfant peut modifier sa fenêtre propriétaire, et les fils du moteur les vignettes).
     */
    public Object lock() {
        jakarta.servlet.http.HttpSession s = session;
        if (s == null) {
            return this;
        }
        synchronized (Mutex.class) {
            Object m = s.getAttribute("sw.lock");
            if (m == null) {
                m = new Mutex();
                s.setAttribute("sw.lock", m);
            }
            return m;
        }
    }

    /** Controls d'un conteneur (ordre d'origine, puis contrôles ajoutés par le code) : noms des contrôles enfants. */
    protected List<String> Controls(String parent) {
        List<String> out = new ArrayList<>(layout == null ? List.of() : layout.children().getOrDefault(parent, List.of()));
        out.removeAll(cleared);
        for (Map<String, Object> d : dynControls) {
            if (parent.equals(d.get("parent"))) {
                out.add(String.valueOf(d.get("name")));
            }
        }
        return out;
    }

    /** Contrôles créés par le code (new SkinButton { … } ; Container.Controls.Add) : {name, type, parent, text, size}. */
    final List<Map<String, Object>> dynControls = new ArrayList<>();
    /** Contrôles d'origine retirés par Controls.Clear() / Controls.Remove(). */
    private final java.util.Set<String> cleared = new java.util.HashSet<>();
    boolean dynDirty;
    boolean eventsDirty;

    /** parent.Controls.Add(new type { Name, Text, Width, Height }) ; les événements se branchent avec On(). */
    protected Ctl AddControl(String parent, String name, String type, String text, int width, int height) {
        RemoveControl(name);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", name);
        d.put("type", type);
        d.put("parent", parent);
        d.put("text", text == null ? "" : text);
        d.put("size", List.of(width, height));
        dynControls.add(d);
        dynDirty = true;
        return c(name).Text(text == null ? "" : text);
    }

    /** parent.Controls.Remove(control) ; control.Dispose(). */
    protected void RemoveControl(String name) {
        if (dynControls.removeIf(d -> name.equals(d.get("name")))) {
            dynDirty = true;
            ctls.remove(name);
        } else if (layout != null && layout.types().containsKey(name) && cleared.add(name)) {
            c(name).Visible(false);
        }
    }

    /** parent.Controls.Clear(). */
    protected void ClearControls(String parent) {
        for (String n : Controls(parent)) {
            RemoveControl(n);
        }
    }

    /** Type d'origine d'un contrôle (ex. "CheckBox", "SkinTextBox"). */
    protected String TypeOf(String name) {
        return layout == null ? "" : layout.types().getOrDefault(name, "");
    }

    /** Événements branchés dans le code (X.SkinTxt.TextChanged += …) en plus de ceux du concepteur. */
    final Map<String, Map<String, String>> extraEvents = new LinkedHashMap<>();

    protected void On(String ctl, String event, String handler) {
        extraEvents.computeIfAbsent(ctl, k -> new LinkedHashMap<>()).put(event, handler);
        eventsDirty = true;
    }

    /** Raccourci : texte d'un contrôle sans espaces de début et de fin (Text.Trim()). */
    protected String t(String name) {
        return c(name).Text().trim();
    }

    protected static String L(String key) {
        return MultiLanguage.getText(key);
    }

    protected static Sugar db() {
        return SW.db();
    }

    protected static Map<String, Object> p(Object... kv) {
        return Sugar.p(kv);
    }

    // ------------------------------------------------------------ copie d'une tuile sur un autre poste

    /** Propriétés affichées des contrôles (textes, couleurs, images), envoyées aux postes de bureau. */
    public Map<String, Map<String, Object>> Snapshot() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        ctls.forEach((n, c) -> out.put(n, new LinkedHashMap<>(c.props())));
        return out;
    }

    /** Applique l'état reçu du PC de la station ; seuls les contrôles qui changent sont renvoyés à l'écran. */
    public void Mirror(Map<String, Map<String, Object>> state) {
        state.forEach((n, props) -> c(n).mirror(props));
    }

    // ------------------------------------------------------------ boîtes de dialogue

    /** Message .NET d'une référence nulle (NullReferenceException) à la place du message Java. */
    static String dotNet(String text) {
        if (text == null || text.startsWith("Object reference not set") || text.startsWith("Cannot invoke \"") || text.startsWith("Cannot read field") || text.startsWith("Cannot load from")
            || text.startsWith("Cannot store to") || text.startsWith("Cannot read the array length")) {
            return "Une information attendue manque (fiche incomplète ou réponse vide du serveur). Détail dans Réglages système > Diagnostic.";
        }
        if (text.startsWith("Index ") && text.contains("out of bounds for length")) {
            return "Élément introuvable dans la liste. Détail dans Réglages système > Diagnostic.";
        }
        return text;
    }

    /** MessageBox.Show(texte) */
    private static final java.util.regex.Pattern SUCCESS = java.util.regex.Pattern.compile(
        "succès|réussi|effectuée?s?\\b|enregistrée?s?\\b|terminée?s?\\b|importée?|choisissez|saisissez|confirm", java.util.regex.Pattern.CASE_INSENSITIVE);

    private void remember(String text) {
        if (text != null && !text.isBlank() && (!SUCCESS.matcher(text).find() || text.contains("non enregistré"))) {
            com.ltstation.center.sw.core.ErrorJournal.add("Message", formName, text, "");
        }
    }

    protected void MessageBox(String text) {
        JOURNAL.info("Message affiché [{}] : {}", formName, text);
        remember(text);
        messages.add(Map.of("text", dotNet(text)));
    }

    /** Journal de diagnostic (messages affichés, connexions). */
    private static final org.slf4j.Logger JOURNAL = org.slf4j.LoggerFactory.getLogger("Station");

    /**
     * N° de carte saisi en partie (5 derniers chiffres ou plus) : remplacé par le n° complet avant la recherche.
     * Une seule carte : elle est prise ; plusieurs : fenêtre CardPick pour choisir ; n° complet ou champ vide : inchangé.
     */
    protected void ResolveCard(String box, Runnable then) {
        String q = c(box).Text().trim();
        if (q.isEmpty() || q.length() >= 20 || !q.matches("[0-9A-Fa-f]+")) {
            then.run();
            return;
        }
        if (q.length() < 5) {
            throw new IllegalStateException("Saisissez le n° de carte complet ou au moins ses 5 derniers chiffres");
        }
        java.util.List<java.util.Map<String, Object>> cards = com.ltstation.center.sw.core.WorkOrderData.searchCards(q);
        if (cards.isEmpty()) {
            throw new IllegalStateException("Aucune carte ne finit par " + q);
        }
        if (cards.size() == 1) {
            c(box).Text(cards.get(0).get("asn"));
            then.run();
            return;
        }
        ShowDialog("CardPick", r -> {
            if (r.ok()) {
                c(box).Text(r.data().str("ASN"));
                then.run();
            }
        }, "Q", q);
    }

    /** MessageBox.Show(texte, titre) */
    protected void MessageBox(String text, String caption) {
        JOURNAL.info("Message affiché [{}] {} : {}", formName, caption, text);
        remember(text);
        messages.add(Map.of("text", dotNet(text), "caption", caption == null ? "" : caption));
    }

    private String nextKey() {
        return handler + "#" + (suspendCounter++);
    }

    /**
     * MessageBox.Show(texte, titre, YesNo) == Yes, par rejeu : l'événement est rejoué depuis le
     * début avec la réponse. À utiliser uniquement avant toute écriture (sinon {@link #Ask}).
     */
    protected boolean Confirm(String text) {
        String key = nextKey();
        if (answers.containsKey(key)) {
            return Conv.toBool(answers.get(key));
        }
        throw new Suspend(Map.of("type", "confirm", "key", key, "text", text == null ? "" : text));
    }

    /** Réponse d'une sous-fenêtre ouverte par ShowDialog : résultat (OK/Cancel) et valeurs renvoyées. */
    public record DialogResult(String result, Row data) {
        public boolean ok() {
            return "OK".equals(result);
        }
    }

    /**
     * new Form(args).ShowDialog() par rejeu : l'événement est rejoué avec le résultat. À utiliser
     * uniquement avant toute écriture (sinon {@link #ShowDialog(String, Consumer, Object...)}).
     */
    protected DialogResult ShowDialog(String form, Object... kv) {
        String key = nextKey();
        Object a = answers.get(key);
        if (a instanceof Map<?, ?> m) {
            Row r = new Row((Map<String, ?>) m);
            return new DialogResult(r.s("result"), r.row("data") == null ? new Row() : r.row("data"));
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("type", "dialog");
        req.put("key", key);
        req.put("form", form);
        req.put("args", Row.of(kv));
        throw new Suspend(req);
    }

    final Map<String, Consumer<DialogResult>> pending = new LinkedHashMap<>();
    private int pendingSeq;

    /** ShowDialog suivi de la suite du gestionnaire (exécutée à la fermeture de la sous-fenêtre). */
    protected void ShowDialog(String form, Consumer<DialogResult> then, Object... kv) {
        String key = "c" + (++pendingSeq);
        pending.put(key, then);
        messages.add(Map.of("dialog", form, "args", Row.of(kv), "key", key));
    }

    /**
     * OpenFileDialog : le poste choisit un fichier (filtre d'origine, ex. "Excel(*.xls;*.xlsx)|*.xls;*.xlsx"),
     * qui est enregistré dans station/Upload ; la suite reçoit son chemin.
     */
    protected void OpenFileDialog(String filter, Consumer<String> then) {
        String key = "c" + (++pendingSeq);
        pending.put(key, r -> {
            if (!r.ok()) {
                return;
            }
            try {
                String name = java.nio.file.Path.of(r.data().s("name")).getFileName().toString();
                java.nio.file.Path dir = java.nio.file.Path.of("station", "Upload");
                java.nio.file.Files.createDirectories(dir);
                java.nio.file.Path file = dir.resolve(System.currentTimeMillis() + "-" + name);
                java.nio.file.Files.write(file, java.util.Base64.getDecoder().decode(r.data().s("content")));
                then.accept(file.toAbsolutePath().toString());
            } catch (java.io.IOException ex) {
                MessageBox(ex.getMessage());
            }
        });
        messages.add(Map.of("openFile", filter == null ? "" : filter, "key", key));
    }

    /**
     * SaveFileDialog : le poste choisit le type de fichier du filtre d'origine (ex. "PDF(*.pdf)|*.pdf|Excel(*.xls)|*.xls") ;
     * la suite reçoit un chemin sous station/Export (nom proposé + extension choisie), à envoyer ensuite par DownloadFile.
     */
    protected void SaveFileDialog(String filter, String fileName, Consumer<String> then) {
        String key = "c" + (++pendingSeq);
        pending.put(key, r -> {
            if (!r.ok()) {
                return;
            }
            try {
                java.nio.file.Path dir = java.nio.file.Path.of("station", "Export");
                java.nio.file.Files.createDirectories(dir);
                String safe = fileName.replaceAll("[\\\\/:*?\"<>|]", "_");
                then.accept(dir.resolve(safe + r.data().s("ext")).toAbsolutePath().toString());
            } catch (java.io.IOException ex) {
                MessageBox(ex.getMessage());
            }
        });
        messages.add(Map.of("saveFile", filter == null ? "" : filter, "key", key));
    }

    /** MessageBox Oui/Non suivi de la suite du gestionnaire (yes = réponse Oui). */
    protected void Ask(String text, Consumer<Boolean> then) {
        String key = "c" + (++pendingSeq);
        pending.put(key, r -> then.accept(r.ok()));
        messages.add(Map.of("confirm", text == null ? "" : text, "key", key));
    }

    /** Reprise d'une suite en attente : e = {key, result, data}. */
    void resume() {
        Consumer<DialogResult> then = pending.remove(e.s("key"));
        if (then != null) {
            then.accept(new DialogResult(e.s("result"), e.row("data") == null ? new Row() : e.row("data")));
        }
    }

    /** new Form(args).Show() / ShowDialog() sans attendre le résultat. */
    protected void Open(String form, Object... kv) {
        messages.add(Map.of("open", form, "args", Row.of(kv)));
    }

    /** this.DialogResult = …; Close() */
    protected void Close(String dialogResult) {
        closeResult = dialogResult == null ? "Cancel" : dialogResult;
    }

    protected void Close() {
        Close("Cancel");
    }

    /** Close() suivi d'une nouvelle valeur de DialogResult dans le même gestionnaire : la fenêtre reste ouverte. */
    protected void CancelClose() {
        closeResult = null;
    }

    /** Titre de la fenêtre (Text). */
    protected void Title(String text) {
        title = text;
    }

    /** Timer.Start() : le client appelle le gestionnaire toutes les ms millisecondes ; 0 = Stop(). */
    protected void Timer(String handlerName, int ms) {
        timers.put(handlerName, ms);
    }

    /**
     * PrintClass.Print() : impression directe sur l'imprimante 58 mm du poste ; sans cette
     * imprimante, le ticket est proposé à l'impression dans le navigateur (dialogue d'impression).
     */
    protected void PrintTicket(com.ltstation.center.sw.hw.PrintClass pc) {
        Profil.checkExport(this);
        if (!pc.Print()) {
            Print(pc.lines());
        }
    }

    /**
     * Form.TopLevel = false ; Container.Controls.Add(form) ; form.Show() : la fenêtre enfant est
     * affichée dans le conteneur indiqué. Elle reste accessible par sa référence Java.
     */
    protected <T extends SwForm> T Embed(T child, String container) {
        if (child.id != null) {
            // Fenêtre déjà créée (rechargement de la page) : rattachée à cette fenêtre et à la session
            child.Owner = this;
            child.session = session;
            SwFormController.register(session, child);
            messages.add(Map.of("embed", child.formName, "id", child.id, "into", container));
            return child;
        }
        SwWindow w = child.getClass().getAnnotation(SwWindow.class);
        SwFormController.attach(this, child, w == null ? child.getClass().getSimpleName() : w.value());
        messages.add(Map.of("embed", child.formName, "id", child.id, "into", container));
        return child;
    }

    /**
     * new Form() + abonnements aux événements + form.Show() : fenêtre non modale qui garde sa référence Java
     * (ses gestionnaires appellent directement ceux de cette fenêtre).
     */
    protected <T extends SwForm> T Show(T child) {
        SwWindow w = child.getClass().getAnnotation(SwWindow.class);
        SwFormController.attach(this, child, w == null ? child.getClass().getSimpleName() : w.value());
        messages.add(Map.of("open", child.formName, "id", child.id));
        return child;
    }

    /** child.Close() d'une fenêtre ouverte par Show() : fermée sur le poste et retirée de la session. */
    protected void CloseChild(SwForm child) {
        if (child == null || child.id == null) {
            return;
        }
        child.closeResult = "Cancel";
        if (session != null) {
            SwFormController.forms(session).remove(child.id);
        }
        messages.add(Map.of("closeForm", child.id));
    }

    /** report.Preview = previewControl ; report.Prepare() ; report.ShowPrepared(). */
    protected void ShowPrepared(com.ltstation.center.sw.hw.FrxReport report, String preview) {
        c(preview).Pdf(report.Prepare());
    }

    /** Interrogation périodique du serveur (mises à jour venues des fils de la station). */
    protected void Poll(int ms) {
        timers.put("$poll", ms);
    }

    /** Fichier à télécharger par le client (export Excel, impression…). */
    protected void Download(String fileName, String contentType, byte[] data) {
        Profil.checkExport(this);
        messages.add(Map.of("download", fileName, "contentType", contentType, "data", java.util.Base64.getEncoder().encodeToString(data)));
    }

    /** Fichier exporté (ExportFile) envoyé au poste : Process.Start(chemin) de l'original. */
    protected void DownloadFile(String path) {
        try {
            java.nio.file.Path p = java.nio.file.Path.of(path);
            String name = p.getFileName().toString();
            String type = name.endsWith(".pdf") ? "application/pdf" : name.endsWith(".xls") ? "application/vnd.ms-excel"
                : "application/octet-stream";
            Download(name, type, java.nio.file.Files.readAllBytes(p));
        } catch (java.io.IOException e) {
            MessageBox(e.getMessage());
        }
    }

    /** Impression d'un ticket (lignes de texte) sur l'imprimante du poste. */
    protected void Print(List<String> lines) {
        Profil.checkExport(this);
        messages.add(Map.of("print", lines));
    }

    /** Reçu mis en page (format A4) ouvert à l'impression sur le poste : voir RemoteForm.printReceipt. */
    protected void Receipt(Map<String, Object> receipt) {
        Profil.checkExport(this);
        messages.add(Map.of("receipt", receipt));
    }

    // ------------------------------------------------------------ cycle de vie

    /** Arguments d'ouverture disponibles : appelé avant Load. */
    protected void init() {
    }

    /** Valeur d'un argument d'ouverture. */
    protected Object arg(String name) {
        return args.get(name);
    }

    protected int argInt(String name) {
        return Conv.toInt(args.get(name));
    }

    protected String argStr(String name) {
        return Conv.toStr(args.get(name));
    }
}
