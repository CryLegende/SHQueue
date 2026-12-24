package org.Cry_Legende.sHQueue.core;

import org.Cry_Legende.socle.FichierYaml;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/** config.yml et messages.yml tels que livrés dans le jar, et la cause d'un fichier du serveur illisible. */
public final class QueueFiles {

    private QueueFiles() {
    }

    /** Le fichier du jar seul : ses valeurs servent pour une clé absente du fichier du serveur. */
    public static Map<String, Object> bundled(String name) {
        try {
            return FichierYaml.lire(name, FichierYaml.duJar(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Ce qui empêche de lire un fichier : la ligne et le problème, jamais son contenu (il a un mot de passe). */
    public static String problem(IOException e) {
        return e instanceof FichierYaml.Illisible bad ? (bad.ligne() > 0 ? "ligne " + bad.ligne() + ", " : "") + bad.probleme()
            : String.valueOf(e.getMessage());
    }
}
