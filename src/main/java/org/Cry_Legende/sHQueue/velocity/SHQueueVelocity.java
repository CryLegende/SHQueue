package org.Cry_Legende.sHQueue.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import org.Cry_Legende.sHQueue.core.Messages;
import org.Cry_Legende.sHQueue.core.QueueFiles;
import org.Cry_Legende.sHQueue.core.QueueProtocol;
import org.Cry_Legende.sHQueue.core.Settings;
import org.Cry_Legende.socle.FichierYaml;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Côté proxy : les files d'attente, les commandes des joueurs et /shqueue.
 */
@Plugin(
    id = "shqueue",
    name = "SHQueue",
    version = SHQueueVelocity.VERSION,
    description = "Files d'attente pour entrer sur les serveurs du réseau",
    authors = {"Cry_Legende"}
)
public final class SHQueueVelocity {

    static final String VERSION = "1.6.1";

    private static final String ADMIN_PERMISSION = "shqueue.admin";
    private static final List<String> ADMIN_SUBCOMMANDS = List.of("reload", "list", "send");
    private static final MinecraftChannelIdentifier CHANNEL =
        MinecraftChannelIdentifier.create(QueueProtocol.NAMESPACE, QueueProtocol.NAME);

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataFolder;

    private QueueService service;
    private volatile Settings settings;
    private volatile Messages messages;
    private final List<CommandMeta> shortcutCommands = new ArrayList<>();

    @Inject
    public SHQueueVelocity(ProxyServer proxy, Logger logger, @DataDirectory Path dataFolder) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataFolder = dataFolder;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        // Un fichier illisible n'empêche pas le démarrage : les valeurs du jar servent jusqu'au prochain reload
        try {
            settings = readSettings();
        } catch (IOException e) {
            logger.error("config.yml illisible, valeurs du jar utilisées : {}", QueueFiles.problem(e));
            settings = Settings.of(Map.of(), QueueFiles.bundled("config.yml"));
        }
        try {
            messages = readMessages();
        } catch (IOException e) {
            logger.error("messages.yml illisible, textes du jar utilisés : {}", QueueFiles.problem(e));
            messages = new Messages(Map.of(), QueueFiles.bundled("messages.yml"));
        }
        service = new QueueService(proxy, logger, dataFolder, settings, messages);
        service.start();
        proxy.getChannelRegistrar().register(CHANNEL);

