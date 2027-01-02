package org.Cry_Legende.sHQueue.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.Cry_Legende.sHQueue.core.Messages;
import org.Cry_Legende.sHQueue.core.QueueProtocol;
import org.Cry_Legende.sHQueue.core.RefusalStreak;
import org.Cry_Legende.sHQueue.core.RestartHistory;
import org.Cry_Legende.sHQueue.core.ServerHealth;
import org.Cry_Legende.sHQueue.core.Settings;
import org.Cry_Legende.sHQueue.core.Status;
import org.Cry_Legende.sHQueue.core.WaitingLine;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Les files d'attente. Tout leur état vit sur un seul fil (« SHQueue ») : les événements du proxy, les commandes, les
 * réponses des serveurs et les résultats des envois y sont déposés et traités dans l'ordre, sans verrou. Rien
 * n'attend sur un fil du proxy : interrogations et envois sont asynchrones.
 */
final class QueueService {


    /** Un joueur expulsé pour redémarrage n'est remis en file que s'il arrive ailleurs dans ce délai. */
    private static final long REQUEUE_WINDOW_MILLIS = 120_000;
    /** Sécurité : un envoi resté sans réponse du proxy depuis ce délai est oublié et le joueur reprend sa place. */
    private static final long SENDING_TIMEOUT_MILLIS = 60_000;
    private static final long TICK_MILLIS = 250;
    private static final long DISPLAY_REFRESH_MILLIS = 1000;
    /** Écart minimum entre deux rappels « déjà en file » au même joueur. */
    private static final long NOTICE_SPACING_MILLIS = 3000;
    private static final int REASON_MAX_LENGTH = 160;
    private static final int LIST_MAX_NAMES = 30;
    /** Temps d'entrée d'un joueur tant que le proxy n'en a mesuré aucun. */
    private static final long FIRST_ENTRY_MILLIS = 2000;
    /** Après une réouverture, temps laissé à la moitié des joueurs pour être de retour : au-delà, la durée est estimée. */
    private static final long LEARNING_MILLIS = 60_000;
    /** Un redémarrage plus long que d'habitude de tant de ms le dit, au lieu de promettre « d'un instant à l'autre ». */
    private static final long LONGER_MILLIS = 15_000;
    private static final long UNKNOWN = -1;
    private static final long LONGER = -2;

    private enum Source {
        COMMAND,
        CONNECTION,
        REQUEUE,
        ADMIN
    }

    /** Une file et son serveur. */
    private static final class Line {
        final String server;
        Settings.QueueSettings settings;
        final WaitingLine waiting = new WaitingLine();
        final ServerHealth health = new ServerHealth();
        final RefusalStreak refusals = new RefusalStreak();
        /** Joueurs envoyés sans passer par la file (personne n'attendait), avec l'heure de l'envoi. */
        final Map<UUID, Long> directSends = new HashMap<>();
        Status lastStatus = Status.UNKNOWN;
        boolean dirty = true;
        /** Temps que met un joueur à entrer ces derniers temps (ms) : la cadence du serveur, pour ceux qui attendent leur tour. */
        long entryMillis = FIRST_ENTRY_MILLIS;
        /** Début de la dernière coupure vue en entier, et réouverture qui l'a finie. */
        long outageStart;
        long reopenedAt;
        /** Joueurs attendus et revenus depuis cette réouverture ; on n'apprend plus quand {@code learning} est faux. */
        int expected;
        int back;
        boolean learning;

        Line(Settings.QueueSettings settings) {
            this.server = settings.server();
            this.settings = settings;
        }

        /** Joueurs à la porte : envoyés et pas encore entrés. Un jeu trop long à charger n'y compte plus. */
        int entering(long now) {
            int count = 0;
            for (WaitingLine.Entry entry : waiting.entries()) {
                if (entry.sending() && now - entry.sendingSince() < settings.slowEntryMillis()) {
                    count++;
                }
            }
            for (long at : directSends.values()) {
                if (now - at < settings.slowEntryMillis()) {
                    count++;
                }
            }
            return count;
        }

        boolean doorFree(long now) {
            return entering(now) < settings.enteringAtOnce();
        }

        /** Un joueur est entré, {@code millis} après son envoi. */
        void entered(long millis) {
            entryMillis = (entryMillis * 7 + Math.max(50, millis) * 3) / 10;
        }
    }

    /** Joueur à mettre en file dès son arrivée ailleurs : expulsé pour un redémarrage, ou venu se connecter quand le serveur ne pouvait pas le recevoir. */
    private record Requeue(String server, long at, Source source) {
    }

    /** Niveau lu dans la base, avec l'heure de la lecture. */
    private record Level(int value, long at) {
    }

    private final ProxyServer proxy;
    private final Logger logger;
    private final ScheduledExecutorService thread;
    private final PriorityDatabase database;
    private final Display display = new Display();
    private final RestartHistory restarts;

    private Settings settings;
    private Messages messages;
    private final Map<String, Line> lines = new LinkedHashMap<>();
    private final Map<UUID, Line> queuedIn = new HashMap<>();
    private final Map<UUID, Requeue> requeue = new HashMap<>();
    private final Map<UUID, Long> lastCommand = new HashMap<>();
    private final Map<UUID, Long> lastNotice = new HashMap<>();
    /** Niveau du réseau de chaque joueur en ligne, lu dans la base (celle des priorités) ; retiré à la déconnexion. */
    private final Map<UUID, Level> levels = new HashMap<>();
    /** Joueurs dont le niveau est en cours de lecture : une seule lecture à la fois par joueur. */
    private final Set<UUID> levelsPending = new java.util.HashSet<>();
    /** Bypass transmis par les serveurs de jeu (session en cours). */
    private final Set<UUID> reportedBypass = new java.util.HashSet<>();
    private long nextDisplayAt;

    /** Serveurs à file, lus par les fils du proxy pour ne déranger le fil de SHQueue que lorsqu'il est concerné. */
    private volatile Set<String> queueServers = Set.of();
    /** Connexions lancées par la file elle-même (joueur -> serveur) : onPreConnect les laisse passer. */
    private final Map<UUID, String> ownConnections = new ConcurrentHashMap<>();

