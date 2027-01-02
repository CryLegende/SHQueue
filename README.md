<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# SHQueue

*Files d'attente pour entrer sur les serveurs du réseau*

<img src="https://img.shields.io/badge/Paper%20%C2%B7%20Velocity-26.3-f2a900?style=for-the-badge" alt="Paper · Velocity 26.3"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale%20%C2%B7%20Lobby%20%C2%B7%20Login%20%C2%B7%20Proxy-3aa655?style=for-the-badge" alt="SkyHand Opale · Lobby · Login · Proxy">

</div>

---

## Présentation

Files d'attente pour entrer sur les serveurs du réseau

Le même jar se pose sur le proxy Velocity, qui tient les files, et sur les serveurs de jeu, qui fournissent `/joinq` (alias `/rejoindre`) aux menus, PNJ et objets. Le proxy ne déclare pas `/rejoindre` : ce nom reste aux serveurs de jeu.

- **Une seule porte.** Toute connexion vers un serveur qui a une file y passe, d'où qu'elle vienne : `/joinq`, un raccourci comme `/opale`, un menu, un PNJ, `/server`, un autre plugin. Le joueur entre tout de suite si personne n'attend et que le serveur peut le recevoir ; sinon il entre en file et attend son tour là où il est.
- **Dès l'arrivée sur le réseau.** Un joueur reconnu peut aller droit sur le serveur de jeu, sans passer par un autre. Si ce serveur est fermé, plein ou en train de rouvrir, il arrive à la place sur le premier serveur sans file de la liste `try` de `velocity.toml`, déjà dans la file.
- **Au rythme du serveur.** Quelques joueurs seulement peuvent être en train d'entrer au même moment (`entering-at-once`), et chacun qui entre laisse partir le suivant. Peu de monde : tous entrent ensemble, un jour ordinaire comme après un redémarrage. Une foule : la file va vite quand le serveur est libre, moins vite quand il peine. La priorité la plus haute passe devant, puis l'ordre d'arrivée.
- **Serveur fermé, qui démarre ou plein.** La file attend, puis repart dès la réouverture. Un joueur expulsé pour un redémarrage est remis en file dès son arrivée sur le serveur de repli, sans message de déconnexion : il lit quand il y retourne.
- **Un joueur refusé ne bloque personne.** Les suivants passent pendant qu'il attend son nouvel essai ; après plusieurs refus d'affilée il sort de la file avec la raison donnée par le serveur. Si plusieurs joueurs différents sont refusés d'affilée (liste blanche, démarrage), la file s'arrête et réessaie avec un seul joueur de temps en temps, sans sortir personne.
- **Ce que voit le joueur.** Une barre de boss avec l'état du serveur, un temps d'attente qui descend (pendant un redémarrage : le temps habituel jusqu'au retour en jeu, mesuré par le proxy à chaque fois) et sa place s'il doit attendre son tour ; un message à l'entrée en file avec un bouton pour la quitter.
- **Priorités.** La priorité d'un joueur est son niveau du réseau, lu par le proxy dans MariaDB (requête réglable dans `config.yml`), sans aucune permission : un joueur qui entre en file depuis le serveur de connexion a lui aussi sa vraie priorité. Elle est lue à sa connexion puis, à son entrée en file, si la dernière lecture est plus vieille que `refresh-seconds`. Base arrêtée ou requête en erreur : le niveau déjà connu du joueur, sinon 0, la file n'attend jamais la base.

Rien n'attend sur un fil du proxy : interrogations des serveurs, envois et décisions passent par un fil à part.

Utilisé sur : **Opale · Lobby · Login · Proxy**.

## Dépendances

- MariaDB (compte en lecture seule) pour les priorités : le pilote est inclus dans le jar et n'est chargé que sur le proxy.
- LuckPerms (serveurs de jeu ou proxy) pour le bypass.

## Commandes

| Commande | Alias | Description | Permission |
|---|---|---|---|
| `/joinq [serveur]` | `/queue`, `/joinqueue` ; `/rejoindre` sur les serveurs de jeu seulement | Entrer dans la file d'un serveur (serveur sans file : envoi direct). Sans nom : la file `default-queue`. Proxy, et serveurs de jeu pour les menus, PNJ et objets ; là, un plugin qui déclare `/rejoindre` le garde. | — |
| `/quitterfile` | `/leavequeue`, `/leaveq` | Quitter la file d'attente (proxy). | — |
| `/<raccourci>` | — | Comme `/joinq <serveur>`, un par entrée de `shortcuts` (proxy). | — |
| `/shqueue reload` | — | Relit `config.yml` et `messages.yml` ; les joueurs en file gardent leur place. Un fichier illisible annule le rechargement. | `shqueue.admin.reload` |
| `/shqueue list` | — | Files, état des serveurs, joueurs en attente avec leur priorité. | `shqueue.admin.list` |
| `/shqueue send <joueur> <serveur>` | — | Met un joueur dans la file d'un serveur, ou l'y envoie si personne n'attend. | `shqueue.admin.send` |

`/shqueue` n'existe que sur le proxy : elle se tape dans sa console, ou en jeu quand le proxy ne la refuse pas.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shqueue.bypass` | Entrer sans passer par la file, même quand le serveur est plein | `op` |
| `shqueue.admin` | Tout `/shqueue` (parent de `shqueue.admin.reload`, `.list`, `.send`, sur le proxy) | — |

## Configuration

Fichiers par défaut, avec des valeurs d'exemple. Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/shqueue/   (proxy ; rien à régler sur les serveurs de jeu)
├── <a href="src/main/resources/config.yml">config.yml</a>     files, cadence, états des serveurs, refus, retour en file, base des priorités, barre de boss
└── <a href="src/main/resources/messages.yml">messages.yml</a>   messages, barre de boss, /shqueue
</pre>

Priorités : section `priority` de `config.yml` (adresse JDBC, compte, requête, `refresh-seconds`). Un compte en lecture seule suffit, par exemple `GRANT SELECT ON Global.shnetworklevel TO 'shqueue'@'127.0.0.1'`.

## Compilation

Java 25 et Maven :

```bash
mvn clean package
```

Le pom parent et les classes communes viennent de [SHSocle](https://github.com/CryLegende/SHSocle) : `mvn install` dans son dossier avant la première compilation.

Le jar est généré dans `target/`.

---

<div align="center">

<sub>Développé par <b>Cry_Legende</b> pour le serveur <b>SkyHand</b> · Tous droits réservés</sub>

</div>
