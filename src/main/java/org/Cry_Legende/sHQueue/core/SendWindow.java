package org.Cry_Legende.sHQueue.core;

/**
 * Cadence des entrées sur un serveur : au plus {@code perWindow} joueurs par intervalle, qu'ils sortent de la file ou
 * qu'ils entrent tout de suite parce que personne n'attendait. L'intervalle démarre au premier joueur envoyé.
 */
public final class SendWindow {

    private long windowStart = Long.MIN_VALUE / 2;
    private int used;

    /** Une place dans l'intervalle en cours (ou dans un nouvel intervalle) ; la prend si elle existe. */
    public boolean tryTake(long now, long intervalMillis, int perWindow) {
        roll(now, intervalMillis);
        if (used >= Math.max(1, perWindow)) {
            return false;
        }
        used++;
        return true;
    }

    /** Rend la place prise par un envoi qui n'a pas eu lieu (le joueur était déjà en train de changer de serveur). */
    public void release() {
        if (used > 0) {
            used--;
        }
    }

    /** Une place existe-t-elle sans la prendre. */
    public boolean available(long now, long intervalMillis, int perWindow) {
        return now - windowStart >= intervalMillis || used < Math.max(1, perWindow);
    }

    /** Heure (ms) du prochain intervalle. */
    public long nextWindowAt(long intervalMillis) {
        return windowStart + intervalMillis;
    }

    private void roll(long now, long intervalMillis) {
        if (now - windowStart >= intervalMillis) {
            windowStart = now;
            used = 0;
        }
    }
}
