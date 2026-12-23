package org.Cry_Legende.sHQueue.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Durée des derniers redémarrages de chaque serveur à file, gardée dans un petit fichier (« serveur millisecondes »,
 * une ligne par redémarrage, le plus ancien d'abord). La durée attendue est la médiane : un arrêt anormalement long
 * ne la fausse pas.
 * <p>
 * Utilisée par le seul fil de SHQueue.
 */
public final class RestartHistory {

    private final Path file;
    private final Map<String, List<Long>> durations = new LinkedHashMap<>();

    public RestartHistory(Path file) {
        this.file = file;
    }

    /** Lit le fichier ; une ligne illisible est ignorée, un fichier absent ne donne rien. */
    public void load() throws IOException {
        durations.clear();
        if (file == null || !Files.exists(file)) {
            return;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] parts = line.trim().split(" ");
            if (parts.length != 2) {
                continue;
            }
            try {
                durations.computeIfAbsent(parts[0], k -> new ArrayList<>()).add(Long.parseLong(parts[1]));
            } catch (NumberFormatException ignored) {
                // ligne abîmée : sautée
            }
        }
    }

    public void save() throws IOException {
        if (file == null) {
            return;
        }
        List<String> lines = new ArrayList<>();
        durations.forEach((server, list) -> list.forEach(millis -> lines.add(server + " " + millis)));
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /**
     * @return false si la durée sort des bornes (simple pic de charge, ou arrêt long) : elle n'est pas gardée
     */
    public boolean record(String server, long millis, long min, long max, int kept) {
        if (millis < min || millis > max) {
            return false;
        }
        List<Long> list = durations.computeIfAbsent(server, k -> new ArrayList<>());
        list.add(millis);
        while (list.size() > Math.max(1, kept)) {
            list.remove(0);
        }
        return true;
    }

    /** Durée médiane des redémarrages gardés (ms), -1 sans donnée. */
    public long typical(String server) {
        List<Long> list = durations.get(server);
        if (list == null || list.isEmpty()) {
            return -1;
        }
        List<Long> sorted = new ArrayList<>(list);
        Collections.sort(sorted);
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }
}
