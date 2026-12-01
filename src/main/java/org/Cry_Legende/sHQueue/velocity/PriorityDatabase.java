package org.Cry_Legende.sHQueue.velocity;

import org.Cry_Legende.sHQueue.core.Settings;
import org.slf4j.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Lecture de la priorité d'un joueur (son niveau du réseau) dans MariaDB. Tout se passe sur un fil à part, jamais sur
 * celui de SHQueue ni sur ceux du proxy : une base lente ou arrêtée ne retient personne. Une seule connexion,
 * rouverte quand elle ne répond plus.
 * <p>
 * Le pilote est instancié directement (pas de DriverManager : il ne voit pas les classes du plugin). Cette classe n'est
 * chargée que sur le proxy ; les serveurs de jeu ne touchent jamais au pilote.
 */
final class PriorityDatabase {

    /** Après un échec, pas de nouvelle tentative pendant ce délai : les demandes suivantes sont refusées tout de suite. */
    private static final long RETRY_AFTER_FAILURE_MILLIS = 10_000;
    /** Au plus un avertissement dans le journal par ce délai. */
    private static final long WARNING_SPACING_MILLIS = 60_000;
    private static final int CONNECT_TIMEOUT_MILLIS = 3000;
    private static final int SOCKET_TIMEOUT_MILLIS = 5000;
    private static final int QUERY_TIMEOUT_SECONDS = 4;

    private final Logger logger;
    private final ExecutorService thread;

    /** Réglages en vigueur (changés par /shqueue reload, lus sur le fil de la base). */
    private volatile Settings settings;

    // Ce qui suit n'est touché que par le fil de la base
    private Connection connection;
    private String connectedWith = "";
    private long retryAt;
    private long lastWarningAt;
    private int silencedWarnings;
    private boolean failing;

    PriorityDatabase(Logger logger, Settings settings) {
        this.logger = logger;
        this.settings = settings;
        ClassLoader pluginLoader = PriorityDatabase.class.getClassLoader();
        this.thread = Executors.newSingleThreadExecutor(runnable -> {
            Thread t = new Thread(runnable, "SHQueue-Priorite");
            t.setDaemon(true);
            // le pilote cherche ses extensions (ServiceLoader) avec le chargeur du fil : celui du plugin
            t.setContextClassLoader(pluginLoader);
            return t;
        });
    }

    void configure(Settings newSettings) {
        this.settings = newSettings;
    }

    boolean enabled() {
        return settings.priorityEnabled();
    }

    /**
     * Niveau du joueur : le futur se termine toujours, sans erreur. Valeur absente (null) quand la base n'a pas
     * répondu (l'appelant garde alors ce qu'il savait) ; 0 pour un joueur que la base ne connaît pas.
     */
    CompletableFuture<Integer> fetch(String playerName) {
        CompletableFuture<Integer> result = new CompletableFuture<>();
        try {
            thread.execute(() -> {
                try {
                    result.complete(lookup(playerName));
                } catch (Throwable t) {
                    // jamais d'exception vers l'appelant : au pire, pas de réponse
                    result.complete(null);
                }
            });
        } catch (RejectedExecutionException e) {
            result.complete(null);
        }
        return result;
    }

    void close() {
        try {
            thread.execute(this::disconnect);
        } catch (RejectedExecutionException ignored) {
            // déjà arrêté : la connexion se ferme avec le proxy
        }
        thread.shutdown();
    }

    // ------------------------------------------------------------------ sur le fil de la base

    private Integer lookup(String playerName) {
        Settings current = settings;
        if (!current.priorityEnabled()) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (now < retryAt) {
            return null;
        }
        try {
            Integer level;
            try {
                level = query(current, playerName);
            } catch (SQLException first) {
                // connexion périmée (base redémarrée, délai d'inactivité dépassé) : une seconde chance sur une neuve
                disconnect();
                level = query(current, playerName);
            }
            if (failing) {
                failing = false;
                logger.info("SHQueue : la base des priorités répond de nouveau.");
            }
            return level;
        } catch (SQLException | RuntimeException e) {
            disconnect();
            failing = true;
            retryAt = System.currentTimeMillis() + RETRY_AFTER_FAILURE_MILLIS;
            warn(e);
            return null;
        }
    }

    private Integer query(Settings current, String playerName) throws SQLException {
        Connection connected = connect(current);
        try (PreparedStatement statement = connected.prepareStatement(current.priorityQuery())) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.setString(1, playerName);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Math.max(0, rows.getInt(1)) : 0;
            }
        }
    }

    private Connection connect(Settings current) throws SQLException {
        String signature = current.priorityUrl() + '\n' + current.priorityUser() + '\n' + current.priorityPassword();
        if (connection != null && !signature.equals(connectedWith)) {
            // réglages changés par un reload : on repart d'une connexion neuve
            disconnect();
        }
        if (connection != null && connection.isClosed()) {
            disconnect();
        }
        if (connection == null) {
            Properties properties = new Properties();
            properties.setProperty("user", current.priorityUser());
            properties.setProperty("password", current.priorityPassword());
            properties.setProperty("connectTimeout", String.valueOf(CONNECT_TIMEOUT_MILLIS));
            properties.setProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_MILLIS));
            properties.setProperty("tcpKeepAlive", "true");
            connection = new org.mariadb.jdbc.Driver().connect(current.priorityUrl(), properties);
            if (connection == null) {
                throw new SQLException("adresse non reconnue : " + current.priorityUrl());
            }
            // lecture seule : une requête de config.yml mal écrite ne peut rien modifier
            connection.setReadOnly(true);
            connectedWith = signature;
        }
        return connection;
    }

    private void disconnect() {
        Connection old = connection;
        connection = null;
        connectedWith = "";
        if (old != null) {
            try {
                old.close();
            } catch (SQLException | RuntimeException ignored) {
                // connexion déjà perdue
            }
        }
    }

    /** Un avertissement par minute au plus : pendant une panne, le journal n'est pas inondé. */
    private void warn(Exception error) {
        long now = System.currentTimeMillis();
        if (now - lastWarningAt < WARNING_SPACING_MILLIS) {
            silencedWarnings++;
            return;
        }
        lastWarningAt = now;
        String more = silencedWarnings > 0 ? " (" + silencedWarnings + " autre(s) échec(s) tus depuis le dernier avertissement)" : "";
        silencedWarnings = 0;
        String detail = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        detail = detail.replaceAll("\\s*\\R\\s*", " ").trim();
        if (detail.length() > 240) {
            detail = detail.substring(0, 240) + "...";
        }
        logger.warn("SHQueue : base des priorités injoignable ou requête en erreur, priorité 0 pour les joueurs inconnus : {}{}", detail, more);
    }
}
