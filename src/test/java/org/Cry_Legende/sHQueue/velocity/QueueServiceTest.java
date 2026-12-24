package org.Cry_Legende.sHQueue.velocity;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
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
    private QueueService service;

    @BeforeEach
    void start() {
        RegisteredServer opale = fake(RegisteredServer.class, Map.of("getServerInfo",
            args -> new ServerInfo("opale", new InetSocketAddress("127.0.0.1", 1))));
        ProxyServer proxy = fake(ProxyServer.class, Map.of(
            "getPlayer", args -> args[0] instanceof UUID id ? Optional.ofNullable(online.get(id)) : Optional.empty(),
            "getServer", args -> args[0].equals("opale") ? Optional.of(opale) : Optional.empty()));
        Settings settings = Settings.of(Map.of("queues", Map.of("opale", Map.of()),
            "priority", Map.of("database", Map.of("url", ""))), QueueFiles.bundled("config.yml"));
        // jamais démarrée : opale reste « pas encore interrogé », tout le monde attend
        service = new QueueService(proxy, NOPLogger.NOP_LOGGER, folder, settings, new Messages(Map.of(), QueueFiles.bundled("messages.yml")));
    }

    @AfterEach
    void stop() {
        service.shutdown();
    }

    private Player connection() {
        return fake(Player.class, Map.of("getUniqueId", args -> ALICE, "getUsername", args -> "Alice", "isActive", args -> true,
            "sendMessage", args -> {
                read.add(PlainTextComponentSerializer.plainText().serialize((Component) args[0]));
                return null;
            },
            "showBossBar", args -> bars.add("montrée"), "hideBossBar", args -> bars.add("retirée")));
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
