package org.Cry_Legende.sHQueue.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EstimateTest {

    @Test
    void countdownGoesDownAndOnlyRisesForAReason() {
        Countdown c = new Countdown();
        assertEquals(50_000, c.update(0, 50_000, 10, false, false));
        // même place, même calcul : le temps descend
        assertEquals(47_000, c.update(3_000, 50_000, 10, false, false));
        // un joueur passe devant : il remonte
        assertEquals(55_000, c.update(4_000, 55_000, 11, false, false));
        // jamais négatif
        assertEquals(0, c.update(200_000, 40_000, 11, false, false));
        // le serveur tombe : le calcul du redémarrage s'applique
        assertEquals(90_000, c.update(201_000, 90_000, 11, true, false));
    }

    @Test
    void fullServerDoesNotCountDown() {
        Countdown c = new Countdown();
        c.update(0, 25_000, 5, false, true);
        assertEquals(25_000, c.update(60_000, 25_000, 5, false, true));
        assertEquals(20_000, c.update(61_000, 20_000, 4, false, true));
    }

    @Test
    void historyKeepsMedianAndIgnoresOutliers(@TempDir Path dir) throws Exception {
        RestartHistory history = new RestartHistory(dir.resolve("r.txt"));
        assertEquals(-1, history.typical("opale"));
        assertFalse(history.record("opale", 5_000, 20_000, 900_000, 3));
        assertFalse(history.record("opale", 3_600_000, 20_000, 900_000, 3));
        for (long millis : new long[] {400_000, 100_000, 110_000, 120_000}) {
            assertTrue(history.record("opale", millis, 20_000, 900_000, 3));
        }
        assertEquals(110_000, history.typical("opale"));
        history.save();
        RestartHistory read = new RestartHistory(dir.resolve("r.txt"));
        read.load();
        assertEquals(110_000, read.typical("opale"));
    }

    @Test
    void outageStartsAtTheAnnouncementAndIsUnknownAtProxyStart() {
        ServerHealth health = new ServerHealth();
        health.missed(1_000, 3);
        assertEquals(0, health.outageStart());
        health.answered(5_000, 100);
        assertEquals(0, health.lastOutage());
        health.restartAnnounced(10_000, 60_000);
        assertEquals(10_000, health.outageStart());
        health.unreachable(12_000);
        assertEquals(10_000, health.outageStart());
        health.answered(100_000, 100);
        assertEquals(90_000, health.lastOutage());
    }
}
