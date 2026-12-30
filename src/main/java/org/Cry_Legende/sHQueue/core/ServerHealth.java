package org.Cry_Legende.sHQueue.core;

/**
 * Ce que l'on sait d'un serveur d'après ses réponses à la demande d'état (celle de la liste des serveurs d'un client).
 * Une seule réponse manquée ne le ferme pas (un pic de charge) : il faut {@code downAfter} échecs d'affilée.
 * <p>
 * Un serveur qui expulse ses joueurs pour redémarrer répond parfois encore pendant son arrêt : il est tenu pour fermé
 * jusqu'à ce qu'il ait vraiment cessé de répondre, au plus {@code maxWait}.
 */
public final class ServerHealth {

    private boolean known;
    private boolean answering;
    private long answeringSince;
    private long downSince;
    /** Début de la coupure en cours (annonce du redémarrage, sinon fermeture), 0 si le proxy ne l'a pas vu. */
    private long outageStart;
    private long lastOutage;
    private int failedPings;
    private int announcedMax = -1;
    private boolean pingInFlight;
    private long nextPingAt;
    private long restartAnnouncedAt;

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
            lastOutage = outageStart > 0 ? now - outageStart : 0;
            outageStart = 0;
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
            close(now);
            return true;
        }
        return false;
    }

    /** Le port du serveur refuse les connexions : fermé tout de suite, sans attendre les demandes d'état. */
    public boolean unreachable(long now) {
        failedPings = Math.max(failedPings, 1);
        if (known && !answering) {
            return false;
        }
        known = true;
        close(now);
        return true;
    }

    /**
     * Le serveur expulse ses joueurs pour redémarrer.
     *
     * @return true si l'annonce est nouvelle (pour ne l'écrire qu'une fois dans le journal)
     */
    public boolean restartAnnounced(long now, long maxWaitMillis) {
        if (!answering) {
            return false;
        }
        boolean fresh = !awaitingRestart(now, maxWaitMillis);
        if (fresh) {
            restartAnnouncedAt = now;
        }
        return fresh;
    }

    /** Redémarrage annoncé, serveur pas encore fermé (dans la limite de {@code maxWaitMillis}). */
    public boolean awaitingRestart(long now, long maxWaitMillis) {
        return answering && restartAnnouncedAt > 0 && now - restartAnnouncedAt < maxWaitMillis;
    }

    private void close(long now) {
        outageStart = answering ? (restartAnnouncedAt > 0 ? restartAnnouncedAt : now) : 0;
        answering = false;
        downSince = now;
        restartAnnouncedAt = 0;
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

    /** Ouvert depuis au moins {@code after} ms, ou déjà ouvert quand le proxy a démarré : le redémarrage est loin. */
    public boolean calm(long now, long after) {
        return answering && now - answeringSince >= after;
    }

    public long downSince() {
        return downSince;
    }

    /** Début de la coupure en cours, y compris le redémarrage annoncé ; 0 s'il n'est pas connu. */
    public long outageStart() {
        return answering ? restartAnnouncedAt : outageStart;
    }

    /** Durée de la dernière coupure vue en entier (ms), 0 si aucune. */
    public long lastOutage() {
        return lastOutage;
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
