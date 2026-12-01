package org.Cry_Legende.sHQueue.velocity;

import org.Cry_Legende.sHQueue.core.QueueFiles;
import org.Cry_Legende.sHQueue.core.Settings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.Logger;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** La lecture des priorités ne bloque ni ne fait de bruit quand la base est absente (aucune vraie base ici). */
class PriorityDatabaseTest {

    /** Un journal qui garde les avertissements. */
    private static Logger journal(List<String> warnings) {
        return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[] {Logger.class}, (proxy, method, args) -> {
            if (method.getName().equals("warn") && args != null && args.length > 0) {
                warnings.add(String.valueOf(args[0]));
            }
            return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
        });
    }

    private static Settings settings(String url) {
        return Settings.of(Map.of("priority", Map.of("database", Map.of("url", url, "user", "x", "password", "y"))),
            QueueFiles.bundled("config.yml"));
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void unreachableDatabaseGivesNoAnswerAndOneWarning() throws Exception {
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        PriorityDatabase database = new PriorityDatabase(journal(warnings), settings("jdbc:mariadb://127.0.0.1:1/none"));
        try {
            assertTrue(database.enabled());
            assertNull(database.fetch("Joueur").get(15, TimeUnit.SECONDS));
            assertEquals(1, warnings.size());
            // pause après un échec : les demandes suivantes sont refusées tout de suite, sans nouvel avertissement
            for (int i = 0; i < 5; i++) {
                assertNull(database.fetch("Joueur" + i).get(2, TimeUnit.SECONDS));
            }
            assertEquals(1, warnings.size());
        } finally {
            database.close();
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void emptyUrlMeansNoPriorityAndNoNoise() throws Exception {
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        PriorityDatabase database = new PriorityDatabase(journal(warnings), settings(""));
        try {
            assertFalse(database.enabled());
            assertNull(database.fetch("Joueur").get(5, TimeUnit.SECONDS));
            assertTrue(warnings.isEmpty());
        } finally {
            database.close();
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void closedDatabaseAnswersNothingWithoutFailing() throws Exception {
        PriorityDatabase database = new PriorityDatabase(journal(new ArrayList<>()), settings("jdbc:mariadb://127.0.0.1:1/none"));
        database.close();
        assertNull(database.fetch("Joueur").get(5, TimeUnit.SECONDS));
    }
}
