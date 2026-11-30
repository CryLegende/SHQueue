package org.Cry_Legende.sHQueue.core;

/** État d'un serveur à file, vu par la file. Seul ONLINE laisse entrer des joueurs. */
public enum Status {
    /** Pas encore interrogé. */
    UNKNOWN,
    /** Répond, a de la place : la file avance. */
    ONLINE,
    /** Répond mais toutes ses places sont prises. */
    FULL,
    /** Répond de nouveau depuis peu : on lui laisse le temps de finir de démarrer. */
    STARTING,
    /** Ne répond plus depuis peu. */
    RESTARTING,
    /** Ne répond plus depuis longtemps. */
    OFFLINE,
    /** Répond mais refuse tous les joueurs qu'on lui envoie. */
    REFUSING;

    /** Clé du mot affiché (messages.yml, section status). */
    public String key() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
