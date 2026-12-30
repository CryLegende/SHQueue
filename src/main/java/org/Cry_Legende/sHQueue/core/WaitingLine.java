package org.Cry_Legende.sHQueue.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * File d'attente d'un serveur : l'ordre d'arrivée, rangé par priorité (la plus haute devant, l'ordre d'arrivée entre
 * priorités égales). Un joueur refusé garde sa place mais ne bloque personne : tant que son nouvel essai n'est pas
 * dû, il est sauté et les suivants passent.
 * <p>
 * Pas de verrou : la file n'est lue et modifiée que par le fil de SHQueue.
 */
public final class WaitingLine {

    /** Un joueur en file. */
    public static final class Entry {
        private final UUID id;
        private final String name;
        private int priority;
        private final long joinedAt;
        private int joinPosition;
        private int failures;
        private long retryAt;
        private String lastReason = "";
        private boolean sending;
        private long sendingSince;
        private boolean sendingNoticeDue = true;
        private boolean turn;
        private final Countdown countdown = new Countdown();

        Entry(UUID id, String name, int priority, long joinedAt) {
            this.id = id;
            this.name = name;
            this.priority = priority;
            this.joinedAt = joinedAt;
        }

        /** Le temps d'attente montré à ce joueur. */
        public Countdown countdown() {
            return countdown;
        }

        public UUID id() {
            return id;
        }

        public String name() {
            return name;
        }

        public int priority() {
            return priority;
        }

        public long joinedAt() {
            return joinedAt;
        }

        /** Place à l'arrivée : sert à remplir la barre au fil de l'attente. */
        public int joinPosition() {
            return joinPosition;
        }

        /** Refus d'affilée de ce joueur par le serveur. */
        public int failures() {
            return failures;
        }

        /** Heure (ms) avant laquelle on ne lui fait pas de nouvel essai ; 0 : aucun délai. */
        public long retryAt() {
            return retryAt;
        }

        /** Raison du dernier refus, vide s'il n'y en a pas eu. */
        public String lastReason() {
            return lastReason;
        }

        public boolean sending() {
            return sending;
        }

        public long sendingSince() {
            return sendingSince;
        }

        /** Peut être envoyé maintenant : pas d'envoi en cours, pas de nouvel essai à attendre. */
        public boolean eligible(long now) {
            return !sending && retryAt <= now;
        }

        public void startSending(long now) {
            sending = true;
            sendingSince = now;
        }

        /** Envoi terminé sans entrer, sans faute du joueur (serveur injoignable, autre connexion en cours). */
        public void sendingAborted(long retryAt) {
            sending = false;
            this.retryAt = Math.max(this.retryAt, retryAt);
        }

        /** Refusé par le serveur : un essai de plus, le prochain pas avant {@code retryAt}. */
        public void refused(String reason, long retryAt) {
            sending = false;
            failures++;
            lastReason = reason == null ? "" : reason;
            this.retryAt = retryAt;
            sendingNoticeDue = true;
        }

        /**
         * Vrai une fois depuis l'entrée en file ou depuis le dernier refus : « c'est votre tour » n'est pas répété quand
         * un envoi est repoussé sans refus (joueur déjà en train de changer de serveur).
         */
        public boolean takeSendingNotice() {
            boolean due = sendingNoticeDue;
            sendingNoticeDue = false;
            return due;
        }

        /** Il doit attendre son tour : d'autres passent avant lui, ou le serveur est plein. */
        public void waitsForTurn() {
            turn = true;
        }

        public boolean waitedForTurn() {
            return turn;
        }

        /** Le refus ne venait pas de lui (le serveur refusait tout le monde) : il ne compte pas. */
        public void forgiveLastFailure() {
            if (failures > 0) {
                failures--;
            }
            retryAt = 0;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Map<UUID, Entry> byId = new HashMap<>();

    /**
     * Ajoute un joueur derrière tous ceux qui ont au moins sa priorité.
     *
     * @return sa place (1 = premier), ou sa place actuelle s'il est déjà en file
     */
    public int add(UUID id, String name, int priority, long now) {
        Entry existing = byId.get(id);
        if (existing != null) {
            return position(id);
        }
        Entry entry = new Entry(id, name, priority, now);
        int index = insertionIndex(entry);
        entries.add(index, entry);
        byId.put(id, entry);
        entry.joinPosition = index + 1;
        return index + 1;
    }

    /**
     * Nouvelle priorité d'un joueur en file (ses droits connus plus tard) : il change de place, en gardant son heure
     * d'arrivée parmi les joueurs de même priorité.
     *
     * @return true si sa priorité a changé
     */
    public boolean reprioritize(UUID id, int priority) {
        Entry entry = byId.get(id);
        if (entry == null || entry.priority == priority) {
            return false;
        }
        entries.remove(entry);
        entry.priority = priority;
        int index = insertionIndex(entry);
        entries.add(index, entry);
        entry.joinPosition = Math.max(entry.joinPosition, index + 1);
        return true;
    }

    /** Ordre de la file : priorité la plus haute d'abord, puis l'heure d'arrivée. */
    private int insertionIndex(Entry entry) {
        int index = entries.size();
        while (index > 0) {
            Entry before = entries.get(index - 1);
            if (before.priority > entry.priority
                || (before.priority == entry.priority && before.joinedAt <= entry.joinedAt)) {
                break;
            }
            index--;
        }
        return index;
    }

    public Entry get(UUID id) {
        return byId.get(id);
    }

    public boolean contains(UUID id) {
        return byId.containsKey(id);
    }

    public Entry remove(UUID id) {
        Entry entry = byId.remove(id);
        if (entry != null) {
            entries.remove(entry);
        }
        return entry;
    }

    /** Place du joueur (1 = premier), -1 s'il n'est pas en file. */
    public int position(UUID id) {
        Entry entry = byId.get(id);
        return entry == null ? -1 : entries.indexOf(entry) + 1;
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Les joueurs dans l'ordre de la file (vue en lecture seule). */
    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /** Le premier joueur qui peut partir maintenant, ou null. */
    public Entry firstEligible(long now) {
        for (Entry entry : entries) {
            if (entry.eligible(now)) {
                return entry;
            }
        }
        return null;
    }

    /** Joueurs en cours d'envoi. */
    public int sendingCount() {
        int count = 0;
        for (Entry entry : entries) {
            if (entry.sending) {
                count++;
            }
        }
        return count;
    }
}
