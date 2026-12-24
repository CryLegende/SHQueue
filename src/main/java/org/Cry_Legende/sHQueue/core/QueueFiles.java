package org.Cry_Legende.sHQueue.core;

import org.Cry_Legende.socle.FusionYaml;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Map;

/**
 * Lecture stricte de config.yml et messages.yml : un fichier illisible lève une erreur au lieu de donner une
 * configuration vide en silence. Le fichier manquant est créé depuis le jar ; les options du jar absentes du fichier
 * du serveur y sont ajoutées (voir {@link FusionYaml}).
 */
public final class QueueFiles {

    /** Journal de la plateforme (proxy), pour dire quelles options ont été ajoutées. */
    public interface Journal {
        void info(String message);

        void warn(String message);
    }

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

    /**
     * Le fichier du dossier du plugin (créé depuis le jar s'il manque), complété des options du jar qui lui manquent.
     * Les sections de contenu {@code contenus} (chemins à points, {@code *} = n'importe quelle clé) ne reçoivent jamais
     * les entrées d'exemple du jar.
     */
    public static Map<?, ?> read(Path dataFolder, String name, Journal journal, String... contenus) throws ReadError {
        Path file = dataFolder.resolve(name);
        try {
            String jar = bundledText(name);
            if (!Files.exists(file)) {
                Files.createDirectories(dataFolder);
                if (jar != null) {
                    Files.writeString(file, jar, StandardCharsets.UTF_8);
                }
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '﻿') {
                text = text.substring(1);
            }
            Map<?, ?> loaded = asMap(new Yaml().load(FusionYaml.lecteur(text)));
            if (jar == null) {
                return loaded;
            }
            FusionYaml.Resultat fusion = FusionYaml.completer(text, jar, Arrays.asList(contenus));
            if (fusion.erreur != null) {
                journal.warn(name + " : options nouvelles non ajoutées (" + fusion.erreur + "), leurs valeurs du jar s'appliquent.");
            } else if (!fusion.ajouts.isEmpty()) {
                try {
                    Files.writeString(file, fusion.texte, StandardCharsets.UTF_8,
                        StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                    loaded = asMap(new Yaml().load(FusionYaml.lecteur(fusion.texte)));
                    journal.info(name + " : " + fusion.ajouts.size() + " option(s) ajoutée(s) : " + String.join(", ", fusion.ajouts));
                } catch (IOException e) {
                    journal.warn(name + " : écriture impossible (" + e.getMessage() + "), les valeurs du jar s'appliquent aux options nouvelles.");
                }
            }
            return loaded;
        } catch (IOException | RuntimeException e) {
            throw new ReadError(name, e);
        }
    }

    private static String bundledText(String name) throws IOException {
        try (InputStream in = QueueFiles.class.getClassLoader().getResourceAsStream(name)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** La copie du jar seule ; vide si elle est absente ou illisible. */
    public static Map<?, ?> bundled(String name) {
        try (InputStream in = QueueFiles.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                return Map.of();
            }
            return asMap(new Yaml().load(FusionYaml.lecteur(new String(in.readAllBytes(), StandardCharsets.UTF_8))));
        } catch (IOException | RuntimeException e) {
            return Map.of();
        }
    }

    private static Map<?, ?> asMap(Object loaded) {
        return loaded instanceof Map<?, ?> map ? map : Map.of();
    }
}
