package com.ltstation.center.sw.hw;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;

/** Faux processus de lecteur : une panne par fichier présent dans le dossier donné (le fichier est consommé), envois notés dans « envois ». */
public final class FakeReader {

    public static void main(String[] a) throws Exception {
        Path dir = Path.of(a[0]);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String l = in.readLine(); l != null; l = in.readLine()) {
            String c = l.split("\t")[0];
            if ("send".equals(c)) {
                Files.writeString(dir.resolve("envois"), l + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
            if (Files.deleteIfExists(dir.resolve("fige-" + c))) {
                Thread.sleep(600_000);
            }
            if (Files.deleteIfExists(dir.resolve("mort-" + c))) {
                System.exit(1);
            }
            if (Files.deleteIfExists(dir.resolve("service-" + c))) {
                System.out.println("err\tlist() failed SCARD_E_SERVICE_STOPPED");
                continue;
            }
            System.out.println(switch (c) {
                case "list" -> "ok\tACS ACR1281 1S Dual Reader PICC 0\tACS ACR1281 1S Dual Reader SAM 0";
                case "present" -> "ok\ttrue";
                case "connect" -> "ok\tT=1\t3B8F";
                case "send" -> "ok\t9000\tABCD";
                default -> "ok";
            });
        }
    }
}
