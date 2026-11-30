package org.Cry_Legende.sHQueue.core;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Refus d'affilée d'un serveur, joueur par joueur. Un joueur refusé puis un autre qui entre : le problème venait du
 * premier. Plusieurs joueurs différents refusés sans aucune entrée entre eux : le serveur refuse tout le monde
 * (liste blanche, démarrage...), la file s'arrête un moment au lieu de sortir les joueurs un par un.
 */
public final class RefusalStreak {

    private final Set<UUID> players = new LinkedHashSet<>();
    private long pausedUntil;

    /** Un joueur est entré : la série s'arrête. */
    public void success() {
        players.clear();
        pausedUntil = 0;
    }

    /** Le serveur refuse-t-il déjà tout le monde (série au seuil) ? */
    public boolean serverWide(int threshold) {
        return players.size() >= Math.max(1, threshold);
    }

    /**
     * Un refus de plus.
     *
     * @return true si ce refus fait passer la série au seuil (le serveur refuse tout le monde à partir de maintenant)
     */
    public boolean refused(UUID player, int threshold, long now, long pauseMillis) {
        boolean already = serverWide(threshold);
        players.add(player);
        if (serverWide(threshold)) {
            pausedUntil = now + pauseMillis;
            return !already;
        }
        return false;
    }

    /** Joueurs de la série (dans l'ordre des refus). */
    public Set<UUID> players() {
        return players;
    }

    /** Envois arrêtés jusqu'à cette heure (ms) ; 0 : pas d'arrêt. */
    public long pausedUntil() {
        return pausedUntil;
    }

    public boolean paused(long now) {
        return pausedUntil > now;
    }
}
