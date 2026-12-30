package org.Cry_Legende.sHQueue.core;

import org.Cry_Legende.socle.FusionYaml;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueueCoreTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private static final UUID C = UUID.randomUUID();
    private static final UUID D = UUID.randomUUID();

    @Test
    void priorityThenArrivalOrder() {
        WaitingLine line = new WaitingLine();
        assertEquals(1, line.add(A, "A", 0, 0));
        assertEquals(2, line.add(B, "B", 0, 1));
        // priorité 3 : devant les deux joueurs sans priorité
        assertEquals(1, line.add(C, "C", 3, 2));
        // priorité 3 aussi : derrière C (arrivé avant), devant A et B
        assertEquals(2, line.add(D, "D", 3, 3));
        assertEquals(1, line.position(C));
        assertEquals(2, line.position(D));
        assertEquals(3, line.position(A));
        assertEquals(4, line.position(B));
        // déjà en file : sa place, pas de doublon
        assertEquals(3, line.add(A, "A", 9, 4));
        assertEquals(4, line.size());
    }

    @Test
    void laterKnownPriorityMovesThePlayerKeepingArrivalOrder() {
        WaitingLine line = new WaitingLine();
        line.add(A, "A", 2, 0);
        line.add(B, "B", 0, 10);
        line.add(C, "C", 0, 20);
        // priorité de C connue après coup (arrivée sur un serveur avec LuckPerms) : 2, comme A, mais arrivé après A
        assertTrue(line.reprioritize(C, 2));
        assertEquals(1, line.position(A));
        assertEquals(2, line.position(C));
        assertEquals(3, line.position(B));
        // B passe à 2 aussi : il est arrivé avant C, il passe devant lui
        assertTrue(line.reprioritize(B, 2));
        assertEquals(2, line.position(B));
        assertEquals(3, line.position(C));
        assertFalse(line.reprioritize(B, 2));
    }

    @Test
    void refusedPlayerDoesNotBlockTheOthers() {
        WaitingLine line = new WaitingLine();
        line.add(A, "A", 0, 0);
        line.add(B, "B", 0, 0);
        WaitingLine.Entry first = line.firstEligible(1000);
        assertSame(line.get(A), first);
        first.startSending(1000);
        // A est en cours d'envoi : B peut partir en même temps
        assertSame(line.get(B), line.firstEligible(1000));
        first.refused("Outdated client", 11_000);
        // A garde la première place mais B passe pendant son délai
        assertEquals(1, line.position(A));
        assertSame(line.get(B), line.firstEligible(5000));
        // délai écoulé : A est de nouveau le premier
        assertSame(line.get(A), line.firstEligible(11_000));
        assertEquals(1, line.get(A).failures());
        assertEquals("Outdated client", line.get(A).lastReason());
    }

    @Test
    void nobodyEligibleWhileEveryoneWaitsForARetry() {
        WaitingLine line = new WaitingLine();
        line.add(A, "A", 0, 0);
        line.get(A).refused("x", 10_000);
        assertNull(line.firstEligible(9_999));
        line.get(A).forgiveLastFailure();
        assertEquals(0, line.get(A).failures());
        assertSame(line.get(A), line.firstEligible(9_999));
    }

    @Test
    void sendWindowLimitsEntriesPerInterval() {
        SendWindow window = new SendWindow();
        assertTrue(window.tryTake(0, 5000, 2));
        assertTrue(window.tryTake(100, 5000, 2));
        assertFalse(window.available(4999, 5000, 2));
        assertFalse(window.tryTake(4999, 5000, 2));
        assertTrue(window.available(5000, 5000, 2));
        assertTrue(window.tryTake(5000, 5000, 2));
        // envoi qui n'a pas eu lieu : la place revient au suivant dans le même créneau
        assertTrue(window.tryTake(5100, 5000, 2));
        assertFalse(window.available(5200, 5000, 2));
        window.release();
        assertTrue(window.tryTake(5200, 5000, 2));
    }

    @Test
    void calmComesBackSomeTimeAfterAReopening() {
        ServerHealth health = new ServerHealth();
        // déjà ouvert quand le proxy démarre : personne n'est espacé
        health.answered(1_000_000, 320);
        assertTrue(health.calm(1_000_000, 120_000));
        health.missed(1_001_000, 1);
        assertFalse(health.calm(1_001_000, 120_000));
        // il vient de rouvrir : un à un, jusqu'à deux minutes plus tard
        assertTrue(health.answered(1_050_000, 320));
        assertFalse(health.calm(1_050_000, 120_000));
        assertFalse(health.calm(1_169_999, 120_000));
        assertTrue(health.calm(1_170_000, 120_000));
    }

    @Test
    void sendWindowFollowsAWiderPace() {
        SendWindow window = new SendWindow();
        assertTrue(window.tryTake(0, 2000, 1));
        assertFalse(window.available(500, 2000, 1));
        // le calme revient pendant l'intervalle : les suivants entrent sans attendre le prochain
        assertTrue(window.available(500, 2000, 3));
        assertTrue(window.tryTake(500, 2000, 3));
        assertTrue(window.tryTake(600, 2000, 3));
        assertFalse(window.tryTake(700, 2000, 3));
    }

    @Test
    void oldRefusalsLeaveTheStreak() {
        RefusalStreak streak = new RefusalStreak();
        streak.refused(A, 3, 0, 30_000);
        streak.refused(B, 3, 150_000, 30_000);
        // trois refus isolés étalés sur plus de 5 minutes ne font pas une série
        streak.prune(400_000, 300_000);
        assertFalse(streak.refused(C, 3, 400_000, 30_000));
        assertEquals(2, streak.players().size());
        assertFalse(streak.paused(400_001));
    }

    @Test
    void restartKickKeepsTheServerClosedUntilItStops() {
        ServerHealth health = new ServerHealth();
        health.answered(0, 320);
        assertTrue(health.restartAnnounced(1000, 60_000));
        // l'annonce se répète pour chaque joueur expulsé : une seule ligne de journal
        assertFalse(health.restartAnnounced(1100, 60_000));
        assertTrue(health.awaitingRestart(5000, 60_000));
        // le serveur cesse de répondre puis rouvre : l'annonce est finie
        health.missed(6000, 1);
        health.answered(90_000, 320);
        assertFalse(health.awaitingRestart(90_001, 60_000));
        // annonce jamais suivie d'un arrêt : oubliée au bout du délai
        assertTrue(health.restartAnnounced(100_000, 60_000));
        assertFalse(health.awaitingRestart(160_000, 60_000));
    }

    @Test
    void sendingNoticeOncePerRealAttempt() {
        WaitingLine line = new WaitingLine();
        line.add(A, "A", 0, 0);
        WaitingLine.Entry entry = line.get(A);
        assertTrue(entry.takeSendingNotice());
        // envoi repoussé sans refus : pas de nouveau « c'est votre tour »
        entry.sendingAborted(1000);
        assertFalse(entry.takeSendingNotice());
        entry.refused("x", 2000);
        assertTrue(entry.takeSendingNotice());
    }

    @Test
    void oneBadPlayerIsNotAServerWideRefusal() {
        RefusalStreak streak = new RefusalStreak();
        assertFalse(streak.refused(A, 3, 0, 30_000));
        // le même joueur refusé encore : toujours un seul joueur dans la série
        assertFalse(streak.refused(A, 3, 10_000, 30_000));
        assertFalse(streak.serverWide(3));
        streak.success();
        assertTrue(streak.players().isEmpty());
    }

    @Test
    void threeDifferentPlayersRefusedPauseTheQueue() {
        RefusalStreak streak = new RefusalStreak();
        assertFalse(streak.refused(A, 3, 0, 30_000));
        assertFalse(streak.refused(B, 3, 100, 30_000));
        assertTrue(streak.refused(C, 3, 200, 30_000));
        assertTrue(streak.paused(29_000));
        assertFalse(streak.paused(30_200));
        // l'essai après la pause est refusé aussi : nouvelle pause, sans repasser le seuil
        assertFalse(streak.refused(D, 3, 31_000, 30_000));
        assertTrue(streak.paused(60_000));
        streak.success();
        assertFalse(streak.paused(60_000));
        assertFalse(streak.serverWide(3));
    }

    @Test
    void serverHealthNeedsSeveralMissedPings() {
        ServerHealth health = new ServerHealth();
        // déjà ouvert au démarrage du proxy : prêt tout de suite
        assertFalse(health.answered(1000, 320));
        assertEquals(0, health.answeringSince());
        assertFalse(health.missed(2000, 3));
        assertFalse(health.missed(3000, 3));
        assertTrue(health.answering());
        assertTrue(health.missed(4000, 3));
        assertFalse(health.answering());
        assertEquals(4000, health.downSince());
        // réouverture : l'heure compte pour le délai avant le premier envoi
        assertTrue(health.answered(9000, 320));
        assertEquals(9000, health.answeringSince());
        assertEquals(320, health.announcedMax());
        // connexion impossible : fermé tout de suite
        assertTrue(health.unreachable(9500));
        assertFalse(health.answering());
    }

    @Test
    void settingsFallBackOnTheBundledFile() {
        Map<?, ?> bundled = QueueFiles.bundled("config.yml");
        Settings settings = Settings.of(Map.of("queues", Map.of("Opale", Map.of("display-name", "&6Opale"))), bundled);
        Settings.QueueSettings opale = settings.queue("OPALE");
        assertEquals("opale", opale.server());
        assertEquals("&6Opale", opale.displayName());
        assertEquals(1, opale.playersPerSend());
        assertEquals(5000, opale.sendIntervalMillis());
        assertNull(settings.queue("jeu"));
        assertEquals(3, settings.maxRefusals());
        assertTrue(settings.removeReasons().contains("banni"));
        assertTrue(settings.requeueReasons().contains("redémarre"));
        assertEquals(60_000, settings.restartKickWaitMillis());
        assertEquals(300_000, settings.serverWideWindowMillis());
    }

    @Test
    void priorityComesFromTheDatabaseSettings() {
        Map<?, ?> bundled = QueueFiles.bundled("config.yml");
        // fichier d'un proxy d'avant la 1.2 : seul priority.max-level, que plus rien ne lit ; la section base vient du jar
        Settings old = Settings.of(Map.of("priority", Map.of("max-level", 100)), bundled);
        assertTrue(old.priorityUrl().startsWith("jdbc:mariadb://"));
        assertEquals("", old.priorityUser());
        assertEquals("SELECT level FROM shnetworklevel WHERE name = ?", old.priorityQuery());
        assertEquals(300_000, old.priorityRefreshMillis());
        assertTrue(old.priorityEnabled());
        // réglages du serveur : ils l'emportent, le reste vient du jar
        Settings own = Settings.of(Map.of("priority", Map.of(
            "database", Map.of("url", "jdbc:mariadb://10.0.0.5:3306/Global", "user", "queue", "password", "s3cret"),
            "refresh-seconds", 30)), bundled);
        assertEquals("jdbc:mariadb://10.0.0.5:3306/Global", own.priorityUrl());
        assertEquals("queue", own.priorityUser());
        assertEquals("s3cret", own.priorityPassword());
        assertEquals("SELECT level FROM shnetworklevel WHERE name = ?", own.priorityQuery());
        assertEquals(30_000, own.priorityRefreshMillis());
        // adresse vide : pas de priorité
        Settings off = Settings.of(Map.of("priority", Map.of("database", Map.of("url", ""))), bundled);
        assertFalse(off.priorityEnabled());
        // un délai absurde ne descend pas sous la seconde
        Settings tiny = Settings.of(Map.of("priority", Map.of("refresh-seconds", 0)), bundled);
        assertEquals(1000, tiny.priorityRefreshMillis());
    }

    @Test
    void anOlderProxyFileGainsTheDatabaseSectionAndKeepsItsOwnValues() throws Exception {
        String old = """
            queues:
              opale:
                display-name: "&6Opale"
            priority:
              # Plus haute priorité cherchée dans le LuckPerms du proxy
              max-level: 100
            command-cooldown-seconds: 7
            """;
        String jar;
        try (java.io.InputStream in = QueueCoreTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            jar = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        FusionYaml.Resultat fusion = FusionYaml.completer(old, jar, java.util.List.of("queues"));
        assertNull(fusion.erreur);
        assertTrue(fusion.ajouts.contains("priority.database"));
        assertTrue(fusion.ajouts.contains("priority.refresh-seconds"));
        // ce que le serveur avait reste en place (l'option retirée du jar n'est pas supprimée, plus rien ne la lit)
        assertTrue(fusion.texte.contains("max-level: 100"));
        assertTrue(fusion.texte.contains("command-cooldown-seconds: 7"));
        Settings settings = Settings.of(new org.yaml.snakeyaml.Yaml().load(fusion.texte), QueueFiles.bundled("config.yml"));
        assertEquals("SELECT level FROM shnetworklevel WHERE name = ?", settings.priorityQuery());
        assertEquals(300_000, settings.priorityRefreshMillis());
        assertEquals(7000, settings.commandCooldownMillis());
    }

    @Test
    void messagesFallBackOnTheBundledFile() {
        Messages messages = new Messages(Map.of("left", ""), QueueFiles.bundled("messages.yml"));
        assertEquals("", messages.get("left"));
        assertTrue(messages.get("bossbar.sending", "{server}", "Opale").contains("Opale"));
        assertEquals("12 s", messages.get("eta.seconds", "{seconds}", "12"));
    }
}