    QueueService(ProxyServer proxy, Logger logger, Path dataFolder, Settings settings, Messages messages) {
        this.proxy = proxy;
        this.logger = logger;
        this.thread = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "SHQueue");
            t.setDaemon(true);
            return t;
        });
        this.database = new PriorityDatabase(logger, settings);
        this.restarts = new RestartHistory(dataFolder.resolve("redemarrages.txt"));
        try {
            restarts.load();
        } catch (IOException e) {
            logger.warn("redemarrages.txt illisible, durée des redémarrages inconnue : {}", e.getMessage());
        }
        apply(settings, messages);
    }

    void start() {
        thread.scheduleAtFixedRate(this::tick, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
    }

    /** Les barres d'attente sont retirées d'abord : après un rechargement à chaud, plus personne ne pourrait les enlever de l'écran. */
    void shutdown() {
        run(() -> display.hideAll(id -> proxy.getPlayer(id).orElse(null)));
        thread.shutdown();
        try {
            if (!thread.awaitTermination(2, TimeUnit.SECONDS)) {
                thread.shutdownNow();
            }
        } catch (InterruptedException e) {
            thread.shutdownNow();
            Thread.currentThread().interrupt();
        }
        database.close();
    }

    /** Dépose une tâche sur le fil de SHQueue ; une erreur est écrite dans le journal sans arrêter le fil. */
    void run(Runnable task) {
        try {
            thread.execute(() -> {
                try {
                    task.run();
                } catch (Throwable t) {
                    logger.error("Erreur dans SHQueue", t);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // proxy en cours d'arrêt
        }
    }

    boolean isQueueServer(String server) {
        return server != null && queueServers.contains(server.toLowerCase(Locale.ROOT));
    }

    /** Le serveur peut recevoir des joueurs maintenant (essais). */
    boolean isOpen(String server) {
        java.util.concurrent.CompletableFuture<Boolean> answer = new java.util.concurrent.CompletableFuture<>();
        run(() -> answer.complete(status(lines.get(server), System.currentTimeMillis()) == Status.ONLINE));
        return answer.join();
    }

    boolean isOwnConnection(UUID player, String server) {
        return server != null && server.equalsIgnoreCase(ownConnections.get(player));
    }

    // ------------------------------------------------------------------ configuration

    /** Nouveaux réglages : les files gardent leurs joueurs, une file retirée de config.yml les libère. */
    void reload(Settings newSettings, Messages newMessages) {
        run(() -> apply(newSettings, newMessages));
    }

    private void apply(Settings newSettings, Messages newMessages) {
        this.settings = newSettings;
        this.messages = newMessages;
        database.configure(newSettings);
        BossBar.Overlay overlay = enumValue(BossBar.Overlay.class, newSettings.bossbarOverlay(), BossBar.Overlay.PROGRESS);
        display.configure(newSettings.bossbarEnabled(), overlay);
        if (!newSettings.bossbarEnabled()) {
            display.hideAll(id -> proxy.getPlayer(id).orElse(null));
        }
        for (Iterator<Map.Entry<String, Line>> it = lines.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Line> entry = it.next();
            if (newSettings.queue(entry.getKey()) == null) {
                Line line = entry.getValue();
                for (WaitingLine.Entry e : List.copyOf(line.waiting.entries())) {
                    queuedIn.remove(e.id());
                    proxy.getPlayer(e.id()).ifPresent(display::hide);
                }
                it.remove();
            }
        }
        for (Settings.QueueSettings queue : newSettings.queues().values()) {
            Line line = lines.get(queue.server());
            if (line == null) {
                lines.put(queue.server(), new Line(queue));
            } else {
                line.settings = queue;
                line.dirty = true;
            }
            if (proxy.getServer(queue.server()).isEmpty()) {
                logger.warn("File « {} » : aucun serveur de ce nom dans velocity.toml.", queue.server());
            }
        }
        queueServers = Set.copyOf(lines.keySet());
        nextDisplayAt = 0;
    }

    // ------------------------------------------------------------------ boucle

    private void tick() {
        try {
            long now = System.currentTimeMillis();
            for (Line line : lines.values()) {
                if (!line.health.pingInFlight() && now >= line.health.nextPingAt()) {
                    ping(line, now);
                }
                expireStuckSends(line, now);
                pump(line, now);
                if (line.learning && now - line.reopenedAt > LEARNING_MILLIS) {
                    learned(line, line.reopenedAt + settings.readyAfterMillis() + line.entryMillis);
                }
                Status status = status(line, now);
                if (status != line.lastStatus) {
                    line.lastStatus = status;
                    line.dirty = true;
                }
            }
            boolean all = now >= nextDisplayAt;
            if (all) {
                nextDisplayAt = now + DISPLAY_REFRESH_MILLIS;
            }
            for (Line line : lines.values()) {
                if (all || line.dirty) {
                    line.dirty = false;
                    refresh(line, now);
                }
            }
        } catch (Throwable t) {
            logger.error("Erreur dans la boucle de SHQueue", t);
        }
    }

    private void ping(Line line, long now) {
        RegisteredServer server = proxy.getServer(line.server).orElse(null);
        line.health.nextPingAt(now + settings.pingIntervalMillis());
        if (server == null) {
            return;
        }
        line.health.pingInFlight(true);
        PingOptions options = PingOptions.builder().timeout(Duration.ofMillis(settings.pingTimeoutMillis())).build();
        server.ping(options).whenComplete((ping, error) -> run(() -> onPing(line, ping, error)));
    }

    private void onPing(Line line, ServerPing ping, Throwable error) {
        line.health.pingInFlight(false);
        if (lines.get(line.server) != line) {
            return;
        }
        long now = System.currentTimeMillis();
        line.health.nextPingAt(now + settings.pingIntervalMillis());
        if (error == null && ping != null) {
            int max = ping.getPlayers().map(ServerPing.Players::getMax).orElse(-1);
            if (line.health.answered(now, max)) {
                logger.info("{} répond de nouveau : la file repart dans {} s ({} joueur(s) en attente).", line.server,
                    settings.readyAfterMillis() / 1000, line.waiting.size());
                line.dirty = true;
                learn(line, now);
            }
        } else if (line.health.missed(now, settings.downAfterMissedPings())) {
            logger.info("{} ne répond plus : les joueurs attendent sa réouverture ({} en file).", line.server, line.waiting.size());
            line.dirty = true;
        }
    }

    /**
     * Un redémarrage vient de finir. Ce qui compte pour un joueur est l'instant où il rejoue, pas celui où le serveur répond : la durée se
     * mesure quand la moitié de ceux qui attendaient sont entrés.
     */
    private void learn(Line line, long now) {
        long outage = line.health.lastOutage();
        line.learning = outage > 0;
        if (!line.learning) {
            return;
        }
        line.outageStart = now - outage;
        line.reopenedAt = now;
        line.expected = line.waiting.size();
        line.back = 0;
        if (line.expected == 0) {
            learned(line, now + settings.readyAfterMillis() + line.entryMillis);
        }
    }

    private void learned(Line line, long backAt) {
        line.learning = false;
        if (!restarts.record(line.server, backAt - line.outageStart + settings.loadingMillis(), settings.restartMinMillis(),
            settings.restartMaxMillis(), settings.restartsKept())) {
            return;
        }
        logger.info("{} : rouvert en {} s, joueurs de retour en jeu {} s après leur départ (d'habitude {} s).", line.server,
            (line.reopenedAt - line.outageStart) / 1000, (backAt - line.outageStart + settings.loadingMillis()) / 1000,
            restarts.typical(line.server) / 1000);
        try {
            restarts.save();
        } catch (IOException e) {
            logger.warn("redemarrages.txt non enregistré : {}", e.getMessage());
        }
    }

    private Status status(Line line, long now) {
        ServerHealth health = line.health;
        if (!health.known()) {
            return Status.UNKNOWN;
        }
        if (!health.answering()) {
            return now - health.downSince() < settings.restartingMaxMillis() ? Status.RESTARTING : Status.OFFLINE;
        }
        if (health.awaitingRestart(now, settings.restartKickWaitMillis())) {
            return Status.RESTARTING;
        }
        if (health.answeringSince() > 0 && now - health.answeringSince() < settings.readyAfterMillis()) {
            return Status.STARTING;
        }
        if (line.refusals.paused(now)) {
            return Status.REFUSING;
        }
        if (freeSlots(line) <= 0) {
            return Status.FULL;
        }
        return Status.ONLINE;
    }

    private int maxPlayers(Line line) {
        int configured = line.settings.maxPlayers();
        return configured > 0 ? configured : line.health.announcedMax();
    }

    private int freeSlots(Line line) {
        int max = maxPlayers(line);
        if (max <= 0) {
            return Integer.MAX_VALUE;
        }
        int online = proxy.getServer(line.server).map(s -> s.getPlayersConnected().size()).orElse(0);
        return max - online - line.waiting.sendingCount() - line.directSends.size();
    }

    /**
     * La file avance : les premiers joueurs disponibles partent, dans la limite des places. Quelques-uns seulement sont à la porte au même
     * moment, et chacun qui entre laisse partir le suivant : la file va au rythme du serveur, vite quand il est libre, moins quand il peine.
     */
    private void pump(Line line, long now) {
        if (line.waiting.isEmpty() || status(line, now) != Status.ONLINE) {
            return;
        }
        RegisteredServer server = proxy.getServer(line.server).orElse(null);
        if (server == null) {
            return;
        }
        int free = freeSlots(line);
        while (free > 0) {
            WaitingLine.Entry entry = line.waiting.firstEligible(now);
            if (entry == null) {
                return;
            }
            Player player = proxy.getPlayer(entry.id()).orElse(null);
            if (player == null) {
                forget(line, entry.id());
                continue;
            }
            if (isOn(player, line.server)) {
                arrived(line, player);
                continue;
            }
            if (!line.doorFree(now)) {
                return;
            }
            send(line, server, entry, player, now);
            free--;
        }
    }

    private void send(Line line, RegisteredServer server, WaitingLine.Entry entry, Player player, long now) {
        entry.startSending(now);
        line.dirty = true;
        ownConnections.put(player.getUniqueId(), line.server);
        // après un redémarrage tous rentrent ensemble : la barre suffit, ce n'est le tour de personne
        if (entry.takeSendingNotice() && entry.waitedForTurn()) {
            message(player, "sending", line);
        }
        UUID id = player.getUniqueId();
        player.createConnectionRequest(server).connect()
            .whenComplete((result, error) -> run(() -> onSendResult(line, id, result, error)));
    }

    private void onSendResult(Line line, UUID id, ConnectionRequestBuilder.Result result, Throwable error) {
        ownConnections.remove(id, line.server);
        if (lines.get(line.server) != line) {
            // file retirée de config.yml entre-temps : plus rien à faire pour elle
            return;
        }
        long now = System.currentTimeMillis();
        WaitingLine.Entry entry = line.waiting.get(id);
        if (entry == null || !entry.sending()) {
            return;
        }
        line.dirty = true;
        Player player = proxy.getPlayer(id).orElse(null);
        if (player == null) {
            forget(line, id);
            return;
        }
        if (error != null || result == null) {
            if (portClosed(error)) {
                // le port du serveur refuse les connexions : il est fermé, le joueur garde sa place sans essai compté
                entry.sendingAborted(0);
                if (line.health.unreachable(now)) {
                    logger.info("{} injoignable : les joueurs attendent sa réouverture ({} en file).", line.server, line.waiting.size());
                }
                return;
            }
            // pas de réponse pour ce joueur alors que le serveur répond aux autres : un refus comme un autre
            refused(line, entry, player, messages.get("reasons.no-answer"), now);
            return;
        }
        switch (result.getStatus()) {
            case SUCCESS, ALREADY_CONNECTED -> {
                line.entered(now - entry.sendingSince());
                if (line.learning && ++line.back * 2 >= line.expected) {
                    learned(line, now);
                }
                arrived(line, player);
            }
            // le joueur change déjà de serveur : nouvel essai dans un instant, le suivant prend sa place à la porte
            case CONNECTION_IN_PROGRESS -> entry.sendingAborted(now + 1000);
            case CONNECTION_CANCELLED -> refused(line, entry, player, messages.get("reasons.cancelled"), now);
            case SERVER_DISCONNECTED -> refused(line, entry, player, reason(result), now);
        }
        pump(line, now);
    }

    /** Le serveur a refusé un joueur de la file. Il laisse passer les suivants et réessaie plus tard. */
    private void refused(Line line, WaitingLine.Entry entry, Player player, String reason, long now) {
        if (matches(reason, settings.removeReasons())) {
            entry.refused(reason, 0);
            remove(line, player);
            message(player, "removed", line, "{reason}", reason);
            logger.info("{} refusé par {} et sorti de la file : {}", player.getUsername(), line.server, reason);
            return;
        }
        line.refusals.prune(now, settings.serverWideWindowMillis());
        boolean serverWide = line.refusals.serverWide(settings.serverWidePlayers());
        boolean becomesServerWide = line.refusals.refused(entry.id(), settings.serverWidePlayers(), now,
            settings.serverWideRetryMillis());
        if (serverWide) {
            // le serveur refuse déjà tout le monde : le joueur garde sa place, sans essai compté
            entry.sendingAborted(0);
            logger.info("{} refuse toujours les connexions ({}) : nouvel essai dans {} s.", line.server, reason,
                settings.serverWideRetryMillis() / 1000);
            return;
        }
        entry.refused(reason, now + settings.retryAfterMillis());
        if (becomesServerWide) {
            for (UUID other : line.refusals.players()) {
                WaitingLine.Entry otherEntry = line.waiting.get(other);
                if (otherEntry != null) {
                    otherEntry.forgiveLastFailure();
                }
            }
            logger.warn("{} a refusé {} joueurs d'affilée (dernière raison : {}) : la file s'arrête, un essai toutes les {} s.",
                line.server, line.refusals.players().size(), reason, settings.serverWideRetryMillis() / 1000);
            return;
        }
        if (entry.failures() >= settings.maxRefusals()) {
            remove(line, player);
            message(player, "removed-after-refusals", line, "{reason}", reason, "{count}", String.valueOf(entry.failures()));
            logger.info("{} refusé {} fois par {} et sorti de la file : {}", player.getUsername(), entry.failures(),
                line.server, reason);
            return;
        }
        message(player, "refused", line, "{reason}", reason, "{seconds}", String.valueOf(settings.retryAfterMillis() / 1000));
        logger.info("{} refusé par {} ({}/{}), les suivants passent : {}", player.getUsername(), line.server,
            entry.failures(), settings.maxRefusals(), reason);
    }

    private void expireStuckSends(Line line, long now) {
        for (WaitingLine.Entry entry : line.waiting.entries()) {
            if (entry.sending() && now - entry.sendingSince() > SENDING_TIMEOUT_MILLIS) {
                ownConnections.remove(entry.id(), line.server);
                entry.sendingAborted(0);
                line.dirty = true;
            }
        }
        line.directSends.values().removeIf(at -> now - at > SENDING_TIMEOUT_MILLIS);
    }

    // ------------------------------------------------------------------ entrées dans la file

    /**
     * Décision prise sur le fil de SHQueue ; l'événement reprend ensuite (et tout de suite si SHQueue s'arrête).
     */
    void decideThenResume(ServerPreConnectEvent event, Runnable resume) {
        try {
            thread.execute(() -> {
                Runnable after = null;
                try {
                    after = decide(event);
                } catch (Throwable t) {
                    logger.error("Erreur dans SHQueue", t);
                } finally {
                    resume.run();
                }
                if (after != null) {
                    try {
                        after.run();
                    } catch (Throwable t) {
                        logger.error("Erreur dans SHQueue", t);
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            resume.run();
        }
    }

    /**
     * Connexion vers un serveur à file (menu, PNJ, /server, /rejoindre d'un serveur de jeu, autre plugin) : elle passe
     * si personne n'attend et que le serveur peut recevoir, sinon le joueur entre en file à la place.
     */
    private Runnable decide(ServerPreConnectEvent event) {
        Player player = event.getPlayer();
        RegisteredServer target = event.getResult().getServer().orElse(null);
        if (!event.getResult().isAllowed() || target == null || !player.isActive()) {
            return null;
        }
        Line line = lines.get(target.getServerInfo().getName().toLowerCase(Locale.ROOT));
        if (line == null || isOwnConnection(player.getUniqueId(), line.server)) {
            return null;
        }
        if (bypass(player) && line.health.answering()) {
            return null;
        }
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        if (player.getCurrentServer().isEmpty()) {
            firstConnection(event, line, id, now);
            return null;
        }
        Requeue mark = requeue.get(id);
        if (mark != null && mark.source() == Source.CONNECTION) {
            // il le demande lui-même avant qu'on l'y remette
            requeue.remove(id);
        }
        // la connexion d'origine s'arrête ici : SHQueue envoie le joueur lui-même (résultat suivi) ou le met en file
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        if (line.waiting.contains(id)) {
            noticeQueued(player, line, now);
            return null;
        }
        if (canEnterNow(line, now)) {
            line.directSends.put(id, now);
            ownConnections.put(id, line.server);
            // après la reprise de l'événement d'origine, qui se termine en « connexion annulée » sans message
            return () -> sendDirect(line, target, player, System.currentTimeMillis());
        }
        enqueue(line, player, now, Source.CONNECTION);
        return null;
    }

    /**
     * Il arrive sur le réseau et va droit sur un serveur à file. Un refus le déconnecterait : si le serveur ne peut pas le recevoir, il entre
     * sur le serveur d'attente, et dans la file dès qu'il y est. Un serveur pas encore interrogé (le proxy démarre) est supposé ouvert.
     */
    private void firstConnection(ServerPreConnectEvent event, Line line, UUID id, long now) {
        RegisteredServer waitingRoom = status(line, now) == Status.UNKNOWN || canEnterNow(line, now) ? null : waitingRoom();
        if (waitingRoom == null) {
            line.directSends.put(id, now);
            return;
        }
        event.setResult(ServerPreConnectEvent.ServerResult.allowed(waitingRoom));
        requeue.put(id, new Requeue(line.server, now, Source.CONNECTION));
    }

    /** Le premier serveur sans file de la liste « try » de velocity.toml, ou {@code null}. */
    private RegisteredServer waitingRoom() {
        return proxy.getConfiguration().getAttemptConnectionOrder().stream().filter(name -> !isQueueServer(name))
            .flatMap(name -> proxy.getServer(name).stream()).findFirst().orElse(null);
    }

    /** /joinq, raccourci ou /shqueue send : le joueur veut aller sur ce serveur. */
    void request(Player player, String serverName, CommandSource admin) {
        run(() -> {
            if (!player.isActive()) {
                return;
            }
            long now = System.currentTimeMillis();
            Source source = admin == null ? Source.COMMAND : Source.ADMIN;
            RegisteredServer target = proxy.getServer(serverName).orElse(null);
            if (target == null) {
                message(admin == null ? player : admin, "unknown-server", null, "{name}", serverName);
                return;
            }
            if (source == Source.COMMAND) {
                long last = lastCommand.getOrDefault(player.getUniqueId(), 0L);
                if (now - last < settings.commandCooldownMillis()) {
                    message(player, "too-fast", null);
                    return;
                }
                lastCommand.put(player.getUniqueId(), now);
            }
            String name = target.getServerInfo().getName();
            Line line = lines.get(name.toLowerCase(Locale.ROOT));
            String shown = line == null ? name : line.settings.displayName();
            if (isOn(player, name)) {
                message(admin == null ? player : admin, admin == null ? "already-connected" : "admin.already-there", null,
                    "{server}", shown, "{player}", player.getUsername());
                return;
            }
            if (admin != null) {
                message(admin, "admin.sent", null, "{server}", shown, "{player}", player.getUsername());
            }
            if (line == null) {
                // serveur sans file : envoi direct, le proxy affiche lui-même un échec
                player.createConnectionRequest(target).fireAndForget();
                return;
            }
            if (line.waiting.contains(player.getUniqueId())) {
                lastNotice.put(player.getUniqueId(), now);
                sendQueuedNotice(player, line);
                return;
            }
            if (bypass(player) && line.health.answering()) {
                player.createConnectionRequest(target).fireAndForget();
                return;
            }
            if (canEnterNow(line, now)) {
                sendDirect(line, target, player, now);
                return;
            }
            enqueue(line, player, now, source);
        });
    }

    private boolean canEnterNow(Line line, long now) {
        return status(line, now) == Status.ONLINE
            && line.waiting.firstEligible(now) == null
            && line.doorFree(now);
    }

    private void enqueue(Line line, Player player, long now, Source source) {
        UUID id = player.getUniqueId();
        Line previous = queuedIn.get(id);
        if (previous != null && previous != line) {
            previous.waiting.remove(id);
            previous.dirty = true;
            message(player, "left-other", previous);
        }
        int priority = priority(player);
        line.waiting.add(id, player.getUsername(), priority, now);
        queuedIn.put(id, line);
        line.dirty = true;
        lastNotice.put(id, now);
        // la file n'attend pas la base : il entre avec le niveau connu, et change de place si la lecture en apporte un autre
        refreshLevel(player, now, false);
        if (source == Source.REQUEUE) {
            message(player, "requeued", line);
        } else if (restarting(line, now)) {
            message(player, "joined-restarting", line);
        } else {
            sendJoinedNotice(player, line, "joined");
        }
        refresh(line, now);
    }

    /** Personne n'attendait : le joueur part tout de suite, sans entrer en file. */
    private void sendDirect(Line line, RegisteredServer target, Player player, long now) {
        UUID id = player.getUniqueId();
        line.directSends.put(id, now);
        ownConnections.put(id, line.server);
        player.createConnectionRequest(target).connect()
            .whenComplete((result, error) -> run(() -> onDirectResult(line, id, result, error)));
    }

    private void onDirectResult(Line line, UUID id, ConnectionRequestBuilder.Result result, Throwable error) {
        ownConnections.remove(id, line.server);
        Long sentAt = line.directSends.remove(id);
        Player player = proxy.getPlayer(id).orElse(null);
        if (player == null || lines.get(line.server) != line) {
            return;
        }
        long now = System.currentTimeMillis();
        if (error != null || result == null) {
            if (portClosed(error)) {
                if (line.health.unreachable(now)) {
                    logger.info("{} injoignable : les joueurs attendent sa réouverture.", line.server);
                }
                if (!line.waiting.contains(id)) {
                    enqueue(line, player, now, Source.COMMAND);
                }
                return;
            }
            String reason = messages.get("reasons.no-answer");
            line.refusals.prune(now, settings.serverWideWindowMillis());
            line.refusals.refused(id, settings.serverWidePlayers(), now, settings.serverWideRetryMillis());
            message(player, "refused-direct", line, "{reason}", reason);
            logger.info("{} refusé par {} : {}", player.getUsername(), line.server, reason);
            return;
        }
        switch (result.getStatus()) {
            case SUCCESS, ALREADY_CONNECTED -> {
                line.refusals.success();
                if (sentAt != null) {
                    line.entered(now - sentAt);
                }
                pump(line, now);
            }
            case CONNECTION_IN_PROGRESS -> {
                // une autre connexion du joueur est en cours : elle décide
            }
            case CONNECTION_CANCELLED -> message(player, "refused-direct", line, "{reason}", messages.get("reasons.cancelled"));
            case SERVER_DISCONNECTED -> {
                String reason = reason(result);
                if (matches(reason, settings.requeueReasons())) {
                    // le serveur s'arrête pour redémarrer : le joueur l'attendra en file
                    if (line.health.restartAnnounced(now, settings.restartKickWaitMillis())) {
                        logger.info("{} redémarre ({}) : personne n'y est envoyé avant sa réouverture.", line.server, reason);
                    }
                    if (!line.waiting.contains(id)) {
                        enqueue(line, player, now, Source.COMMAND);
                    }
                    return;
                }
                if (!matches(reason, settings.removeReasons())) {
                    line.refusals.prune(now, settings.serverWideWindowMillis());
                    line.refusals.refused(id, settings.serverWidePlayers(), now, settings.serverWideRetryMillis());
                }
                message(player, "refused-direct", line, "{reason}", reason);
                logger.info("{} refusé par {} : {}", player.getUsername(), line.server, reason);
            }
        }
    }

    /**
     * Priorité d'un joueur : son niveau du réseau, tel que la base le donnait à la dernière lecture (0 sans lecture).
     * Bypass : devant tout le monde.
     */
    private int priority(Player player) {
        if (bypass(player)) {
            return Integer.MAX_VALUE;
        }
        Level level = levels.get(player.getUniqueId());
        return level == null ? 0 : level.value();
    }

    private boolean bypass(Player player) {
        return reportedBypass.contains(player.getUniqueId()) || player.hasPermission(QueueProtocol.BYPASS_PERMISSION);
    }

    /**
     * Bypass lu par un serveur de jeu à l'arrivée du joueur (l'entier de la trame, ancienne priorité, est ignoré).
     * Un joueur déjà en file change de place s'il le faut.
     */
    void reported(Player player, boolean bypass) {
        run(() -> {
            UUID id = player.getUniqueId();
            if (!player.isActive()) {
                return;
            }
            if (bypass) {
                reportedBypass.add(id);
            }
            reprioritize(player);
        });
    }

    /** Le joueur vient de se connecter au proxy : son niveau est lu tout de suite, avant qu'il demande une file. */
    void loggedIn(Player player) {
        run(() -> {
            // rien ne reste d'une connexion précédente, même si son départ n'est annoncé qu'après cette arrivée
            forgetSession(player.getUniqueId());
            if (player.isActive()) {
                refreshLevel(player, System.currentTimeMillis(), true);
            }
        });
    }

    /**
     * Lance la lecture du niveau si la dernière date de plus de « refresh-seconds » (ou s'il n'y en a pas), sans
     * attendre le résultat. Sur le fil de SHQueue ; la lecture elle-même se fait sur le fil de la base.
     */
    private void refreshLevel(Player player, long now, boolean force) {
        UUID id = player.getUniqueId();
        if (!database.enabled() || levelsPending.contains(id)) {
            return;
        }
        Level known = levels.get(id);
        if (!force && known != null && now - known.at() <= settings.priorityRefreshMillis()) {
            return;
        }
        levelsPending.add(id);
        database.fetch(player.getUsername()).whenComplete((value, error) -> run(() -> onLevel(player, value)));
    }

    /** Résultat d'une lecture (null : la base n'a pas répondu, le niveau connu reste). */
    private void onLevel(Player player, Integer value) {
        UUID id = player.getUniqueId();
        levelsPending.remove(id);
        if (!player.isActive()) {
            // parti pendant la lecture : rien à garder
            return;
        }
        if (value != null) {
            levels.put(id, new Level(value, System.currentTimeMillis()));
            reprioritize(player);
        }
    }

    /** Un joueur en file reprend la place que sa priorité d'à présent lui donne. */
    private void reprioritize(Player player) {
        Line line = queuedIn.get(player.getUniqueId());
        if (line != null && line.waiting.reprioritize(player.getUniqueId(), priority(player))) {
            line.dirty = true;
        }
    }

    // ------------------------------------------------------------------ sorties de la file

    /** /quitterfile. */
    void leave(Player player) {
        run(() -> {
            Line line = queuedIn.get(player.getUniqueId());
            if (line == null) {
                message(player, "not-queued", null);
                return;
            }
            remove(line, player);
            message(player, "left", line);
        });
    }

    private void arrived(Line line, Player player) {
        remove(line, player);
        line.refusals.success();
    }

    private void remove(Line line, Player player) {
        UUID id = player.getUniqueId();
        line.waiting.remove(id);
        line.dirty = true;
        if (queuedIn.get(id) == line) {
            queuedIn.remove(id);
        }
        display.hide(player);
    }

    private void forget(Line line, UUID id) {
        line.waiting.remove(id);
        line.dirty = true;
        if (queuedIn.get(id) == line) {
            queuedIn.remove(id);
        }
        display.forget(id);
    }

    // ------------------------------------------------------------------ événements du proxy

    /** Expulsé d'un serveur à file avec une raison de redémarrage : il y retournera, en file, dès son arrivée ailleurs. */
    void kicked(Player player, String server, Component reason) {
        run(() -> {
            Line line = lines.get(server.toLowerCase(Locale.ROOT));
            if (line == null) {
                return;
            }
            String text = Text.plain(reason, 400).toLowerCase(Locale.ROOT);
            if (!matches(text, settings.requeueReasons())) {
                return;
            }
            long now = System.currentTimeMillis();
            if (line.health.restartAnnounced(now, settings.restartKickWaitMillis())) {
                logger.info("{} expulse ses joueurs pour redémarrer : personne n'y est envoyé avant sa réouverture.", line.server);
                line.dirty = true;
            }
            if (settings.requeueOnKick()) {
                requeue.put(player.getUniqueId(), new Requeue(line.server, now, Source.REQUEUE));
            }
        });
    }

    /** Le joueur vient d'arriver sur un serveur. */
    void connected(Player player, String server) {
        run(() -> {
            if (!player.isActive()) {
                return;
            }
            long now = System.currentTimeMillis();
            UUID id = player.getUniqueId();
            Line arrivedOn = lines.get(server.toLowerCase(Locale.ROOT));
            if (arrivedOn != null && !bypass(player)) {
                // un joueur est entré, quel que soit le chemin : le serveur ne refuse pas tout le monde
                arrivedOn.refusals.success();
            }
            Long sentAt = arrivedOn == null || isOwnConnection(id, server) ? null : arrivedOn.directSends.remove(id);
            if (sentAt != null) {
                arrivedOn.entered(now - sentAt);
            }
            Line line = queuedIn.get(id);
            if (line != null) {
                if (line.server.equalsIgnoreCase(server)) {
                    arrived(line, player);
                } else {
                    display.reattach(player);
                }
            }
            Requeue mark = requeue.remove(id);
            if (mark == null || now - mark.at() > REQUEUE_WINDOW_MILLIS || mark.server().equalsIgnoreCase(server)) {
                return;
            }
            Line target = lines.get(mark.server());
            if (target == null || target.waiting.contains(id)) {
                return;
            }
            // toujours par la file : le serveur qui vient d'expulser pour un redémarrage répond peut-être encore,
            // la file attend qu'il soit vraiment rouvert (ou envoie au prochain créneau s'il n'a jamais fermé)
            enqueue(target, player, now, mark.source());
        });
    }

    /**
     * Une connexion au proxy se termine. Velocity l'annonce aussi, avec le même UUID, pour une tentative refusée parce que le
     * compte est déjà en jeu : le joueur en jeu n'a pas bougé, il garde sa place, sa priorité et son bypass.
     */
    void disconnected(Player player) {
        run(() -> {
            UUID id = player.getUniqueId();
            if (proxy.getPlayer(id).filter(present -> present != player).isEmpty()) {
                forgetSession(id);
            }
        });
    }

    private void forgetSession(UUID id) {
        Line line = queuedIn.remove(id);
        if (line != null) {
            line.waiting.remove(id);
            line.dirty = true;
        }
        for (Line other : lines.values()) {
            other.directSends.remove(id);
        }
        display.forget(id);
        ownConnections.remove(id);
        requeue.remove(id);
        lastCommand.remove(id);
        lastNotice.remove(id);
        levels.remove(id);
        levelsPending.remove(id);
        reportedBypass.remove(id);
    }

    // ------------------------------------------------------------------ affichage

    private void refresh(Line line, long now) {
        if (!display.enabled()) {
            return;
        }
        Status status = status(line, now);
        int size = line.waiting.size();
        int position = 0;
        BossBar.Color waiting = enumValue(BossBar.Color.class, settings.bossbarColorWaiting(), BossBar.Color.YELLOW);
        BossBar.Color closed = enumValue(BossBar.Color.class, settings.bossbarColorClosed(), BossBar.Color.RED);
        BossBar.Color sending = enumValue(BossBar.Color.class, settings.bossbarColorSending(), BossBar.Color.GREEN);
        for (WaitingLine.Entry entry : line.waiting.entries()) {
            position++;
            Player player = proxy.getPlayer(entry.id()).orElse(null);
            if (player == null) {
                continue;
            }
            float progress = 1f - (position - 1f) / Math.max(1, entry.joinPosition());
            // sa place ne dit quelque chose au joueur que s'il doit attendre son tour : après un redémarrage, tous rentrent ensemble
            boolean turn = needsTurn(line, status, position);
            if (turn && status != Status.UNKNOWN) {
                entry.waitsForTurn();
            }
            String place = turn ? messages.get("bossbar.place", "{position}", String.valueOf(position), "{size}", String.valueOf(size)) : "";
            String text;
            BossBar.Color color;
            if (entry.sending()) {
                text = bar("sending", line, position, size, "", "", "{place}", "");
                color = sending;
                progress = 1f;
            } else if (entry.failures() > 0 && entry.retryAt() > now) {
                entry.countdown().clear();
                text = bar("retry", line, position, size, "", "", "{place}", place, "{seconds}",
                    String.valueOf(Math.max(1, (entry.retryAt() - now + 999) / 1000)));
                color = closed;
            } else {
                long wait = estimate(line, entry, position, status, now);
                String eta = wait == UNKNOWN ? "" : wait == LONGER ? messages.get("eta.longer") : wait == 0 ? messages.get("eta.soon")
                    : messages.get(status == Status.RESTARTING || status == Status.STARTING ? "eta.restart" : "eta.time", "{eta}", duration(wait));
                text = bar(status.key(), line, position, size, eta, wait < 0 ? "" : duration(Math.max(wait, 5000)), "{place}", place);
                float restarted = restartProgress(line, status, now);
                progress = restarted < 0 ? progress : restarted;
                color = status == Status.ONLINE || status == Status.FULL ? waiting : closed;
            }
            display.update(player, text, color, progress);
        }
    }

    private static boolean needsTurn(Line line, Status status, int position) {
        return position > line.settings.enteringAtOnce()
            || status != Status.RESTARTING && status != Status.STARTING && status != Status.ONLINE;
    }

    /** La barre se remplit au fil du redémarrage ; -1 : rien à montrer (pas un redémarrage, ou durée habituelle inconnue). */
    private float restartProgress(Line line, Status status, long now) {
        long typical = restarts.typical(line.server);
        long start = status == Status.STARTING ? line.outageStart : line.health.outageStart();
        return status != Status.RESTARTING && status != Status.STARTING || typical <= 0 || start <= 0 ? -1f
            : Math.min(1f, (now - start) / (float) typical);
    }

    private boolean restarting(Line line, long now) {
        Status status = status(line, now);
        return status == Status.RESTARTING || status == Status.STARTING;
    }

    /**
     * Attente montrée au joueur (ms), jusqu'à ce qu'il rejoue : UNKNOWN si le proxy ne peut pas la savoir (serveur qui refuse tout le monde,
     * durée de redémarrage encore inconnue, arrêt bien plus long qu'un redémarrage), LONGER si le redémarrage dure plus que d'habitude, 0 pour
     * « d'un instant à l'autre ».
     */
    private long estimate(Line line, WaitingLine.Entry entry, int position, Status status, long now) {
        // les premiers partent ensemble dès l'ouverture ; les autres attendent que des places se libèrent à la porte
        long turns = (position - 1L) / line.settings.enteringAtOnce();
        long queue = turns * line.entryMillis;
        boolean restart = status == Status.RESTARTING || status == Status.STARTING;
        boolean down = restart || status == Status.OFFLINE;
        long estimate;
        if (down) {
            long typical = restarts.typical(line.server);
            long start = status == Status.STARTING ? line.outageStart : line.health.outageStart();
            long left = typical - (now - start);
            if (typical < 0 || start <= 0 || status == Status.OFFLINE && left <= 0) {
                entry.countdown().clear();
                return UNKNOWN;
            }
            if (left < -LONGER_MILLIS && status == Status.RESTARTING) {
                entry.countdown().clear();
                return LONGER;
            }
            estimate = Math.max(0, left) + queue;
        } else if (status == Status.ONLINE || status == Status.FULL) {
            estimate = queue + settings.loadingMillis();
        } else {
            entry.countdown().clear();
            return UNKNOWN;
        }
        long shown = entry.countdown().update(now, estimate, position, down, status == Status.FULL);
        return shown < (down ? 1000 : 5001) ? 0 : shown;
    }

    private String bar(String key, Line line, int position, int size, String wait, String eta, String... extra) {
        String[] base = {
            "{server}", line.settings.displayName(),
            "{position}", String.valueOf(position),
            "{size}", String.valueOf(size),
            "{wait}", wait,
            "{eta}", eta
        };
        String[] all = new String[base.length + extra.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(extra, 0, all, base.length, extra.length);
        return messages.get("bossbar." + key, all);
    }

    /** « 37 s », « 1 min 20 s », « 3 min » : à la seconde sous une minute, puis arrondi aux 5 secondes supérieures. */
    private String duration(long millis) {
        long step = millis < 60_000 ? 1000 : 5000;
        long seconds = (Math.max(1, millis) + step - 1) / step * step / 1000;
        String minutes = String.valueOf(seconds / 60);
        String rest = String.valueOf(seconds % 60);
        if (seconds < 60) {
            return messages.get("eta.seconds", "{seconds}", rest);
        }
        return seconds % 60 == 0
            ? messages.get("eta.minutes", "{minutes}", minutes)
            : messages.get("eta.minutes-seconds", "{minutes}", minutes, "{seconds}", rest);
    }

    // ------------------------------------------------------------------ messages

    private void noticeQueued(Player player, Line line, long now) {
        long last = lastNotice.getOrDefault(player.getUniqueId(), 0L);
        if (now - last >= NOTICE_SPACING_MILLIS) {
            lastNotice.put(player.getUniqueId(), now);
            sendQueuedNotice(player, line);
        }
    }

    /** Pendant un redémarrage, pas de bouton pour quitter la file : un clic au lobby lui ferait perdre son retour. */
    private void sendQueuedNotice(Player player, Line line) {
        if (restarting(line, System.currentTimeMillis())) {
            message(player, "requeued", line);
        } else {
            sendJoinedNotice(player, line, "already-queued");
        }
    }

    private void sendJoinedNotice(Player player, Line line, String key) {
        sendWithButton(player, messages.get(key,
            "{server}", line.settings.displayName(),
            "{position}", String.valueOf(line.waiting.position(player.getUniqueId())),
            "{size}", String.valueOf(line.waiting.size())));
    }

    private void sendWithButton(Player player, String text) {
        if (text.isEmpty()) {
            return;
        }
        Component button = Text.legacy(messages.get("leave-button.text"))
            .hoverEvent(HoverEvent.showText(Text.legacy(messages.get("leave-button.hover"))))
            .clickEvent(ClickEvent.runCommand("/" + messages.get("leave-button.command")));
        player.sendMessage(Text.render(text, Map.of("{leave-button}", button)));
    }

    /** Message de messages.yml ; {server} est le nom affiché de la file, {reason} et {player} restent du texte brut. */
    private void message(CommandSource target, String key, Line line, String... replacements) {
        List<String> plain = new ArrayList<>();
        Map<String, Component> components = new HashMap<>();
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            if (replacements[i].equals("{reason}") || replacements[i].equals("{player}") || replacements[i].equals("{name}")) {
                components.put(replacements[i], Component.text(replacements[i + 1]));
            } else {
                plain.add(replacements[i]);
                plain.add(replacements[i + 1]);
            }
        }
        if (line != null && !plain.contains("{server}")) {
            plain.add("{server}");
            plain.add(line.settings.displayName());
        }
        String text = messages.get(key, plain.toArray(String[]::new));
        if (!text.isEmpty()) {
            target.sendMessage(Text.render(text, components));
        }
    }

    // ------------------------------------------------------------------ administration

    /** /shqueue list. */
    void list(CommandSource source) {
        run(() -> {
            long now = System.currentTimeMillis();
            message(source, "admin.list-header", null);
            if (lines.isEmpty()) {
                message(source, "admin.list-none", null);
                return;
            }
            for (Line line : lines.values()) {
                Status status = status(line, now);
                int online = proxy.getServer(line.server).map(s -> s.getPlayersConnected().size()).orElse(0);
                int max = maxPlayers(line);
                message(source, "admin.list-queue", line,
                    "{status}", messages.get("status." + status.key()),
                    "{online}", String.valueOf(online),
                    "{max}", max > 0 ? String.valueOf(max) : "?",
                    "{size}", String.valueOf(line.waiting.size()));
                if (!line.waiting.isEmpty()) {
                    List<String> names = new ArrayList<>();
                    for (WaitingLine.Entry entry : line.waiting.entries()) {
                        if (names.size() == LIST_MAX_NAMES) {
                            break;
                        }
                        names.add(entry.priority() > 0 && entry.priority() < Integer.MAX_VALUE
                            ? entry.name() + " (" + entry.priority() + ")" : entry.name());
                    }
                    int more = line.waiting.size() - names.size();
                    String joined = String.join(", ", names) + (more > 0 ? " " + messages.get("admin.list-more", "{count}", String.valueOf(more)) : "");
                    message(source, "admin.list-players", line, "{player}", joined);
                }
            }
        });
    }

    // ------------------------------------------------------------------ outils

    private static boolean isOn(Player player, String server) {
        return player.getCurrentServer().map(c -> c.getServerInfo().getName().equalsIgnoreCase(server)).orElse(false);
    }

    /** Le serveur a refusé la connexion TCP elle-même : il est fermé (rien à voir avec le joueur). */
    private static boolean portClosed(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException) {
                return true;
            }
        }
        return false;
    }

    static boolean matches(String text, List<String> parts) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String part : parts) {
            if (lower.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private String reason(ConnectionRequestBuilder.Result result) {
        Optional<Component> reason = result.getReasonComponent();
        String text = reason.map(c -> Text.plain(c, REASON_MAX_LENGTH)).orElse("");
        return text.isEmpty() ? messages.get("reasons.unknown") : text;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String name, E fallback) {
        try {
            return Enum.valueOf(type, name.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
