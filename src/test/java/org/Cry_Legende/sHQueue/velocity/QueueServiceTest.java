package org.Cry_Legende.sHQueue.velocity;

import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.Cry_Legende.sHQueue.core.Messages;
import org.Cry_Legende.sHQueue.core.QueueFiles;
import org.Cry_Legende.sHQueue.core.Settings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** La file devant un faux proxy : qui garde sa place, qui la perd. */
class QueueServiceTest {

    private static final UUID ALICE = UUID.randomUUID();

    @TempDir
    Path folder;
    /** Joueurs que le proxy connaît, comme VelocityServer.getPlayer(UUID). */
    private final Map<UUID, Player> online = new ConcurrentHashMap<>();
    private final List<String> read = new CopyOnWriteArrayList<>();
    private final List<String> bars = new CopyOnWriteArrayList<>();
    /** Joueurs envoyés sur opale, dans l'ordre. */
    private final List<String> sent = new CopyOnWriteArrayList<>();
    /** Leur entrée, terminée par l'essai. */
    private final Map<String, CompletableFuture<ConnectionRequestBuilder.Result>> entries = new ConcurrentHashMap<>();
    /** Opale répond à la demande d'état. */
    private volatile boolean open = true;
    private QueueService service;
    private RegisteredServer opale;

    /** Texte de la barre la plus récente. */
    private volatile net.kyori.adventure.bossbar.BossBar bar;

    @BeforeEach
    void start() {
        RegisteredServer lobby = fake(RegisteredServer.class, Map.of("getServerInfo", args -> new ServerInfo("lobby", new InetSocketAddress("127.0.0.1", 2))));
        RegisteredServer opale = fake(RegisteredServer.class, Map.of(
            "getServerInfo", args -> new ServerInfo("opale", new InetSocketAddress("127.0.0.1", 1)),
            "ping", args -> open ? CompletableFuture.completedFuture(ServerPing.builder().version(new ServerPing.Version(1, "x"))
                .description(Component.empty()).maximumPlayers(320).onlinePlayers(0).build())
                : CompletableFuture.failedFuture(new java.net.ConnectException())));
        ProxyServer proxy = fake(ProxyServer.class, Map.of(
            "getPlayer", args -> args[0] instanceof UUID id ? Optional.ofNullable(online.get(id)) : Optional.empty(),
            "getConfiguration", args -> fake(com.velocitypowered.api.proxy.config.ProxyConfig.class, Map.of("getAttemptConnectionOrder", a -> List.of("opale", "lobby"))),
            "getServer", args -> args[0].equals("opale") ? Optional.of(opale) : args[0].equals("lobby") ? Optional.of(lobby) : Optional.empty()));
        this.opale = opale;
        Settings settings = Settings.of(Map.of("queues", Map.of("opale", Map.of("display-name", "Opale", "entering-at-once", 3, "slow-entry-seconds", 0.6)),
            "server-status", Map.of("ping-interval-seconds", 0.25, "ready-after-seconds", 0, "down-after-missed-pings", 1),
            "estimate", Map.of("restart-min-seconds", 0, "loading-seconds", 2),
            "priority", Map.of("database", Map.of("url", ""))), QueueFiles.bundled("config.yml"));
        // pas démarrée ici : opale reste « pas encore interrogé », tout le monde attend
        service = new QueueService(proxy, NOPLogger.NOP_LOGGER, folder, settings, new Messages(Map.of(), QueueFiles.bundled("messages.yml")));
    }

    @AfterEach
    void stop() {
        service.shutdown();
    }

    private Player connection() {
        ConnectionRequestBuilder request = fake(ConnectionRequestBuilder.class, Map.of("connect", args -> CompletableFuture.completedFuture(entered())));
        return fake(Player.class, Map.of("getUniqueId", args -> ALICE, "getUsername", args -> "Alice", "isActive", args -> true, "createConnectionRequest", args -> request,
            "sendMessage", args -> {
                read.add(PlainTextComponentSerializer.plainText().serialize((Component) args[0]));
                return null;
            },
            "showBossBar", args -> {
                bar = (net.kyori.adventure.bossbar.BossBar) args[0];
                return bars.add("montrée");
            }, "hideBossBar", args -> bars.add("retirée")));
    }

