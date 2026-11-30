package org.Cry_Legende.sHQueue.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Refus d'affilée d'un serveur, joueur par joueur. Un joueur refusé puis un autre qui entre : le problème venait du
 * premier. Plusieurs joueurs différents refusés sans aucune entrée entre eux : le serveur refuse tout le monde
 * (liste blanche, démarrage...), la file s'arrête un moment au lieu de sortir les joueurs un par un. Un refus trop
 * ancien sort de la série : des refus isolés étalés sur des heures ne font pas une série.
 */
public final class RefusalStreak {

    private final Map<UUID, Long> players = new LinkedHashMap<>();
    private long pausedUntil;

    /** Un joueur est entré : la série s'arrête. */
    public void success() {
        players.clear();
        pausedUntil = 0;
    }

    /** Oublie les refus plus anciens que {@code windowMillis}. */
    public void prune(long now, long windowMillis) {
        players.values().removeIf(at -> now - at > windowMillis);
    }

    /** Le serveur refuse-t-il tout le monde (série au seuil) ? */
    public boolean serverWide(int threshold) {
        return players.size() >= Math.max(1, threshold);
    }

    /**
     * Un refus de plus (à appeler après {@link #prune}).
     *
     * @return true si ce refus fait passer la série au seuil (le serveur refuse tout le monde à partir de maintenant)
     */
    public boolean refused(UUID player, int threshold, long now, long pauseMillis) {
        boolean already = serverWide(threshold);
        players.remove(player);
        players.put(player, now);
        if (serverWide(threshold)) {
            pausedUntil = now + pauseMillis;
            return !already;
        }
        return false;
    }

    /** Joueurs de la série (dans l'ordre des refus). */
    public Set<UUID> players() {
        return players.keySet();
    }

    /** Envois arrêtés jusqu'à cette heure (ms) ; 0 : pas d'arrêt. */
    public long pausedUntil() {
        return pausedUntil;
    }

    public boolean paused(long now) {
        return pausedUntil > now;
    }
}
