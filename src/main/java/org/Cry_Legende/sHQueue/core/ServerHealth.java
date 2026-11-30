package org.Cry_Legende.sHQueue.core;

/**
 * Ce que l'on sait d'un serveur d'après ses réponses à la demande d'état (celle de la liste des serveurs d'un client).
 * Une seule réponse manquée ne le ferme pas (un pic de charge) : il faut {@code downAfter} échecs d'affilée.
 */
public final class ServerHealth {

    private boolean known;
    private boolean answering;
    private long answeringSince;
    private long downSince;
    private int failedPings;
    private int announcedMax = -1;
    private boolean pingInFlight;
    private long nextPingAt;

    /**
     * Le serveur a répondu.
     *
     * @return true s'il ne répondait pas avant (il vient de rouvrir)
     */
    public boolean answered(long now, int max) {
        failedPings = 0;
        announcedMax = max;
        boolean reopened = known && !answering;
        if (!known) {
            // déjà ouvert quand le proxy a démarré : prêt tout de suite
            answeringSince = 0;
        } else if (reopened) {
            answeringSince = now;
        }
        known = true;
        answering = true;
        return reopened;
    }

    /**
     * Pas de réponse.
     *
     * @return true si le serveur passe pour fermé à partir de maintenant
     */
    public boolean missed(long now, int downAfter) {
        failedPings++;
        if (!known) {
            known = true;
            answering = false;
            downSince = now;
            return true;
        }
        if (answering && failedPings >= Math.max(1, downAfter)) {
            answering = false;
            downSince = now;
            return true;
        }
        return false;
    }

    /** Le proxy n'a pas pu s'y connecter : fermé tout de suite, sans attendre les demandes d'état. */
    public boolean unreachable(long now) {
        failedPings = Math.max(failedPings, 1);
        if (known && !answering) {
            return false;
        }
        known = true;
        answering = false;
        downSince = now;
        return true;
    }

    public boolean known() {
        return known;
    }

    public boolean answering() {
        return answering;
    }

    public long answeringSince() {
        return answeringSince;
    }

    public long downSince() {
        return downSince;
    }

    /** Places annoncées par le serveur (max-players), -1 si inconnues. */
    public int announcedMax() {
        return announcedMax;
    }

    public boolean pingInFlight() {
        return pingInFlight;
    }

    public void pingInFlight(boolean inFlight) {
        this.pingInFlight = inFlight;
    }

    public long nextPingAt() {
        return nextPingAt;
    }

    public void nextPingAt(long at) {
        this.nextPingAt = at;
    }
}