    /** Un autre joueur, qui demande opale. */
    private void asks(String name) {
        UUID id = UUID.randomUUID();
        ConnectionRequestBuilder request = fake(ConnectionRequestBuilder.class, Map.of("connect", args -> {
            sent.add(name);
            CompletableFuture<ConnectionRequestBuilder.Result> entry = new CompletableFuture<>();
            entries.put(name, entry);
            return entry;
        }));
        Player player = fake(Player.class, Map.of("getUniqueId", args -> id, "getUsername", args -> name, "isActive", args -> true,
            "createConnectionRequest", args -> request));
        online.put(id, player);
        service.request(player, "opale", null);
    }

    private void until(java.util.function.BooleanSupplier done) throws InterruptedException {
        for (long end = System.currentTimeMillis() + 5000; !done.getAsBoolean() && System.currentTimeMillis() < end; ) {
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    /** Un joueur qui vient de se connecter au réseau et qu'un plugin envoie droit sur opale : où entre-t-il ? */
    private String firstServer(Player player) throws Exception {
        var event = new com.velocitypowered.api.event.player.ServerPreConnectEvent(player, opale, null);
        CountDownLatch resumed = new CountDownLatch(1);
        service.decideThenResume(event, resumed::countDown);
        assertTrue(resumed.await(5, TimeUnit.SECONDS));
        return event.getResult().getServer().orElseThrow().getServerInfo().getName();
    }

    private Player newcomer() {
        return fake(Player.class, Map.of("getUniqueId", args -> ALICE, "getUsername", args -> "Alice", "isActive", args -> true,
            "getCurrentServer", args -> Optional.empty(), "sendMessage", args -> {
                read.add(PlainTextComponentSerializer.plainText().serialize((Component) args[0]));
                return null;
            }));
    }

    @Test
    void aFirstArrivalGoesStraightInWhenTheServerIsOpenOrNotAskedYet() throws Exception {
        Player alice = newcomer();
        online.put(ALICE, alice);
        assertEquals("opale", firstServer(alice));
        service.start();
        until(() -> service.isOpen("opale"));
        assertEquals("opale", firstServer(alice));
    }

    @Test
    void aFirstArrivalWaitsElsewhereAndInTheQueueWhenTheServerIsClosed() throws Exception {
        service.start();
        until(() -> service.isOpen("opale"));
        open = false;
        until(() -> !service.isOpen("opale"));
        Player alice = newcomer();
        online.put(ALICE, alice);
        assertEquals("lobby", firstServer(alice));
        service.connected(alice, "lobby");
        settle();
        // en file, et prévenue une seule fois
        assertEquals(1, read.size(), read::toString);
    }

    @Test
    void playersWhoArriveTogetherEnterTogether() throws Exception {
        service.start();
        until(() -> service.isOpen("opale"));
        List.of("Alice", "Bob", "Chloe", "David").forEach(this::asks);
        settle();
        // trois à la porte ; le quatrième attend que l'un d'eux soit entré
        assertEquals(List.of("Alice", "Bob", "Chloe"), sent);
        entries.get("Bob").complete(entered());
        settle();
        settle();
        assertEquals(List.of("Alice", "Bob", "Chloe", "David"), sent);
    }

    @Test
    void aSlowGameDoesNotHoldTheDoor() throws Exception {
        service.start();
        until(() -> service.isOpen("opale"));
        List.of("Alice", "Bob", "Chloe", "David").forEach(this::asks);
        settle();
        assertEquals(3, sent.size());
        // aucun des trois n'est entré : passé slow-entry-seconds, David part quand même
        until(() -> sent.size() == 4);
    }

    @Test
    void afterAReopeningTheyEnterTogetherToo() throws Exception {
        service.start();
        until(() -> service.isOpen("opale"));
        open = false;
        until(() -> !service.isOpen("opale"));
        open = true;
        until(() -> service.isOpen("opale"));
        List.of("Alice", "Bob", "Chloe").forEach(this::asks);
        settle();
        assertEquals(List.of("Alice", "Bob", "Chloe"), sent);
    }

    /** Expulsé pour un redémarrage : il lit quand il y retourne, et sa barre ne parle pas de place dans une file. */
    @Test
    void afterARestartKickThePlayerReadsWhenHeGoesBack() throws Exception {
        service.shutdown();
        java.nio.file.Files.writeString(folder.resolve("redemarrages.txt"), "opale 36000\n");
        start();
        service.start();
        until(() -> service.isOpen("opale"));
        Player alice = connection();
        online.put(ALICE, alice);
        service.kicked(alice, "opale", Component.text("Redémarrage du SkyBlock"));
        service.connected(alice, "lobby");
        settle();
        assertTrue(read.getLast().contains("vous reprenez au même endroit"), read.toString());
        // il clique encore pour y aller : la même phrase, et rien qui le sortirait de la file
        service.request(alice, "opale", null);
        settle();
        assertEquals(2, read.stream().filter(line -> line.contains("vous reprenez au même endroit")).count());
        String text = PlainTextComponentSerializer.plainText().serialize(bar.name());
        assertTrue(text.matches("Opale redémarre · vous y serez dans 3[56] s"), text);
        assertTrue(bar.progress() < 0.1f, "la barre se remplit au fil du redémarrage");
    }

    /** Le temps montré au redémarrage suivant va jusqu'au retour en jeu : réouverture, entrée, chargement du terrain. */
    @Test
    void theProxyLearnsWhenPlayersAreReallyBack() throws Exception {
        service.start();
        until(() -> service.isOpen("opale"));
        Player alice = connection();
        online.put(ALICE, alice);
        service.kicked(alice, "opale", Component.text("Redémarrage"));
        service.connected(alice, "lobby");
        open = false;
        until(() -> !service.isOpen("opale"));
        Thread.sleep(1200); // le temps que le proxy voie qu'il ne répond plus
        open = true;
        Path history = folder.resolve("redemarrages.txt");
        until(() -> java.nio.file.Files.exists(history));
        settle();
        long learned = Long.parseLong(java.nio.file.Files.readString(history).trim().split(" ")[1]);
        assertTrue(learned >= 3200 && learned < 7000, "deux secondes de chargement après son entrée : " + learned);
    }

    private static ConnectionRequestBuilder.Result entered() {
        return fake(ConnectionRequestBuilder.Result.class, Map.of("getStatus", args -> ConnectionRequestBuilder.Status.SUCCESS));
    }

    private void settle() throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        service.run(done::countDown);
        assertTrue(done.await(5, TimeUnit.SECONDS));
    }

    /** Ce que le joueur lit en quittant la file : il y était, ou non. */
    private String leaving(Player player) throws InterruptedException {
        service.leave(player);
        settle();
        return read.getLast();
    }

    @Test
    void aRefusedSecondLoginNeverCostsThePlaceOfThePlayerOnline() throws Exception {
        Player alice = connection();
        online.put(ALICE, alice);
        service.loggedIn(alice);
        service.request(alice, "opale", null);
        // quelqu'un se connecte avec le même pseudo : le proxy le refuse et annonce le départ de cette tentative
        service.disconnected(connection());
        assertTrue(leaving(alice).contains("quitté la file"), read.toString());
    }

    @Test
    void theOwnDepartureOfThePlayerFreesThePlace() throws Exception {
        Player alice = connection();
        online.put(ALICE, alice);
        service.request(alice, "opale", null);
        online.remove(ALICE);
        service.disconnected(alice);
        assertTrue(leaving(alice).contains("aucune file"), read.toString());
    }

    @Test
    void aFastReconnectionStartsFromNothingWhateverTheOrder() throws Exception {
        Player before = connection();
        online.put(ALICE, before);
        service.request(before, "opale", null);
        Player after = connection();
        online.put(ALICE, after);
        // le départ de l'ancienne connexion arrive après l'entrée de la nouvelle
        service.loggedIn(after);
        service.disconnected(before);
        assertTrue(leaving(after).contains("aucune file"), read.toString());
    }

    @Test
    void stoppingRemovesTheBarFromTheScreen() {
        Player alice = connection();
        online.put(ALICE, alice);
        service.request(alice, "opale", null);
        service.shutdown();
        assertEquals(List.of("montrée", "retirée"), bars);
    }

    /** Un objet de Velocity qui répond comme dit, et rien ailleurs. */
    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Map<String, Function<Object[], Object>> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Function<Object[], Object> answer = answers.get(method.getName());
            Class<?> result = method.getReturnType();
            if (answer != null) {
                Object value = answer.apply(args);
                return result == void.class ? null : value;
            }
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                default -> result == boolean.class ? false : result == int.class ? 0 : result == long.class ? 0L
                    : result == Optional.class ? Optional.empty() : result == List.class || result == java.util.Collection.class ? List.of() : null;
            };
        });
    }
}
