package org.Cry_Legende.sHQueue.core;

import java.util.Map;

/**
 * Textes de messages.yml (codes &), avec ceux du jar pour une clé absente du fichier du serveur. Une clé vide exprès
 * dans le fichier du serveur reste vide : le message n'est pas envoyé.
 */
public final class Messages {

    private final Map<?, ?> file;
    private final Map<?, ?> bundled;

    public Messages(Map<?, ?> file, Map<?, ?> bundled) {
        this.file = file;
        this.bundled = bundled;
    }

    /** Texte d'une clé (sections séparées par des points), variables par paires : get("left", "{server}", "Opale"). */
    public String get(String key, String... replacements) {
        Object value = lookup(file, key);
        if (value == null) {
            value = lookup(bundled, key);
        }
        String text = value == null ? "" : String.valueOf(value);
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            text = text.replace(replacements[i], replacements[i + 1]);
        }
        return text;
    }

    private static Object lookup(Map<?, ?> root, String key) {
        Object current = root;
        for (String part : key.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current instanceof Map<?, ?> ? null : current;
    }
}
