package org.Cry_Legende.sHQueue.bukkit;

import org.Cry_Legende.sHQueue.core.QueueProtocol;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Côté serveur de jeu, sans fichier de configuration (tout se règle sur le proxy) :
 * <ul>
 * <li>/rejoindre pour les menus, PNJ, objets et plugins qui lancent une commande au nom du joueur (une commande tapée
 * par le joueur est prise par le proxy avant d'arriver ici) : elle demande le serveur au proxy comme le ferait un menu,
 * et SHQueue côté proxy fait passer la demande par la file ;</li>
 * <li>à l'arrivée d'un joueur, ses droits de file (shqueue.priority.&lt;n&gt;, shqueue.bypass) sont transmis au proxy :
 * ils viennent du LuckPerms partagé par les serveurs.</li>
 * </ul>
 */
public final class SHQueueBukkit extends JavaPlugin implements Listener {

    private static final String BUNGEE_CHANNEL = "BungeeCord";
    /** Ticks entre l'arrivée du joueur et l'envoi de ses droits : le proxy a fini de le connecter. */
    private static final long REPORT_DELAY_TICKS = 20L;

    @Override
    public void onEnable() {
        // Un premier chargement à chaud n'enregistre pas les permissions de plugin.yml : on le fait soi-même
        PluginManager pm = getServer().getPluginManager();
        for (Permission permission : getPluginMeta().getPermissions()) {
            if (pm.getPermission(permission.getName()) == null) {
                pm.addPermission(permission);
            }
        }
        getServer().getMessenger().registerOutgoingPluginChannel(this, BUNGEE_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, QueueProtocol.CHANNEL);
        pm.registerEvents(this, this);
        PluginCommand command = getCommand("rejoindre");
        if (command != null) {
            command.setExecutor(this);
        }
    }

    @Override
    public void onDisable() {
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            getLogger().info("/" + label + " se lance au nom d'un joueur (menu, PNJ, objet) ; depuis la console : proxycommand shqueue send <joueur> <serveur>");
            return true;
        }
        if (args.length != 1 || args[0].isBlank()) {
            getLogger().warning("/" + label + " lancée pour " + player.getName() + " sans nom de serveur : rien n'est demandé au proxy.");
            return true;
        }
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("Connect");
            out.writeUTF(args[0]);
            player.sendPluginMessage(this, BUNGEE_CHANNEL, bytes.toByteArray());
        } catch (IOException e) {
            getLogger().warning("Demande de serveur impossible pour " + player.getName() + " : " + e.getMessage());
        }
        return true;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        getServer().getScheduler().runTaskLater(this, () -> report(player), REPORT_DELAY_TICKS);
    }

    /** Plus haute priorité shqueue.priority.&lt;n&gt; accordée au joueur, et son bypass, vers le proxy. */
    private void report(Player player) {
        if (!player.isOnline()) {
            return;
        }
        int best = 0;
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            String node = info.getPermission();
            if (info.getValue() && node.startsWith(QueueProtocol.PRIORITY_PERMISSION)) {
                try {
                    best = Math.max(best, Integer.parseInt(node.substring(QueueProtocol.PRIORITY_PERMISSION.length())));
                } catch (NumberFormatException ignored) {
                    // shqueue.priority.* ou autre nœud non numérique : ignoré
                }
            }
        }
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(QueueProtocol.TYPE_PRIORITY);
            out.writeInt(best);
            out.writeBoolean(player.hasPermission(QueueProtocol.BYPASS_PERMISSION));
            player.sendPluginMessage(this, QueueProtocol.CHANNEL, bytes.toByteArray());
        } catch (IOException e) {
            getLogger().warning("Droits de file de " + player.getName() + " non transmis : " + e.getMessage());
        }
    }
}
