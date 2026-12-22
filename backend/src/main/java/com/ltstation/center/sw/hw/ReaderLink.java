package com.ltstation.center.sw.hw;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Liaison avec le processus du lecteur ({@link ReaderWorker}). Chaque commande a un délai maximal : au-delà, le processus est arrêté
 * et un autre est lancé à la commande suivante (environ une seconde), sans fermer le logiciel ni arrêter les pompes.
 * Une commande interrompue n'est jamais rejouée ici : elle a pu modifier la carte.
 */
final class ReaderLink {

    private static final Logger LOG = LoggerFactory.getLogger(ReaderLink.class);

    /** Le lecteur ne répondait plus : son processus a été arrêté. */
    static final String HUNG = "LECTEUR_BLOQUE";
    /** Le processus du lecteur s'est arrêté pendant la commande. */
    static final String LOST = "LECTEUR_RELANCE";

    /** Échec d'une commande, avec son code PC/SC (ou HUNG / LOST). */
    static final class Failure extends Exception {
        final transient String code;

        Failure(String code) {
            super(code);
            this.code = code;
        }
    }

    private static final ReentrantLock LOCK = new ReentrantLock(true);
    private static final String END = "\u0000fin";

    private static volatile Process process;
    private static BufferedWriter out;
    private static BlockingQueue<String> answers;
    /** Processus séparé impossible à lancer (Java absent, antivirus…) : lecteur utilisé dans le logiciel, comme avant. */
    private static volatile boolean local;
    private static volatile int restarts;
    /** Commande de lancement ; remplacée dans les tests. */
    static List<String> command;

    private ReaderLink() {
    }

    static boolean separate() {
        return !local;
    }

    static int restarts() {
        return restarts;
    }

    /** Envoie une commande ; renvoie les champs de la réponse après « ok ». */
    static String[] call(long timeoutMs, String... fields) throws Failure {
        LOCK.lock();
        try {
            return exchange(timeoutMs, fields);
        } finally {
            LOCK.unlock();
        }
    }

    /** Comme call, mais renvoie null si une opération sur une carte utilise le lecteur. */
    static String[] tryCall(long timeoutMs, String... fields) throws Failure {
        if (!LOCK.tryLock()) {
            return null;
        }
        try {
            return exchange(timeoutMs, fields);
        } finally {
            LOCK.unlock();
        }
    }

    private static String[] exchange(long timeoutMs, String... fields) throws Failure {
        String line = String.join("\t", fields);
        if (!local && (process == null || !process.isAlive())) {
            start();
        }
        String answer;
        if (local) {
            answer = ReaderWorker.exec(line);
        } else {
            try {
                out.write(line);
                out.newLine();
                out.flush();
                answer = answers.poll(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (IOException e) {
                answer = END;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                answer = null;
            }
            if (answer == null || END.equals(answer)) {
                LOG.warn("Lecteur de cartes : {} pendant « {} », processus du lecteur relancé", answer == null ? "aucune réponse en " + timeoutMs + " ms" : "processus arrêté", fields[0]);
                kill();
                throw new Failure(answer == null ? HUNG : LOST);
            }
        }
        String[] a = answer.split("\t", -1);
        if (!"ok".equals(a[0])) {
            throw new Failure(Operate.code(new IOException(a.length > 1 ? a[1] : answer)));
        }
        return java.util.Arrays.copyOfRange(a, 1, a.length);
    }

    /** Arrête le processus du lecteur, même au milieu d'une commande bloquée ; le suivant est lancé à la prochaine commande. */
    static void reset() {
        if (local) {
            // Le processus séparé est retenté ; à défaut, l'accès de Java est rouvert
            local = false;
            reopenContext();
            return;
        }
        kill();
    }

    private static void kill() {
        Process p = process;
        if (p == null) {
            return;
        }
        process = null;
        restarts++;
        p.destroyForcibly();
        try {
            p.waitFor(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void start() {
        try {
            Process p = new ProcessBuilder(command != null ? command : defaultCommand()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            BlockingQueue<String> q = new LinkedBlockingQueue<>();
            BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            Thread t = new Thread(() -> {
                try {
                    for (String l = in.readLine(); l != null; l = in.readLine()) {
                        q.add(l);
                    }
                } catch (IOException ignored) {
                    // processus arrêté
                }
                q.add(END);
            }, "lecteur-reponses");
            t.setDaemon(true);
            t.start();
            answers = q;
            out = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            process = p;
            out.write("ping");
            out.newLine();
            out.flush();
            String hello = q.poll(15, TimeUnit.SECONDS);
            if (!"ok".equals(hello)) {
                p.destroyForcibly();
                throw new IOException("pas de réponse au démarrage");
            }
            LOG.info("Processus du lecteur de cartes démarré (n° {})", p.pid());
        } catch (IOException | RuntimeException e) {
            process = null;
            local = true;
            LOG.warn("Processus du lecteur impossible à lancer, lecteur utilisé dans le logiciel : {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process = null;
            local = true;
        }
    }

    /** Java du logiciel, avec la seule classe ReaderWorker copiée dans le dossier temporaire (le jar du serveur ne se lance pas par classe). */
    private static List<String> defaultCommand() throws IOException {
        String res = ReaderWorker.class.getName().replace('.', '/') + ".class";
        Path dir = Path.of(System.getProperty("java.io.tmpdir"), "lct-lecteur");
        Path file = dir.resolve(res);
        Files.createDirectories(file.getParent());
        try (InputStream c = ReaderWorker.class.getClassLoader().getResourceAsStream(res)) {
            if (c == null) {
                throw new IOException("classe du lecteur introuvable");
            }
            Files.copy(c, file, StandardCopyOption.REPLACE_EXISTING);
        }
        File bin = new File(System.getProperty("java.home"), "bin");
        File exe = new File(bin, "java.exe");
        return List.of((exe.isFile() ? exe : new File(bin, "java")).getPath(), "-Xmx48m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Xshare:auto",
            "--add-modules", "java.smartcardio", "-cp", dir.toString(), ReaderWorker.class.getName());
    }

    /** Sans processus séparé : rouvre l'accès PC/SC gardé par Java, devenu invalide (autorisé par Add-Opens dans le manifeste du serveur). */
    private static void reopenContext() {
        try {
            java.lang.reflect.Method establish = Class.forName("sun.security.smartcardio.PCSC").getDeclaredMethod("SCardEstablishContext", int.class);
            java.lang.reflect.Field id = Class.forName("sun.security.smartcardio.PCSCTerminals").getDeclaredField("contextId");
            java.lang.reflect.Field known = Class.forName("sun.security.smartcardio.PCSCTerminals").getDeclaredField("terminals");
            establish.setAccessible(true);
            id.setAccessible(true);
            known.setAccessible(true);
            id.setLong(null, (long) establish.invoke(null, 0));
            ((java.util.Map<?, ?>) known.get(null)).clear();
            LOG.info("Accès aux lecteurs de cartes rouvert");
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.info("Accès aux lecteurs non rouvert : {}", String.valueOf(e.getCause() == null ? e : e.getCause()));
        }
    }
}
