package org.Cry_Legende.sHQueue.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Réglages de config.yml. Une clé absente du fichier du serveur prend la valeur du config.yml du jar ; la liste des
 * files vient entièrement du fichier du serveur quand il en a une.
 */
public record Settings(
    Map<String, QueueSettings> queues,
    String defaultQueue,
    List<String> shortcuts,
    long pingIntervalMillis,
    long pingTimeoutMillis,
    int downAfterMissedPings,
    long readyAfterMillis,
    long calmAfterMillis,
    long restartingMaxMillis,
    long restartKickWaitMillis,
    long retryAfterMillis,
    int maxRefusals,
    List<String> removeReasons,
    int serverWidePlayers,
    long serverWideRetryMillis,
    long serverWideWindowMillis,
    boolean requeueOnKick,
    List<String> requeueReasons,
    String priorityUrl,
    String priorityUser,
    String priorityPassword,
    String priorityQuery,
    long priorityRefreshMillis,
    long commandCooldownMillis,
    int restartsKept,
    long restartMinMillis,
    long restartMaxMillis,
    long soonUnderMillis,
    boolean bossbarEnabled,
    String bossbarColorWaiting,
    String bossbarColorClosed,
    String bossbarColorSending,
    String bossbarOverlay
) {

    /**
     * Réglages d'une file.
     *
     * @param playersPerSend     joueurs envoyés par intervalle quand le serveur vient de rouvrir
     * @param calmPlayersPerSend joueurs envoyés par intervalle le reste du temps
     */
    public record QueueSettings(String server, String displayName, int playersPerSend, int calmPlayersPerSend, long sendIntervalMillis,
                                int maxPlayers) {

        /** Joueurs qui peuvent entrer dans un même intervalle. */
        public int perInterval(boolean calm) {
            return calm ? calmPlayersPerSend : playersPerSend;
        }
    }

    public static Settings of(Map<?, ?> file, Map<?, ?> bundled) {
        Reader r = new Reader(file, bundled);
        Map<String, QueueSettings> queues = new LinkedHashMap<>();
        Object section = r.raw("queues");
        if (section instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String server = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT);
                Map<?, ?> values = entry.getValue() instanceof Map<?, ?> m ? m : Map.of();
                int perSend = Math.max(1, (int) number(values.get("players-per-send"), 1));
                queues.put(server, new QueueSettings(
                    server,
                    text(values.get("display-name"), server),
                    perSend,
                    // jamais moins que juste après un redémarrage
                    Math.max(perSend, (int) number(values.get("calm-players-per-send"), 5)),
                    Math.max(50L, Math.round(number(values.get("send-interval-seconds"), 5.0) * 1000)),
                    (int) number(values.get("max-players"), -1)));
            }
        }
        List<String> shortcuts = new ArrayList<>();
        for (String shortcut : r.list("shortcuts")) {
            String name = shortcut.trim().toLowerCase(Locale.ROOT);
            if (!name.isEmpty() && !shortcuts.contains(name)) {
                shortcuts.add(name);
            }
        }
        return new Settings(
            Collections.unmodifiableMap(queues),
            r.text("default-queue").trim().toLowerCase(Locale.ROOT),
            List.copyOf(shortcuts),
            seconds(r.number("server-status.ping-interval-seconds"), 250),
            seconds(r.number("server-status.ping-timeout-seconds"), 250),
            Math.max(1, (int) r.number("server-status.down-after-missed-pings")),
            seconds(r.number("server-status.ready-after-seconds"), 0),
            seconds(r.number("server-status.calm-after-seconds"), 0),
            seconds(r.number("server-status.restarting-max-seconds"), 0),
            seconds(r.number("server-status.restart-kick-wait-seconds"), 0),
            seconds(r.number("refusals.retry-after-seconds"), 1000),
            Math.max(1, (int) r.number("refusals.max-refusals")),
            lower(r.list("refusals.remove-reasons")),
            Math.max(1, (int) r.number("refusals.server-wide-players")),
            seconds(r.number("refusals.server-wide-retry-seconds"), 1000),
            seconds(r.number("refusals.server-wide-window-seconds"), 1000),
            r.bool("requeue-on-kick.enabled"),
            lower(r.list("requeue-on-kick.reasons")),
            r.text("priority.database.url").trim(),
            r.text("priority.database.user").trim(),
            r.text("priority.database.password"),
            r.text("priority.database.query").trim(),
            seconds(r.number("priority.refresh-seconds"), 1000),
            seconds(r.number("command-cooldown-seconds"), 0),
            Math.max(1, (int) r.number("estimate.restarts-kept")),
            seconds(r.number("estimate.restart-min-seconds"), 0),
            seconds(r.number("estimate.restart-max-seconds"), 0),
            seconds(r.number("estimate.soon-under-seconds"), 0),
            r.bool("bossbar.enabled"),
            r.text("bossbar.color-waiting"),
            r.text("bossbar.color-closed"),
            r.text("bossbar.color-sending"),
            r.text("bossbar.overlay"));
    }

    /** Les priorités viennent d'une base : une adresse suffit (vide : aucune priorité, tout le monde à 0). */
    public boolean priorityEnabled() {
        return !priorityUrl.isEmpty() && !priorityQuery.isEmpty();
    }

    /** La file d'un serveur (nom de velocity.toml, sans tenir compte de la casse), ou null. */
    public QueueSettings queue(String server) {
        return server == null ? null : queues.get(server.toLowerCase(Locale.ROOT));
    }

    private static long seconds(double value, long minimumMillis) {
        return Math.max(minimumMillis, Math.round(value * 1000));
    }

    private static List<String> lower(List<String> values) {
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String text = value.toLowerCase(Locale.ROOT).trim();
            if (!text.isEmpty()) {
                result.add(text);
            }
        }
        return List.copyOf(result);
    }

    private static String text(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static double number(Object value, double fallback) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value != null) {
            try {
                return Double.parseDouble(String.valueOf(value).trim().replace(',', '.'));
            } catch (NumberFormatException ignored) {
                // valeur illisible : celle par défaut
            }
        }
        return fallback;
    }

    /**
     * Lecture par chemin (sections séparées par des points), le fichier du serveur d'abord, celui du jar ensuite : aussi
     * quand la valeur du serveur est du mauvais genre (« oui », un mot à la place d'une liste), comme le dit la console.
     */
    private static final class Reader {
        private final Map<?, ?> file;
        private final Map<?, ?> bundled;

        Reader(Map<?, ?> file, Map<?, ?> bundled) {
            this.file = file;
            this.bundled = bundled;
        }

        Object raw(String path) {
            Object value = lookup(file, path);
            return value != null ? value : lookup(bundled, path);
        }

        String text(String path) {
            Object value = raw(path);
            return value == null ? "" : String.valueOf(value);
        }

        double number(String path) {
            Object fromFile = lookup(file, path);
            double fallback = Settings.number(lookup(bundled, path), 0);
            return Settings.number(fromFile, fallback);
        }

        boolean bool(String path) {
            return lookup(file, path) instanceof Boolean b ? b : Boolean.TRUE.equals(lookup(bundled, path));
        }

        List<String> list(String path) {
            Object value = lookup(file, path) instanceof List<?> mine ? mine : lookup(bundled, path);
            List<String> result = new ArrayList<>();
            if (value instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null) {
                        result.add(String.valueOf(item));
                    }
                }
            }
            return result;
        }

        private static Object lookup(Map<?, ?> root, String path) {
            Object current = root;
            for (String part : path.split("\\.")) {
                if (!(current instanceof Map<?, ?> map)) {
                    return null;
                }
                current = map.get(part);
            }
            return current;
        }
    }
}
