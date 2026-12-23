package org.Cry_Legende.sHQueue.core;

/**
 * Le temps d'attente montré à un joueur en file. Il descend seconde après seconde et ne remonte que pour une raison :
 * le joueur a reculé dans la file, ou le serveur vient de tomber.
 */
public final class Countdown {

    private long deadline = -1;
    private long shown;
    private int position;

    /**
     * @param estimate attente calculée maintenant (ms)
     * @param position place du joueur
     * @param isDown   serveur fermé : le calcul (qui ne fait que baisser) est montré tel quel
     * @param frozen   serveur plein : rien n'avance, le temps ne descend pas tout seul
     * @return le temps à montrer (ms), jamais négatif
     */
    public long update(long now, long estimate, int position, boolean isDown, boolean frozen) {
        long value = Math.max(0, estimate);
        boolean reset = deadline < 0 || position > this.position || isDown;
        if (!reset) {
            value = Math.min(value, frozen ? shown : Math.max(0, deadline - now));
        }
        this.position = position;
        shown = value;
        deadline = now + value;
        return value;
    }

    /** Rien à montrer : le prochain calcul repart de zéro. */
    public void clear() {
        deadline = -1;
    }
}
