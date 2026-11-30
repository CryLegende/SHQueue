package org.Cry_Legende.sHQueue.core;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Lecture stricte de config.yml et messages.yml : un fichier illisible lève une erreur au lieu de donner une
 * configuration vide en silence. Le fichier manquant est créé depuis le jar.
 */
public final class QueueFiles {

    /** Fichier de configuration illisible. */
    public static final class ReadError extends Exception {
        private final String file;

        ReadError(String file, Throwable cause) {
            super(cause);
            this.file = file;
        }

        public String file() {
            return file;
        }

        /** Message de l'analyseur sur une seule ligne. */
        public String detail() {
            Throwable cause = getCause();
            String text = cause == null || cause.getMessage() == null ? String.valueOf(cause) : cause.getMessage();
            text = text.replaceAll("\\s*\\R\\s*", " ").replace('&', '+').trim();
            return text.length() > 220 ? text.substring(0, 220) + "..." : text;
        }
    }

    private QueueFiles() {
    }

    /** Le fichier du dossier du plugin (créé depuis le jar s'il manque). */
    public static Map<?, ?> read(Path dataFolder, String name) throws ReadError {
        Path file = dataFolder.resolve(name);
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(dataFolder);
                try (InputStream in = QueueFiles.class.getClassLoader().getResourceAsStream(name)) {
                    if (in != null) {
                        Files.copy(in, file);
                    }
                }
            }
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return asMap(new Yaml().load(reader));
            }
        } catch (IOException | RuntimeException e) {
            throw new ReadError(name, e);
        }
    }

    /** La copie du jar seule ; vide si elle est absente ou illisible. */
    public static Map<?, ?> bundled(String name) {
        try (InputStream in = QueueFiles.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                return Map.of();
            }
            return asMap(new Yaml().load(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) {
            return Map.of();
        }
    }

    private static Map<?, ?> asMap(Object loaded) {
        return loaded instanceof Map<?, ?> map ? map : Map.of();
    }
}