        CommandManager commands = proxy.getCommandManager();
        commands.register(commands.metaBuilder("joinq").aliases("queue", "joinqueue").plugin(this).build(),
            new JoinCommand());
        commands.register(commands.metaBuilder("quitterfile").aliases("leavequeue", "leaveq").plugin(this).build(),
            new LeaveCommand());
        commands.register(commands.metaBuilder("shqueue").plugin(this).build(), new AdminCommand());
        registerShortcuts();
        logger.info("SHQueue : {} file(s) ({}).", settings.queues().size(), String.join(", ", settings.queues().keySet()));
    }

    private Settings readSettings() throws IOException {
        return Settings.of(FichierYaml.charger(dataFolder, "config.yml", logger::info, logger::warn, "queues"),
            QueueFiles.bundled("config.yml"));
    }

    private Messages readMessages() throws IOException {
        return new Messages(FichierYaml.charger(dataFolder, "messages.yml", logger::info, logger::warn),
            QueueFiles.bundled("messages.yml"));
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (service != null) {
            service.shutdown();
        }
    }

    // ------------------------------------------------------------------ événements

    /**
     * Toute connexion vers un serveur à file passe par la file. Dernier à décider : un refus d'un autre plugin
     * (connexion non authentifiée...) l'emporte et le joueur n'est pas mis en file.
     */
    @Subscribe(order = PostOrder.LAST)
    public EventTask onPreConnect(ServerPreConnectEvent event) {
        RegisteredServer target = event.getResult().getServer().orElse(null);
        if (service == null || !event.getResult().isAllowed() || target == null) {
            return null;
        }
        String name = target.getServerInfo().getName();
        if (!service.isQueueServer(name) || service.isOwnConnection(event.getPlayer().getUniqueId(), name)
            || event.getPlayer().getCurrentServer().isEmpty()) {
            return null;
        }
        return EventTask.withContinuation(continuation -> service.decideThenResume(event, continuation::resume));
    }

    /**
     * Expulsé pour un redémarrage : le proxy le déplace sans lui écrire en rouge « vous avez été déconnecté », puisqu'il y retourne tout seul.
     * La file le lui dit à son arrivée. En dernier : le serveur de repli choisi par un autre plugin est gardé.
     */
    @Subscribe(order = PostOrder.LAST)
    public void onKicked(KickedFromServerEvent event) {
        if (service == null || event.kickedDuringServerConnect()) {
            return;
        }
        String server = event.getServer().getServerInfo().getName();
        Component reason = event.getServerKickReason().orElse(Component.empty());
        if (event.getResult() instanceof KickedFromServerEvent.RedirectPlayer redirect && settings.requeueOnKick()
            && service.isQueueServer(server) && QueueService.matches(Text.plain(reason, 400), settings.requeueReasons())) {
            event.setResult(KickedFromServerEvent.RedirectPlayer.create(redirect.getServer(), Component.empty()));
        }
        service.kicked(event.getPlayer(), server, reason);
    }

    @Subscribe
    public void onConnected(ServerPostConnectEvent event) {
        if (service != null) {
            event.getPlayer().getCurrentServer()
                .ifPresent(connection -> service.connected(event.getPlayer(), connection.getServerInfo().getName()));
        }
    }

    /** Connexion au proxy : le niveau du joueur (sa priorité) est lu dans la base, hors des fils du proxy. */
    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        if (service != null) {
            service.loggedIn(event.getPlayer());
        }
    }

    /** Droits du joueur lus par un serveur de jeu (bypass). Jamais transmis à un client. */
    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!CHANNEL.equals(event.getIdentifier())) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (service == null || !(event.getSource() instanceof ServerConnection backend)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            if (QueueProtocol.TYPE_PRIORITY.equals(in.readUTF())) {
                // l'entier est l'ancienne priorité des permissions (0 depuis la 1.2) : ignoré, le niveau vient de la base
                in.readInt();
                service.reported(backend.getPlayer(), in.readBoolean());
            }
        } catch (IOException e) {
            logger.warn("Trame SHQueue illisible depuis {}", backend.getServerInfo().getName());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        if (service != null) {
            service.disconnected(event.getPlayer());
        }
    }

    // ------------------------------------------------------------------ commandes

    private void registerShortcuts() {
        CommandManager commands = proxy.getCommandManager();
        for (CommandMeta meta : shortcutCommands) {
            commands.unregister(meta);
        }
        shortcutCommands.clear();
        for (String shortcut : settings.shortcuts()) {
            if (List.of("joinq", "queue", "joinqueue", "quitterfile", "leavequeue", "leaveq", "shqueue")
                .contains(shortcut)) {
                logger.warn("Raccourci « {} » ignoré : c'est déjà une commande de SHQueue.", shortcut);
                continue;
            }
            CommandMeta meta = commands.metaBuilder(shortcut).plugin(this).build();
            commands.register(meta, new ShortcutCommand(shortcut));
            shortcutCommands.add(meta);
        }
    }

    private void send(CommandSource source, String key, String... replacements) {
        String text = messages.get(key, replacements);
        if (!text.isEmpty()) {
            source.sendMessage(Text.legacy(text));
        }
    }

    private List<String> serverNames(String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return proxy.getAllServers().stream()
            .map(server -> server.getServerInfo().getName())
            .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(lower))
            .sorted()
            .toList();
    }

    /** /joinq [serveur]. */
    private final class JoinCommand implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            if (!(invocation.source() instanceof Player player)) {
                send(invocation.source(), "player-only");
                return;
            }
            String[] args = invocation.arguments();
            String server = args.length >= 1 ? args[0] : settings.defaultQueue();
            if (server.isEmpty()) {
                send(player, "join-usage");
                return;
            }
            service.request(player, server, null);
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] args = invocation.arguments();
            return args.length <= 1 ? serverNames(args.length == 0 ? "" : args[0]) : List.of();
        }
    }

    /** /quitterfile. */
    private final class LeaveCommand implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            if (invocation.source() instanceof Player player) {
                service.leave(player);
            } else {
                send(invocation.source(), "player-only");
            }
        }
    }

    /** /opale... : comme /joinq opale. */
    private final class ShortcutCommand implements SimpleCommand {
        private final String server;

        ShortcutCommand(String server) {
            this.server = server;
        }

        @Override
        public void execute(Invocation invocation) {
            if (invocation.source() instanceof Player player) {
                service.request(player, server, null);
            } else {
                send(invocation.source(), "player-only");
            }
        }
    }

    /** /shqueue : reload, list, send. */
    private final class AdminCommand implements SimpleCommand {

        /** Le nœud précis, ou son parent shqueue.admin (Velocity ne déduit pas les enfants du parent). */
        private List<String> allowed(CommandSource source) {
            boolean all = source.hasPermission(ADMIN_PERMISSION);
            return ADMIN_SUBCOMMANDS.stream()
                .filter(sub -> all || source.hasPermission(ADMIN_PERMISSION + "." + sub))
                .toList();
        }

        @Override
        public void execute(Invocation invocation) {
            CommandSource source = invocation.source();
            List<String> allowed = allowed(source);
            if (allowed.isEmpty()) {
                send(source, "admin.no-permission");
                return;
            }
            String[] args = invocation.arguments();
            String sub = args.length >= 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            if (!allowed.contains(sub)) {
                send(source, "admin.usage", "{subcommands}", String.join("|", allowed));
                return;
            }
            switch (sub) {
                case "reload" -> reload(source);
                case "list" -> service.list(source);
                case "send" -> {
                    if (args.length != 3) {
                        send(source, "admin.send-usage");
                        return;
                    }
                    Player player = proxy.getPlayer(args[1]).orElse(null);
                    if (player == null) {
                        send(source, "admin.player-not-found", "{name}", args[1]);
                        return;
                    }
                    service.request(player, args[2], source);
                }
                default -> send(source, "admin.usage", "{subcommands}", String.join("|", allowed));
            }
        }

        /**
         * Relit config.yml et messages.yml. Les deux fichiers sont lus avant tout remplacement : si l'un est illisible,
         * l'ancienne configuration reste active. Les joueurs en file gardent leur place.
         */
        private void reload(CommandSource source) {
            Settings loaded;
            Messages loadedMessages;
            String file = "config.yml";
            try {
                loaded = readSettings();
                file = "messages.yml";
                loadedMessages = readMessages();
            } catch (IOException e) {
                logger.error("Rechargement annulé, {} illisible : {}", file, QueueFiles.problem(e));
                send(source, "admin.reload-error", "{file}", file, "{error}", QueueFiles.problem(e));
                return;
            }
            settings = loaded;
            messages = loadedMessages;
            service.reload(loaded, loadedMessages);
            registerShortcuts();
            logger.info("SHQueue rechargé : {} file(s) ({}).", loaded.queues().size(), String.join(", ", loaded.queues().keySet()));
            send(source, "admin.reloaded");
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] args = invocation.arguments();
            List<String> allowed = allowed(invocation.source());
            if (args.length <= 1) {
                String input = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
                return allowed.stream().filter(name -> name.startsWith(input)).toList();
            }
            if (!args[0].equalsIgnoreCase("send") || !allowed.contains("send")) {
                return List.of();
            }
            if (args.length == 2) {
                String input = args[1].toLowerCase(Locale.ROOT);
                return proxy.getAllPlayers().stream().map(Player::getUsername)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input)).sorted().limit(50).toList();
            }
            return args.length == 3 ? serverNames(args[2]) : List.of();
        }

        @Override
        public boolean hasPermission(Invocation invocation) {
            return !allowed(invocation.source()).isEmpty();
        }
    }
}
