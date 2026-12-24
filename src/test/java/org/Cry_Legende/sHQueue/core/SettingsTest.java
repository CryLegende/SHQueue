package org.Cry_Legende.sHQueue.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsTest {

    private static final Map<String, Object> JAR = Map.of("bossbar", Map.of("enabled", true),
        "requeue-on-kick", Map.of("enabled", true, "reasons", List.of("Closed")));

    /** La console dit « la valeur d'usine s'applique en attendant » : c'est bien celle du jar qui sert. */
    @Test
    void uneValeurDuMauvaisGenrePrendCelleDuJar() {
        Settings s = Settings.of(Map.of("bossbar", Map.of("enabled", "oui"),
            "requeue-on-kick", Map.of("enabled", false, "reasons", "closed")), JAR);
        assertTrue(s.bossbarEnabled());
        assertFalse(s.requeueOnKick());
        assertEquals(List.of("closed"), s.requeueReasons());
    }
}
