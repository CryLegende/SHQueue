package org.Cry_Legende.sHQueue.core;

/**
 * Canal entre les serveurs de jeu et le proxy.
 * <p>
 * Trame « priority » : UTF("priority"), int (plus haute priorité shqueue.priority.&lt;n&gt; du joueur sur ce serveur, 0
 * sans), boolean (shqueue.bypass). Envoyée par le serveur de jeu à l'arrivée du joueur : les permissions y viennent du
 * LuckPerms partagé par les serveurs, celui du proxy est séparé.
 * <p>
 * Les demandes de serveur (/rejoindre) passent par le canal BungeeCord habituel (Connect) : le proxy les reçoit comme
 * n'importe quelle connexion et les fait passer par la file.
 */
public final class QueueProtocol {

    public static final String NAMESPACE = "shqueue";
    public static final String NAME = "main";
    public static final String CHANNEL = NAMESPACE + ":" + NAME;

    public static final String TYPE_PRIORITY = "priority";

    public static final String PRIORITY_PERMISSION = "shqueue.priority.";
    public static final String BYPASS_PERMISSION = "shqueue.bypass";

    private QueueProtocol() {
    }
}
