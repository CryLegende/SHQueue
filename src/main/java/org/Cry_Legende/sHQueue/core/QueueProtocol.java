package org.Cry_Legende.sHQueue.core;

/**
 * Canal entre les serveurs de jeu et le proxy.
 * <p>
 * Trame « priority » : UTF("priority"), int, boolean (shqueue.bypass). Envoyée par le serveur de jeu à l'arrivée du
 * joueur : le bypass vient du LuckPerms partagé par les serveurs, celui du proxy est séparé. L'entier ne sert plus
 * depuis la 1.2 (la priorité est le niveau du joueur, lu par le proxy dans la base) : les serveurs de jeu y écrivent 0
 * et le proxy l'ignore, ce qui laisse les versions se mélanger pendant un déploiement.
 * <p>
 * Les demandes de serveur (/rejoindre) passent par le canal BungeeCord habituel (Connect) : le proxy les reçoit comme
 * n'importe quelle connexion et les fait passer par la file.
 */
public final class QueueProtocol {

    public static final String NAMESPACE = "shqueue";
    public static final String NAME = "main";
    public static final String CHANNEL = NAMESPACE + ":" + NAME;

    public static final String TYPE_PRIORITY = "priority";

    public static final String BYPASS_PERMISSION = "shqueue.bypass";

    private QueueProtocol() {
    }
}
