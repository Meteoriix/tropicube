# Architecture et fonctionnement

## Vue d'ensemble

```mermaid
flowchart LR
    J[Joueurs Java] -->|TCP 25565| V[Velocity]
    B[Joueurs Bedrock] -->|TCP et UDP 19132| G[Geyser]
    G --> F[Floodgate]
    F --> V
    V --> L[Paper Lobby]
    V --> S[Paper SheepWars]
    V --> DP[Docker Socket Proxy]
    DP --> D[Docker Engine]
    V <--> R[(Redis)]
    L <--> R
    S <--> R
    L <--> M[(MySQL)]
    S <--> M
    D --> L
    D --> S
```

Velocity est l'unique point de routage public. Il authentifie directement les profils Java ; Geyser traduit le protocole Bedrock sur ce même proxy et Floodgate fournit une identité UUID stable sans désactiver l'`online-mode` Java. Les deux ponts restent sur Velocity, car aucun backend n'utilise leur API. Le plugin `tropicube-velocity` maintient un catalogue d'instances, restaure celles qui existent encore après son redémarrage, crée les conteneurs nécessaires et les enregistre dynamiquement auprès du proxy. Les serveurs Paper exécutent `TropicubeCore` et leur plugin spécialisé.

L'éditeur local conserve les ressources Maven comme source de vérité et leurs miroirs Docker comme source de build. Il partage le rendu des placeholders nommés via `tropicube-language-api`. Les dispositions des menus, scoreboards et tablists résident dans des manifestes versionnés propres à leur module. Après validation, l'éditeur installe langues et manifestes dans les conteneurs, puis appelle `languageeditorreload <request-id>` par RCON. Core ou Velocity remplace son catalogue en mémoire et écrit un marqueur temporaire de réussite ou d'échec ; l'éditeur attend ce marqueur avant de compter le conteneur comme rechargé. Core publie chaque ensemble sous une nouvelle génération Redis (`runtime-ui:generation:<id>:*`) et ne remplace `runtime-ui:active` qu'après les fichiers et leur manifeste de hashes. Une nouvelle instance vérifie puis restaure cette génération avant de charger ses gestionnaires.

Fallen Kingdoms conserve dans son module le calcul des jours, les alertes de cœur et les coffres progressifs. `GameDay`, `LootTables` et `LootRoller` sont des modèles Java purs ; `LootChestService` charge les chunks de carte sans bloquer puis repasse sur le scheduler Paper pour valider et modifier blocs ou inventaires. Les positions de carte appartiennent à `MapDefinition`, les coffres actifs sont marqués par données persistantes et leurs protections restent des adaptateurs Paper minces. Aucun de ces composants ne dépend du métier SheepWars ni ne justifie une extraction vers Core.

Le HUD Fallen Kingdoms construit un scoreboard personnel par observateur. Ses équipes utilisent le nom réel du profil pour les entrées client, tandis que le texte visible peut conserver le nick. La dépendance `glowingentities`, isolée et relocalisée dans le JAR FK, applique le contour uniquement entre alliés et est nettoyée avec la session. Les alertes d'actionbar respectent l'ordre réapparition, territoire, attaque du cœur, puis état normal.

La restauration vérifie le hash du fichier Redis d'origine puis complète les langues Core dans un fichier temporaire avec les clés manquantes du JAR. Les anciennes valeurs officielles ayant fait l'objet d'une migration explicite sont remplacées par leur nouvelle version ; toute valeur différente, donc personnalisée dans l'éditeur, reste intacte. Le remplacement atomique précède le chargement des langues. Les clés Redis, leur persistance sans expiration et le pointeur de génération ne changent pas ; la restauration ne republie pas la génération. Cette étape empêche une ancienne génération de réintroduire des clés manquantes ou des textes officiels retirés après la migration initiale des configurations.

Deux réseaux Docker séparent les flux :

- `tropicube-net` relie Velocity, Redis, MySQL et les serveurs de jeu ;
- `tropicube-control`, interne, relie uniquement Velocity au proxy du socket Docker.

## Cycle d'une instance

1. Au démarrage, Velocity charge les templates puis restaure les instances encore décrites dans Redis et Docker.
2. Il garantit `min-instances` pour chaque template activé avec `auto-start`.
3. `DockerManager` réserve les ports, crée le conteneur, injecte son environnement, ses labels et ses volumes, puis le démarre.
4. `TropiServerManager` attend que le backend soit joignable avant de l'enregistrer auprès de Velocity.
5. Les comptes de joueurs et l'état de l'instance sont actualisés dans Redis.
6. À la fin d'une partie, le backend demande sa clôture à Velocity. Le proxy réessaie les transferts tant que tous les joueurs ne sont pas revenus au lobby, puis tue et supprime immédiatement le conteneur.
7. Une instance vide et éligible à `auto-stop` est arrêtée après `auto-stop-delay`, sans descendre sous `min-instances`. Seul le template Lobby maintient une instance dès le démarrage du proxy ; SheepWars et Fallen Kingdoms sont créés à la demande.
8. Velocity sonde toutes les 10 secondes les backends prêts. Après 60 secondes sans réponse, il force la suppression du conteneur, de son entrée Velocity et de toutes ses références Redis connues.

Les créations classiques SheepWars ne sont pas limitées à `min-instances` : dès qu'aucune instance `GAME_WAITING` ou `GAME_STARTING` n'a de place, le matchmaking partage une nouvelle création entre les joueurs en attente, jusqu'à `max-instances`. Une seule création simultanée par template est lancée afin d'éviter les doublons, puis une création suivante peut démarrer si des joueurs restent en attente.

À la fin d'une partie, seul un serveur classique sans `HOST_UUID` demande la précréation de sa relève. Une instance personnalisée s'arrête sans publier de demande `CREATE_GAME`, afin qu'une session privée ne déclenche pas une partie publique ou un conteneur inutile.

Le cycle nominal utilise `CREATING`, `STARTING`, `GAME_WAITING`, `GAME_STARTING`, `GAME_PLAYING`, `GAME_ENDING`, `STOPPING` et `STOPPED`, avec `ERROR` comme sortie d'échec. Une instance n'est joignable que si son état et sa capacité le permettent.

Chaque instance porte aussi un mode fonctionnel rétrocompatible : `LOBBY`, `QUICK_PLAY`, `RANKED_4V4`, `RANKED_8V8` ou `CUSTOM`.

La maintenance globale ou par type est orchestrée par Velocity. Elle bloque les nouvelles entrées et créations, laisse les parties actives se terminer jusqu'à l'échéance, puis transfère vers un lobby ou déconnecte proprement. L'état court est partagé dans Redis ; les limites de connexions ne conservent que des compteurs en mémoire et des quarantaines temporaires.

Le MOTD de l'unique entrée publique Velocity affiche une accroche et les types de jeux activés, dédupliqués entre leurs différentes files. Il ne publie ni langues, ni effectif réseau, ni serveur Paper individuel.

Si un arrêt Docker échoue alors que le conteneur reste actif, Velocity restaure l'état jouable antérieur dans son registre et dans Redis. Le Lobby exclut `STOPPING`, `STOPPED` et `ERROR` de ses listes et de ses totaux ; ses menus ne comptent ainsi que les instances en démarrage ou dans un état de jeu actif.

## Responsabilités des modules

### `tropicube-language-api`

Bibliothèque Java pure partagée par Core et Velocity. Elle distingue les valeurs texte, toujours échappées, des composants Adventure riches explicitement autorisés et conserve la lecture des placeholders positionnels pendant leur migration. Un nom de placeholder représente une information métier unique et est réutilisé entre les textes qui reçoivent cette même information. Core et Velocity enrichissent chaque rendu avec `{instance_name}` : la valeur provient respectivement de l'environnement de l'instance Paper et de la connexion courante du joueur au proxy, sans décaler l'association des arguments positionnels restants. Pour les rendus destinés à un joueur, `{player_grade}` fournit uniquement son préfixe de grade formaté ; Core le résout sans SQL depuis son cache local et publie `tropicube:player:grade-display:<uuid>` dans Redis avec une durée de vie de 24 heures afin que Velocity maintienne son propre cache en mémoire. Cette valeur indépendante suit une sémantique dernier écrivain gagnant et Velocity utilise temporairement le grade par défaut tant que le premier chargement n'est pas reçu.

### `tropicube-docker-api`

Bibliothèque commune ombrée dans les plugins qui en ont besoin :

- `ServerTemplate` valide la définition d'un type de serveur ;
- `ServerInstance` représente une exécution concrète et son état ;
- `DockerManager` réserve les ports, crée, inspecte, arrête et nettoie les conteneurs ;
- `RedisManager` centralise le préfixage, la sérialisation JSON, les transactions et les abonnements avec reconnexion.

Les clients Docker et Redis sont fermables. Les abonnements Redis, bloquants par nature, tournent dans des threads virtuels et se réabonnent après une coupure tant que le gestionnaire reste actif.

### `tropicube-velocity`

Le plugin proxy :

- initialise Redis et le client Docker via le socket proxy ;
- charge les templates de `config.yml` ;
- crée, restaure, surveille et retire les serveurs dynamiques ;
- choisit le lobby le moins chargé à la connexion et comme solution de repli ;
- gère les files VIP, les transferts et leurs erreurs ;
- détient l'autorité de la whitelist d'une partie personnalisée, pour la commande, le menu et chaque tentative de connexion ;
- propose les commandes réseau et l'identité `/nick`.

La file `/queue` garde un transfert en cours par instance. Un échec replace le joueur à sa priorité initiale si sa connexion est toujours active. Une déconnexion laisse la tentative se terminer et annule sa réinscription automatique.

À l'arrêt propre de Velocity, le comportement par défaut (`shutdown.stop-dynamic-servers: true`) arrête et supprime tous les conteneurs dynamiques. Chaque instance possède un volume `/data` éphémère nommé à partir de son identifiant et étiqueté `fr.tropicube.dynamic=true`. Velocity le supprime explicitement avec le conteneur et balaie au démarrage les volumes Tropicube devenus orphelins, même si leur conteneur a disparu brutalement. Les anciens volumes anonymes encore attachés sont également demandés à la suppression. Les volumes nommés de MySQL et Redis sont hors de ce périmètre et restent persistants. Un redéploiement qui doit préserver les parties peut temporairement utiliser la valeur `false` ; les backends sont alors restaurés au démarrage suivant.

Les images Lobby et SheepWars préparent Paper au build : `mc-image-helper` télécharge le build épinglé, puis Paperclip en mode `patchonly` récupère le JAR Mojang et génère le runtime sans démarrer de monde. L'image finale embarque le JAR Paper, `cache/mojang_<version>.jar`, `versions/<version>/paper-<version>.jar`, les bibliothèques du bootstrap et les configurations par défaut `bukkit.yml` et `paper-world-defaults.yml` dans `/data`. Docker recopie ce contenu initial dans chaque nouveau volume dynamique vide ; le démarrage d'une instance ne télécharge donc plus ni le serveur ni ces configurations. Le volume reste entièrement propre à l'instance et continue d'être supprimé avec elle.

Le répertoire d'exécution `/server` du proxy est monté en `tmpfs`. Son contenu est initialisé à chaque démarrage depuis `/opt/tropicube/server`, embarqué dans l'image, puis disparaît automatiquement à l'arrêt du conteneur. Velocity ne crée donc plus de volume anonyme persistant. Les scripts de déploiement détectent et suppriment une dernière fois l'ancien volume `/server` lors de la migration.

L'arrêt d'un conteneur est réconcilié avec son état Docker réel. Si le proxy de socket perd la réponse HTTP après avoir transmis la commande, Velocity vérifie si le conteneur est déjà arrêté ; sinon il retente une fois. L'instance n'est marquée en erreur que si les deux commandes échouent et que Docker la voit toujours active.

### `tropicube-core`

Plugin obligatoire sur chaque backend Paper. Son ordre d'initialisation est volontaire : configuration, MySQL, Redis, langues, permissions/grades, économie, données joueurs, HeadDatabase, commandes et listeners.

Il fournit :

- le profil et la langue du joueur ;
- les grades strictement cosmétiques et les profils d'accès `vipLevel`/`modLevel` ;
- l'économie et l'historique des transactions ;
- les sanctions de modération ;
- le formatage du chat et des pseudos ;
- une API Java typée consommée par Lobby et SheepWars.

Les accès MySQL potentiellement longs sont exécutés hors du thread principal dans les flux de connexion, de commande et de boutique. Les modifications Bukkit reviennent ensuite sur le thread serveur.

### `tropicube-lobby`

Le lobby prépare le joueur, fournit son inventaire de navigation et rafraîchit les données d'instances depuis Redis. Ses interfaces permettent de :

- sélectionner un type et une instance ;
- créer ou arrêter une partie personnalisée lorsque le joueur en est l'hôte ;
- changer de langue ;
- acheter un grade VIP avec compensation du débit si l'attribution échoue ;
- utiliser un, deux ou une infinité de doubles-sauts selon les permissions ;
- rejoindre la prochaine partie proposée après un match.

Les écrans Profil utilisent le même inventaire de 54 cases, le même cadrage et les mêmes contrôles que le sélecteur de serveurs et Social. Chaque action annonce explicitement son clic. Les têtes de joueur reçoivent leur profil puis un libellé `displayName` localisé explicite afin que le nom généré par Minecraft ne remplace jamais « Profil » ou « Profil complet ». Social titre sa vue principale « Social • Amis » et présente les demandes d'amis et de party selon la même grille reçues/envoyées ; une invitation de party envoyée peut être annulée au clic droit.

Une vue d'instance privée contient son indicateur de confidentialité et les UUID admis. Le lobby filtre cette vue avant les compteurs, la pagination, le meilleur serveur et le clic final : une partie privée n'est donc jamais rendue pour un joueur non admis. Velocity répète néanmoins le contrôle dans `ServerPreConnectEvent`, qui constitue la frontière de sécurité.

Le matchmaking classique est coordonné par Velocity par template. Tant qu'une création est en cours, les clics du menu et les demandes `/playnext` réutilisent la même `CompletableFuture` au lieu de créer un conteneur supplémentaire. Les UUID sont conservés dans une file FIFO dédupliquée en mémoire, puis transférés automatiquement quand l'instance est enregistrée. Si sa capacité ne suffit pas, les joueurs restants déclenchent une unique instance suivante. Ce mécanisme ne s'applique ni aux parties personnalisées ni aux créations administratives.

Le classé suit un chemin distinct. Le lobby publie temporairement cote, heure d'entrée et taille réellement transférée de la party. Velocity revalide la taille, forme un lot exact 4v4 ou 8v8, élargit la tolérance de cote avec le temps puis crée l'instance correspondante. Le chef est transféré et `PartyCoordinator` déplace uniquement les membres ayant `/party follow on`. Quick Play conserve la sélection « fill first » afin de remplir une partie jusqu'au 8v8 avant d'en ouvrir une autre.

HeadDatabase est optionnel au moment précis du rendu : une icône Material ou une tête générique est utilisée tant que sa base n'est pas chargée.

### `tropicube-sheepwars`

Une instance SheepWars suit les phases attente, sélection, compte à rebours, jeu et fin. Le module gère :

- un mode immuable `QUICK_PLAY`, `RANKED_4V4`, `RANKED_8V8` ou `CUSTOM` injecté par Docker ;
- la cote partagée des deux files, l'incertitude, les placements et les saisons trimestrielles archivées ;
- l'expérience propre à chaque kit Quick Play et une branche exclusive réversible sans effet de gameplay tant que son catalogue n'est pas approuvé ;
- l'enregistrement asynchrone des matchs et l'alimentation des missions, niveaux réseau et scores agrégés de clan ;
- les cartes et points d'apparition rouges/bleus ;
- le choix ou vote de carte ;
- la sélection des équipes, classes et kits ;
- les règles forcées ou personnalisées ;
- l'item et les inventaires de whitelist de l'hôte privé, dont les lectures Redis sont exécutées hors du thread Paper ;
- les scores et statistiques persistantes ;
- les moutons spéciaux issus d'une table de poids immuable filtrant les types désactivés, d'un tirage pondéré indépendant à chaque remise et d'une échéance propre à chaque joueur qui reste due tant que son stock est plein ;
- la cible aérienne unique de laine lumineuse, dont le gestionnaire propre à la manche choisit un centre parmi les candidats de la carte, teste les segments de trajectoire des flèches, applique un bonus pondéré aux survivants de l'équipe puis choisit un autre centre à la réapparition ;
- le retour au lobby et la proposition de revanche.

Les types inclus sont Boarding, TNT, Distort, Darkness, Searching, Fire, Poison, Swap, Meteor, Healing, Lightning, Gravity, Mecha, Strength et Fragmentation.

Les explosions offensives séparent désormais trois responsabilités : l'explosion Paper produit l'effet visuel et la destruction éventuelle des blocs, `PlayerListener` annule ses dégâts natifs pendant l'exécution contrôlée, puis le gestionnaire applique aux seuls ennemis un dégât radial linéaire configuré. Cette séparation empêche les doubles dégâts, dissocie le bonus du kit DPS du rayon et permet aux capacités multiples comme Fragmentation de partager un plafond par cible. Les valeurs sont chargées et validées une fois au démarrage depuis `gameplay-balance`.

### `tropicube-fallenkingdoms`

Ce module exécute une session éphémère sur une `MapDefinition` immuable chargée depuis le catalogue YAML. La session ne connaît aucun nom de carte : Cactus est la première entrée de configuration et `MAP_ID` permet au template de choisir n'importe quelle carte activée. Les agencements 2 à 5 royaumes, spawns, cœurs, régions et bordures sont validés avant l'ouverture du backend.

La machine à états pilote préparation, JcJ, assaut, mort subite et résultat. Les adaptateurs Paper appliquent les protections territoriales, les dégâts de cœur, les vies, la reconnexion, la ruine bornée, les menus de royaume/kit/carte et le HUD localisé. La salle d'attente suit la navigation SheepWars, mais son manifeste `menus.yml` et ses choix restent propres au module. Core persiste les résultats dans les tables génériques `tropicube_game_results`, `tropicube_game_result_players` et `tropicube_game_statistics`; l'identifiant de partie rend l'écriture idempotente. Les résultats et le retour au lobby suivent le protocole de fin de partie décrit ci-dessous. Le domaine ne dépend pas de SheepWars.

Le Lobby encode les seuls réglages FK autorisés dans `PROXY:CREATE_HOST:<uuid>:<template>:<privé>:<options>`. Velocity vérifie le type du template, les noms et le format des valeurs avant de les injecter au conteneur. Paper effectue une seconde validation métier. Les événements publics de phase, dégâts/destruction de cœur, réapparition, élimination, ruine et fin portent tous l'identifiant immuable de session. Un fichier `active-session.lock` interdit de réutiliser un volume dont une partie avait déjà verrouillé le monde.

## Contrats Redis

`RedisManager` préfixe automatiquement les clés avec `tropicube:`. Les appels applicatifs utilisent donc les noms logiques ci-dessous.

| Clé ou canal logique | Producteur | Consommateur | Fonction |
|---|---|---|---|
| `instance:<id>` | Velocity | Tous | JSON de l'instance, dont confidentialité et UUID whitelistés ; TTL 24 h renouvelé à chaque sauvegarde |
| `instances:active` | Velocity | Lobby/Velocity | Ensemble des identifiants actifs |
| `instances:type:<type>` | Velocity | Lobby/Velocity | Index par type |
| canal `servers` | Velocity | Intégrations | `SERVER_STARTED` / `SERVER_STOPPED` |
| canal `commands` | Lobby/jeux/Velocity | Velocity/jeux | Commandes ciblées, notamment `PROXY:CONNECT:<uuid>:<serveur>`, la demande acquittée `PROXY:HOST_WHITELIST:<hôte>:<opération>:<requête>:<joueur>`, sa réponse `SHEEPWARS:HOST_WHITELIST_RESULT:<hôte>:<requête>` et `PROXY:REQUEST_MATCHMAKING:<uuid>` |
| `statistics:<uuid>` | Core | Core/Velocity | Cache de statistiques invalidé seulement après commit MySQL d'un résultat de jeu |
| canal `players` | Velocity | Intégrations | Changements de serveur d'un joueur |
| `party:member:<uuid>` | Core | Core/Velocity/Lobby | Index vers la party du joueur, TTL 24 h |
| `party:<id>:leader` / `party:<id>:members` | Core | Core/Velocity/Lobby | Chef et hash `uuid -> follow`, mis à jour atomiquement par scripts Lua, TTL 24 h |
| `sw:queue-since:<uuid>` | Lobby | Velocity | Début d'attente en millisecondes, TTL 30 min |
| `matchmaking:player:<uuid>` | Velocity | Lobby | Identifiant de l'unique file active, TTL 30 min ; remplacé atomiquement du point de vue du gestionnaire de file et supprimé à l'annulation, au transfert ou à la déconnexion |
| `matchmaking:ranked:stats:<template>` | Velocity | Lobby | Télémétrie JSON versionnée sans UUID : groupes, joueurs réservés, capacité, attente la plus longue et date de mise à jour ; TTL 15 s renouvelé toutes les 5 s |
| `sw:ranked-penalty:<uuid>` | SheepWars | Lobby | Échéance d'interdiction temporaire de file ; TTL égal à la sanction |
| `sw:left-game:<uuid>` | SheepWars | Lobby/Velocity | Instance classée à rejoindre pendant la grâce de 180 secondes |
| `contextual-hint-session:<uuid>` | Core | Core/Lobby | Verrou `SET NX EX` limitant l'aide à un message par session de douze heures |
| `staff-mode:<uuid>` / `staff-previous-mode:<uuid>` | Core | Core | Mode spectateur staff et mode de jeu à restaurer, TTL huit heures |
| `party:offline:<uuid>` | Velocity | Velocity | Instant de déconnexion persistant, TTL 24 h, supprimé à la reconnexion ou après réconciliation |
| `party:invites:<cible>` / `party:invites:sent:<chef>` | Core | Core/Lobby | Index reçus (`chef -> party`) et envoyés (`cible -> party`) d'une même invitation, avec le TTL configurable des invitations ; création, acceptation, refus et annulation mettent à jour les deux index atomiquement par scripts Lua. L'index envoyé est renseigné pour les invitations nouvelles ou renouvelées |
| canal `commands` (`PROXY:FRIEND_JOIN`, `PROXY:PARTY_WARP`) | Core | Velocity | Demandes de transfert social revalidées par le proxy |
| `transfer:<uuid>` | Velocity | Core/Lobby | Marqueur court évitant de traiter un transfert comme une première arrivée |
| `session:initial-lobby-welcome:<uuid>` | Velocity | Lobby | Marqueur à usage unique, TTL 60 s, créé seulement lorsque le premier serveur choisi après connexion au proxy est un lobby ; autorise le grand titre d'accueil puis est immédiatement supprimé |
| `host:<uuid>` | Velocity | Lobby/SheepWars | Partie personnalisée administrée par le joueur |
| `host-creation:<uuid>` | Velocity | Lobby/Velocity | Verrou atomique et temporaire empêchant deux créations personnalisées simultanées |
| `player:uuid:<pseudo>` / `player:name:<uuid>` | Velocity | Velocity/SheepWars | Résolution de l'identité visible et des membres de whitelist déjà vus ; TTL 30 jours renouvelé à la connexion |
| `player:authenticated-name:<uuid>` | Velocity | Core | Nom authentifié indépendant de `/nick`, utilisé par les listes d'amis et les données persistantes ; TTL 30 jours renouvelé à la connexion |
| `post-game:<uuid>` | SheepWars | Lobby | Cible et type proposés par `/playnext`, TTL 120 s |
| `game:rejoin:<uuid>` | Velocity | Velocity | Dernière instance de jeu encore en cours, TTL 5 min ; permet notamment la reconnexion Fallen Kingdoms |
| `settings:auto-replay:<uuid>` | Lobby | Lobby | `OFF`, compteur restant ou `0` en attente de confirmation ; persistant dans Redis |
| `nick:<uuid>` | Velocity | Core/mini-jeux | Pseudonyme, skin et grade d'affichage factice actifs, TTL 24 h renouvelé après reconnexion |
| `player:access:<uuid>` | Core | Velocity | `vipLevel:modLevel:revision`, persistant et remis en cache localement sans I/O dans les callbacks de permissions |
| langue/cache joueur | Core | Core/Velocity | Accélération et synchronisation du profil |

Les messages de transfert ne doivent jamais appeler Bukkit depuis le thread d'abonnement Redis. Chaque plugin planifie les opérations d'entité ou d'inventaire sur le thread Paper.

Le chat global et les messages privés sont relayés par Redis. Chaque message public reçoit un identifiant aléatoire de douze caractères ; le contenu et un contexte borné aux sept messages récents de l'instance restent quinze minutes dans Redis. Seul un membre habilité voit l'action cliquable préparant `/mute ... --evidence`. La capture copie alors le message, son contexte et son empreinte SHA-256 dans MySQL pendant exactement 90 jours. L'identité de l'auteur du signalement n'est exposée que par le workflow staff. Les messages privés non livrés expirent après sept jours et les listes d'ignorés restent en MySQL.

Les bannissements sont autoritaires en MySQL et mis en cache sous `ban:<uuid>` afin que Velocity refuse la connexion avant tout transfert Paper. Une sanction nouvelle est publiée immédiatement au proxy pour expulser une session active. Les actions staff sensibles exigent en plus `staff-session:<uuid>`, session Redis persistante obtenue avec un code TOTP non rejouable ou un code de récupération à usage unique. Velocity supprime cette clé à la déconnexion réelle du réseau, mais pas lors d'un simple transfert Paper ; une clé résiduelle issue d'un arrêt brutal est également purgée à la connexion suivante. La consommation du pas TOTP ou du code de secours verrouille la ligne MySQL dans une transaction avant d'ouvrir la session, ce qui interdit deux validations concurrentes. Les secrets TOTP sont chiffrés AES-256-GCM avec une clé fournie uniquement par l'environnement ; aucune adresse IP ni donnée d'appareil supplémentaire n'est collectée.

Sur Paper, `TropicubeCore` est l'unique fournisseur d'exécution de `tropicube-docker-api`. Lobby et SheepWars le déclarent en dépendance Maven `provided` et le retrouvent via leur dépendance Paper obligatoire vers Core. Leurs JAR ombrés ne doivent jamais réembarquer `fr.tropicube.docker.*`, faute de quoi les objets sociaux échangés entre plugins appartiendraient à des classloaders incompatibles.

Core recopie le pseudonyme et le grade factice d'une identité `/nick` dans un cache visuel local lors de `NICK_APPLY`. Ce cache alimente la tablist et les annonces d'entrée du lobby, tandis que le chat lit la même identité Redis ; aucun de ces affichages ne remplace le grade réel utilisé pour les permissions. Pour `NICK_CLEAR`, Velocity conserve `nick:<uuid>` et `nick:original:<uuid>` jusqu'à ce que le backend possédant le joueur ait restauré son profil ; ce backend supprime ensuite les deux clés hors du thread Paper. La demande reste ainsi rejouable si un message Pub/Sub est perdu ou si le joueur change de serveur. Après avoir actualisé le profil, `displayName`, `playerListName` et la visibilité de l'entité, Core émet localement `PlayerDisplayIdentityChangedEvent`. Les interfaces des mini-jeux utilisent cet événement achevé plutôt que la demande Redis concurrente pour reconstruire leurs tablists et équipes de scoreboard. Le cache est vidé à la désactivation du nick ou au déchargement du joueur, puis restauré depuis `nick:<uuid>` à la reconnexion. Le lobby résout le nom visible depuis `Player#displayName`, actualisé immédiatement par Core à l'activation comme à la désactivation, car le nom du profil Paper peut rester transitoirement obsolète après `setPlayerProfile`.

SheepWars et Fallen Kingdoms consomment `PlayerDisplayIdentityChangedEvent` après une activation ou une suppression de nick, puis réappliquent deux ticks plus tard leur rendu local et leurs entrées de scoreboard. Les événements Redis `GRADE_LOADED` et `GRADE_CHANGED` restent responsables des changements de grade. La tablist SheepWars ne reprend aucun préfixe ni icône : le `displayName` synchronisé est coloré selon l'équipe, ou en gris pour un spectateur. Le chat utilise cette même identité afin de suivre immédiatement `/nick off`. Les équipes de scoreboard continuent séparément d'utiliser le nom de profil envoyé au client pour le contour des entités.

Velocity mémorise le nom authentifié reçu dans `GameProfileRequestEvent` pendant toute la connexion. Les commandes administratives qui doivent cibler l'identité réelle, notamment les suggestions et la résolution de `/pull`, consultent ce cache local sans accès Redis et ne dépendent donc pas du `GameProfile` remplacé par `/nick`.

Les instances de mini-jeu publient `GAME_WAITING`, `GAME_STARTING`, `GAME_PLAYING` puis `GAME_ENDING`. Le lobby présente `GAME_PLAYING` sous le libellé bleu `PLAYING` et autorise la connexion lorsque le jeu prend en charge l'arrivée tardive en spectateur.

Les amitiés sont lues depuis MySQL par Core. Les commandes et les menus Social du lobby n'effectuent jamais ces accès sur le thread Paper et utilisent le nom authentifié conservé par Velocity, même pendant un `/nick`. Sur Java, chaque ami, membre ou demande est représenté par une tête liée à son UUID de profil ; sur Bedrock, une icône vanilla indique plutôt le type et l'état de l'entrée, car Geyser ne peut pas ajouter une texture dynamique au pack de têtes déjà généré lors de son démarrage. Social propose les onglets Amis, Groupe et Clans dans les slots 2, 4 et 6. Chacun emploie la tête HeadDatabase « Mangrove Wood » correspondant à la première lettre visible de son libellé localisé : A/G/C en français et espagnol, F/P/C en anglais et allemand. Le même rendu est conservé dans tous les sous-menus Clans et se recalcule après `/lang`. Le bouton central inférieur affiche les nombres de demandes reçues et envoyées dans le premier onglet, et ouvre les invitations de groupe dans le second. Le sous-menu d'amis sépare les demandes reçues, acceptables par clic gauche et refusables par clic droit, des demandes envoyées, annulables par clic droit ; celui de groupe accepte au clic gauche et refuse au clic droit. Le menu Clans n'affiche pas de bouton d'actualisation permanent ; une relance est proposée seulement après une erreur de chargement. Pour Java, le Lobby initialise la résolution dynamique avec le seul UUID, résout les textures de skin de manière asynchrone côté serveur, partage les requêtes simultanées et met les profils complets en cache. Une résolution échouée ou incomplète expire après cinq secondes, affiche temporairement la tête sans texture et pourra être retentée à la prochaine ouverture. Pour rejoindre un ami, Core vérifie d'abord la relation puis publie l'instance observée ; Velocity revalide la connexion de l'ami, son instance courante, l'état, la whitelist et la capacité. En `GAME_PLAYING`, SheepWars classe déjà toute arrivée tardive comme spectateur. Lorsqu'un chef change d'instance ou exécute `/party warp`, Velocity ne transfère que les membres connectés dont le champ `follow` vaut `1` et vérifie la capacité du lot avant de lancer les connexions. `/party warp <joueur>` publie une demande distincte : Velocity revalide que l'émetteur est encore chef, que la cible appartient toujours au groupe et que son instance possède une place avant de ne transférer que ce membre. L'acceptation d'une invitation vers un autre groupe est un script Lua unique : retrait de l'ancien groupe, promotion ou dissolution, puis insertion dans le nouveau groupe sans état intermédiaire visible.

À la déconnexion, Velocity écrit `party:offline:<uuid>` puis réconcilie le membre après `party.disconnect-grace-seconds`. Le script Lua revalide atomiquement la présence : une reconnexion conserve la party, sinon le membre est retiré. Un chef absent est remplacé par un membre encore en ligne. Dès que le dernier membre connecté part, tous les index sont supprimés et la party est dissoute sans attendre le délai individuel. Un balayage périodique reprend les marqueurs arrivés à échéance après un redémarrage du proxy.

À la fin d'une partie, le lobby consomme atomiquement `settings:auto-replay:<uuid>`. Un compteur positif déclenche `/replay` après deux secondes ; à zéro, `/replayconfirm` est exigé avant de réarmer une série. L'absence de clé ou `OFF` conserve le lien manuel historique.

La purge d'une instance supprime atomiquement son document et ses index principaux, puis balaie les références secondaires connues (`host`, serveur courant, reconnexion, abandon, revanche et post-partie). Chaque référence est relue avant suppression afin de ne pas effacer une valeur réaffectée concurremment à une autre instance.

Un changement de langue publie `LANG_CHANGED:<uuid>:<langue>` sur le canal joueurs. Le lobby reconstruit alors, sur le thread Paper, la hotbar, le scoreboard personnel et la tablist. Le scoreboard du lobby est donc entièrement localisé et reste cohérent que la langue soit changée depuis le menu ou avec `/lang`. La tablist conserve la marque Tropicube, affiche le libellé simple `Lobby` et utilise l'accent violet du réseau pour l'adresse du serveur.

Le tableau de bord Profil appartient à Core et fournit une tête de joueur localisée marquée par données persistantes sur Java, remplacée par une étiquette stable sur Bedrock pour éviter la tête de Steve. Lobby place cette entrée au slot 4 et SheepWars au slot 7 uniquement durant l'attente ; Core reste l'unique gestionnaire du clic. Lobby enregistre une passerelle bornée pour ouvrir ses Paramètres depuis ce tableau de bord. Tous les inventaires Core, Lobby et SheepWars réutilisent `NetworkMenuStyle` sans dépendance métier entre jeux. Le style conserve un cadre gris sans ligne de vitres bleues et les scintillements décoratifs sur Java, mais détecte Geyser par la marque client ou le préfixe Floodgate et supprime les vitres ainsi que les faux enchantements sur Bedrock : les actions restent ainsi isolées dans l'interface tactile sans afficher d'enchantement trompeur. Le pack intégré Geyser complète cette adaptation et son mapping de textures traduit les icônes HeadDatabase statiques.

Le sélecteur de jeux ouvre la fiche du jeu au clic principal. Les raccourcis Java ouvrent les files classées au clic droit et les parties publiques avec `Maj + clic gauche` ou la molette. Si aucun template Ranked n'existe pour le jeu, le menu reste ouvert et affiche un message localisé d'indisponibilité. La catégorie `BETA` ouvre un écran dédié qui adresse directement les templates expérimentaux et permet de quitter la file active ; elle propose actuellement Fallen Kingdoms 1v1 et 2v2. Ces noms indiquent le seuil par royaume : les parties peuvent réunir de deux à cinq royaumes et démarrent dès que chacun compte respectivement au moins un ou deux joueurs. Velocity publie pour chaque template et instance un `InstanceMode` (`QUICK_PLAY`, `RANKED_4V4`, `RANKED_8V8` ou `CUSTOM`) ainsi que le type de jeu et le format destinés à l'affichage. Le scoreboard de file montre alors `jeu • icône • format`, avec 🌴 pour Quick Play, ⚔ pour Ranked, 🧪 pour Beta et ⭐ pour Custom ; le format est omis lorsqu'il est absent. Les parties personnalisées privées restent invisibles hors whitelist et leur création visible dans le sélecteur est verrouillée sous la priorité de grade VIP+.

L'achat d'un grade verrouille dans une même transaction MySQL la ligne du joueur et son compte économie, revalide le grade attendu, débite la différence de prix, écrit la transaction et élève le grade avant commit. Les caches économie et permissions ne sont invalidés qu'après succès, ce qui évite un débit sans grade ou une compensation concurrente fragile.

## Persistance MySQL

Chaque instance SheepWars ou Fallen Kingdoms charge et sauvegarde les préférences de jeu dans une file ordonnée de 256 opérations en attente, hors du thread Paper. Les choix en cours restent prioritaires sur une lecture tardive. Fallen Kingdoms met à jour uniquement le champ choisi, kit ou royaume. À l'arrêt, Core laisse jusqu'à cinq secondes aux opérations acceptées avant de fermer le pool MySQL.

Les migrations MySQL de Core sont listées explicitement sous `db/migration/index.txt`, appliquées dans l'ordre et enregistrées dans `tropicube_schema_migrations`. Toute la préparation du schéma est protégée par le verrou consultatif MySQL `tropicube:core:schema` : les backends Paper lancés simultanément attendent donc le même propriétaire avant leurs vérifications de métadonnées et leurs DDL. Les ajouts et suppressions conditionnels consultent `information_schema.columns` afin de rester idempotents sans dépendre des variantes `ADD/DROP COLUMN IF [NOT] EXISTS` absentes de MySQL. Les tests comparent l'index à toutes les ressources SQL et interdisent ces syntaxes incompatibles afin qu'une migration ajoutée ne puisse pas être ignorée ou casser silencieusement le démarrage.

La progression réseau suit une courbe stable : le niveau `n` commence à `100 × (n-1)²` XP. Core charge ce niveau à la connexion et l'affiche dans la barre d'expérience ; sa jauge représente la progression vers le niveau suivant et se rafraîchit après chaque gain d'XP ou récompense de mission. Les rotations personnelles utilisent le fuseau `Europe/Paris`, une clé par date ou semaine ISO, cinq emplacements quotidiens et trois hebdomadaires. Deux rerolls quotidiens sont accordés par défaut, deux supplémentaires via `tropicube.missions.reroll.bonus`. La réclamation marque la mission, crédite la monnaie, journalise la transaction et ajoute l'XP dans une même transaction SQL afin d'empêcher les doubles récompenses.

Les notifications conservent une clé de message, ses arguments et une action strictement validée pendant sept jours. La pagination, les filtres, la lecture et la suppression sont toujours bornés au propriétaire. Les exports de confidentialité sont produits hors thread Paper dans le dossier privé du plugin, supprimés après sept jours et ne collectent aucune donnée nouvelle. L'anonymisation attend trente jours et reste en `LEGAL_HOLD` tant qu'une sanction active ou une preuve de signalement encore requise existe.

À la rotation trimestrielle SheepWars, l'instance qui observe la nouvelle saison archive les cotes et compte les parties classées. Les clés primaires `(season_id, player_uuid)` rendent l'archive et l'attribution de récompense idempotentes entre instances concurrentes. Seuls les joueurs sans placement restant reçoivent monnaie, titre et badge ; la cote courante subit ensuite le reset souple lors de son premier chargement dans la nouvelle saison.

Les clans sont persistantes et indépendantes des parties. `OWNER`, `OFFICER` et `MEMBER` déterminent les mutations autorisées ; la capacité et le nombre d'officiers sont validés côté SQL. Chaque gain d'XP réseau provenant d'une partie ou d'une mission déclenche une contribution asynchrone, plafonnée par membre et semaine, qui fait progresser le niveau de clan et le défi `CONTRIBUTION`. Les parties classées alimentent séparément `RANKED_MATCHES` et le score saisonnier agrégé. Un balayage quotidien remplace un chef inactif depuis 30 jours par le membre actif ayant rejoint le plus tôt ; chaque transition est auditée.

Le profil agrège identité, niveau, solde, relations, clan et statistiques SheepWars. Un tiers reçoit soit le résumé public, soit les détails réservés aux amis, soit aucun contenu selon la préférence persistante. Le lobby charge ces préférences hors thread Paper, masque seulement les entités selon `EVERYONE`, `FRIENDS`, `PARTY` ou `NOBODY`, puis réapplique le filtre après une arrivée ou un changement. Son sélecteur intelligent privilégie une partie dont le compte à rebours est lancé puis remplit la partie la plus avancée disposant d'assez de places.

L'économie conserve deux décimales et plafonne tout solde à 100 milliards de TropiCoins. Les dépôts et transferts qui dépasseraient ce plafond sont refusés atomiquement sous verrou de ligne ; les récompenses de mission et de saison créditent uniquement la capacité restante dans leur transaction existante. La migration `V012` ramène les anciens soldes supérieurs au plafond à cette valeur.

`DatabaseManager` crée et fait évoluer les tables suivantes au démarrage :

- `tropicube_players` : identité, langue et métadonnées du joueur ;
- `tropicube_economy` : solde courant ;
- `tropicube_transactions` : journal des mouvements ;
- `tropicube_sanctions` : mutes, avertissements et expulsions ;
- `tropicube_grades` : affichage cosmétique et niveaux par défaut des grades ;
- `tropicube_access_audit` : journal des changements de grade et de niveaux, conservé 365 jours par défaut ;
- `tropicube_sheepwars` : choix de kit historique ;
- `tropicube_sheepwars_matches` et `tropicube_sheepwars_match_players` : historique détaillé et cotes avant/après ;
- `tropicube_sheepwars_ratings` : cote unique 4v4/8v8, incertitude, placements et saison ;
- `tropicube_sheepwars_kit_mastery` : XP par kit et branche exclusive ;
- `tropicube_sheepwars_abandons` et `tropicube_sheepwars_preferences` : sanctions graduées et visibilité des détails ;
- `tropicube_sheepwars_hotbar_preferences` : quatre emplacements de combat propres à SheepWars, migrés par `V014`, chargés et sauvegardés hors du thread Paper ;
- `tropicube_sheepwars_season_ratings`, `tropicube_profile_titles`, `tropicube_profile_badges` et `tropicube_season_reward_grants` : archives et récompenses saisonnières idempotentes ;
- `tropicube_notifications`, `tropicube_contextual_hints` et `tropicube_privacy_requests` : centre joueur, aide persistante et workflow de confidentialité ;
- `tropicube_friendships` : paire canonique de joueurs, demandeur, état `PENDING`/`ACCEPTED` et dates ; index par membre, état et ancienneté.

Les grades déclarés dans la configuration Core sont resynchronisés au démarrage. Une modification manuelle en base ou via la sous-commande de définition de grade peut donc être écrasée par la configuration au prochain redémarrage.

## Sécurité réseau

Core bloque par défaut les interfaces sensibles des backends Paper. Un mini-jeu de confiance peut enregistrer un `ProtectedBlockInteractionPolicy` synchrone auprès du gestionnaire de services Bukkit pour autoriser un conteneur dans son propre contexte ; sans décision positive, le blocage réseau demeure. `NetworkProgressionService` permet aussi à un serveur de jeu de masquer localement la barre d'XP réseau sans modifier la progression MySQL, afin que l'expérience vanilla puisse servir au gameplay.

- Velocity authentifie les comptes (`online-mode = true`).
- Geyser écoute uniquement le port public UDP configuré ; Floodgate chiffre ses données avec la clé privée persistée dans `floodgate-data`.
- Les backends Paper sont hors ligne car ils font confiance au forwarding moderne de Velocity.
- `paper-global.yml` exige le même `FORWARDING_SECRET` que `forwarding.secret` côté proxy.
- Redis et MySQL ne sont publiés que sur la boucle locale de l'hôte.
- Le proxy Docker limite les familles d'appels exposées et utilise `no-new-privileges`.
- Les conteneurs dynamiques reçoivent uniquement les secrets nécessaires via leur environnement.

## Gestion des clans depuis Social

Le Lobby présente les onglets Amis, Groupe et Clans dans les emplacements 2, 4 et 6 de Social. La tête localisée Clans remplace l'ancien accès du Profil ; l'appartenance reste visible dans la fiche du joueur. Les écrans de clan restent dans Lobby et utilisent les services Core pour consulter les invitations, membres, contributions, défis et classement, ou effectuer les mutations. Les membres sont paginés par 21 et seules les têtes nécessaires à la page sont résolues. Java conserve les profils ; Bedrock reçoit les icônes vanilla adaptées.

Les écritures d'administration et la succession automatique acquièrent un verrou MySQL nommé `tc:clan:<UUID dérivé du nom de la base>`, partagé entre instances et limité à cinq secondes d'attente, puis utilisent la même connexion transactionnelle pour vérifier et modifier l'état. Le verrou est explicitement libéré avant restitution au pool. La migration `V013` renomme sans perte les six tables, leurs colonnes de relation et leurs index, puis convertit les notifications persistées ; aucune clé Redis n'est ajoutée. Les contributions de gameplay ne prennent pas ce verrou. Les actions de menu transmettent l'identifiant de clan affiché : un écran périmé ne peut pas agir sur un nouveau clan du joueur.

Core intercepte les saisies privées avant les filtres et la publication du chat réseau. Une saisie n'est pas un message public, y compris pour un joueur muet. Le nom, puis le tag, ou le pseudo à inviter sont consommés une seule fois et traités sur le thread Paper. `!` annule ; une nouvelle navigation, la déconnexion ou l'arrêt annulent aussi le contexte. Les accès SQL et les résolutions de profils restent asynchrones. Les réponses de chargement ne s'appliquent qu'à l'inventaire qui les a demandées ; fermer ou changer d'écran les rend inactives. `/lang` actualise l'écran Clans et l'étape de saisie en cours sans réinitialiser son délai.

## Admission, limites et observabilité

Core initialise SQL, Redis, la restauration des interfaces et le catalogue de grades sur un worker de cycle de vie. Les dépendants Lobby/SheepWars attendent `initializeBackend` : leurs connexions Redis sont préparées hors du thread Paper, puis leurs composants Paper sont construits sur le scheduler serveur. Le garde d'admission reste fermé jusqu'à la réussite de cette phase. Le marqueur `TROPICUBE_BACKEND_READY` remplace le message générique `Done` pour les nouvelles créations Velocity. Déployer donc Core, les deux backends et Velocity dans le même lot. Un arrêt du backend referme immédiatement l'admission ; les callbacks de démarrage tardifs sont ignorés.

Le SQL soumis à DatabaseManager passe par un exécuteur avec concurrence et file bornées. Une saturation complète exceptionnellement la future sans bloquer l'appelant. La déconnexion capture les données sur Paper et sauvegarde hors thread ; les permissions Bukkit sont retirées sur Paper. Le chargement d'un profil libère sa connexion de lecture avant d'appeler les autres repositories, évitant l'acquisition imbriquée de connexions. Une erreur de chargement déconnecte le joueur avec un message localisé au lieu de le laisser sans profil.

DockerManager réserve atomiquement la mémoire avant création et la conserve si la suppression du conteneur échoue. À l'initialisation il reconstruit les réservations depuis les limites Docker réelles, même si elles dépassent un budget nouvellement réduit. La file classique conserve les joueurs lorsque seule la mémoire manque et réessaie après cinq secondes. Un dépassement ne déclenche aucune suppression de partie active.

Les nouveaux conteneurs et volumes portent `fr.tropicube.owner`, égal au préfixe configuré. Le nettoyage ignore les ressources d'un autre propriétaire. Pour les ressources historiques sans label, les noms doivent correspondre au préfixe ; les conteneurs doivent aussi appartenir au réseau configuré. Cela permet une pile de validation avec un préfixe et un réseau distincts sur le même daemon.

La table additionnelle `tropicube_schema_checksums` utilise `version` comme clé primaire et enregistre nom de ressource et SHA-256 avant son exécution. Les fins de ligne CRLF sont normalisées en LF pour la portabilité. Une empreinte divergente bloque le démarrage, y compris après une interruption DDL. L'historique préexistant n'est adopté que si le nom correspond et si la ressource correspond au manifeste historique versionné. Les migrations MySQL ne deviennent pas transactionnelles : leur reprise doit rester idempotente et testée. Le verrou de session `tropicube:core:schema` est partagé avec la sauvegarde SQL.

Les clés de diagnostic sont `tropicube:health:proxy` et `tropicube:health:backend:<instanceId>`, mises à jour toutes les 60 secondes par remplacement atomique `SET EX`, TTL 180 secondes. Le proxy publie nombre d'instances, minimum attendu, taille de file et mémoire réservée ; Core publie opérations SQL actives/en attente et disponibilité. L'outil local les lit et agrège les backends sans exposer de données joueur. Ces clés ne servent pas à conserver les parties ; après restauration, les références d'instances sont réconciliées avec Docker comme auparavant.

## Parcours Profil et découverte

La hotbar conserve `0 Jeux`, `2 Social`, `4 Profil`, `8 Boutique` ; Jeux et Social emploient le vert dans les quatre langues. Tous les écrans réseau utilisent un cadre gris sans ligne de vitres bleues. Le Profil garde l'identité en 13, Missions en 20, Notifications en 22, Paramètres en 31 et expose les passerelles Lobby facultatives : Vestiaire en 24, Progression en 30, Guide en 32. Sans Lobby, ces passerelles sont absentes ; le centre Core reste utilisable dans l'attente SheepWars.

Les récompenses de missions réclamables et notifications non lues sont rechargées à chaque ouverture et affichées dans les descriptions. Les lectures affichent un inventaire de chargement distinct ; fermer ou changer de menu invalide leur résultat. Les retours d'action ne rafraîchissent que l'écran encore actif. Les icônes du Profil respectent le rendu Java/Bedrock de NetworkMenuStyle, sans supposer qu'une icône est toujours une tête.

La fiche de jeu affiche les boutons de partie rapide, des formats classés publiés, des parties publiques et de consultation des files classées selon leur disponibilité. `Jeux → Favoris` permet de rejoindre un mode enregistré ou de le retirer par un bouton dédié. Un mode désactivé reste retirable. La fiche présente aussi **Quitter la file** pendant l’attente et la préparation. Le lobby lit la réservation SheepWars `sw:left-game:<uuid>` sans la consommer. Elle expire pendant la grâce existante et SheepWars la retire à la reprise ou à expiration. Velocity revalide cette réservation et l’état du backend avant le transfert, avec une seule demande en vol par joueur. Un échec laisse la réservation utilisable tant qu’elle reste valide.

La migration `V017` crée `tropicube_game_favorites`. La clé primaire `(player_uuid, game_type, game_mode)` évite les doublons, les écritures sont idempotentes, et la suppression du joueur entraîne celle de ses favoris. L’export de confidentialité inclut les favoris. Le Lobby utilise les templates publiés par Velocity pour vérifier les modes au moment du clic. Les favoris ne créent aucun contrat Redis.

`Profil → Dernières parties` propose un filtre SheepWars ou Fallen Kingdoms. Les résultats personnels sont paginés et datés en UTC. SheepWars affiche la variation de cote disponible. Fallen Kingdoms affiche les éliminations, morts et objectifs. V018 ajoute un mode nullable aux résultats génériques. Les entrées antérieures affichent « Mode inconnu ». La lecture SQL est bornée et une réponse tardive respecte l’écran actuellement affiché.

Le Guide est volontaire et présente Jouer, Progresser, Social et Personnalisation. La Progression relit l'XP réseau, réutilise la courbe des récompenses existantes et présente les prochains cosmétiques par niveau dans l'ordre des seuils. Le catalogue Core alimente aussi les acquisitions persistantes et le rendu Lobby décrits ci-dessous. Aucun nouvel écran n'est imposé à la connexion.

### Vestiaire et effets personnels

Le Vestiaire est une interface Lobby enregistrée auprès du Profil Core comme les Paramètres, puis retirée à l'arrêt. Il propose Traînées/Sons, les filtres Tous/Disponibles/Verrouillés, des pages de 21 objets, une fiche avec condition d'accès, aperçu et équipement/déséquipement. L'aperçu ne modifie ni sélection ni acquisition. Les sélections ne sont jamais attribuées automatiquement. Le Guide Personnalisation ouvre le même vestiaire. Les choix par niveau ou VIP sont revérifiés avant équipement ; un VIP perdu suspend l'effet sans effacer la sélection, toujours déséquipable.

Core possède CosmeticCatalog et CosmeticService, leurs instantanés immuables et les transactions SQL. Les consultations utilisent un instantané REPEATABLE READ sur une connexion worker ; l'équipement verrouille la ligne joueur, puis remplace une seule catégorie dans une transaction. Les résultats métier sont explicites, les pannes d'infrastructure restent des futures exceptionnelles. La migration V009 ajoute les clés primaires `(player_uuid, cosmetic_id)` et `(player_uuid, category)` ; les clés étrangères suppriment ces données lors de l'anonymisation existante. L'export inclut les acquisitions et sélections. Aucun nouveau contrat Redis n'est introduit.

Lobby recharge les sélections à chaque arrivée et après mutation. Une génération de requête empêche une ancienne lecture d'écraser un chargement plus récent ; les mises à jour de préférence ont leur propre révision. Le rendu s'appuie uniquement sur ces caches et sur le VIP local actualisé par Core. Une seule tâche Paper cherche les destinataires dans le voisinage spatial et revalide portée, visibilité du joueur source et préférence de chaque destinataire. Les traînées publiques exigent un déplacement ; l'aperçu privé peut être vu immobile. Le son choisi remplace seulement le carillon de première arrivée, au même volume, pour son propriétaire ; les retours de lobby gardent leur comportement antérieur.

La fermeture d'un écran invalide sa session ; les callbacks ne rouvrent jamais un menu fermé. `/lang` reconstruit le vestiaire actif. Déconnexion et arrêt nettoient caches et aperçus ; l'arrêt annule la tâche de rendu, désinscrit les listeners et ferme les écrans du vestiaire.

### Achats et intégration à la progression

Boutique garde Grades (case 11) et ajoute Cosmétiques (15), qui ouvre le même catalogue que Profil. Le retour conserve l'origine Boutique ou Profil pendant les filtres, pages et fiches. La confirmation présente l'objet, son prix, le solde et le solde restant ; elle précise que l'achat est définitif, non transférable et sans équipement automatique. Après réussite, la fiche permet d'équiper explicitement l'objet.

`CosmeticService.buy(player, id, expectedPrice)` verrouille d'abord `tropicube_players`, revérifie l'acquisition et le prix confirmé, puis verrouille `tropicube_economy`. Le débit, `total_spent`, l'acquisition et une transaction économique `PURCHASE` sont écrits dans la même transaction MySQL. Une demande répétée retourne `OWNED` sans débit. Toute erreur SQL avant commit annule les trois écritures. La connexion est rendue au pool après commit/rollback. L'invalidation du solde réutilise `ECONOMY_INVALIDATE` et `economy:balance:<uuid>` ; aucun nouveau message Redis, TTL ou abonnement n'est ajouté. Un échec de publication après commit est journalisé sans annoncer à tort que l'achat a échoué.

Les missions contribuent uniquement par leur XP et monnaie existantes : aucun multiplicateur ni nouvelle récompense n'est introduit. Les seuils sont consultés au moment d'équiper ; les achats restent acquis après reconnexion. Le prix du catalogue est configurable, et l'état affiché est relu à chaque fiche/confirmation.

Les chargements existants de Boutique, Paramètres et Classé possèdent un écran annulable et un contrôle d'identité de l'inventaire. Paramètres attend indépendamment Redis pour l'auto-replay et MySQL pour les préférences, avec une limite de cinq secondes par source ; toute panne ou expiration affiche Réessayer au lieu de laisser le chargement actif. Les retours depuis Classé et Parcourir ramènent au sélecteur de jeux. `/lang` reconstruit les écrans des nouveaux parcours, et Core rafraîchit son propre Profil même sans Lobby. Les sous-menus de notification et de navigation publique placent Retour à gauche et Fermer à droite ; Langues place aussi Fermer à droite.

## Admission classée et finalisation des parties

Le Lobby écrit une demande JSON complète dans `tropicube:matchmaking:request:<uuid>` et publie `PROXY:REQUEST_MATCHMAKING:<uuid>`. Velocity vérifie le template, la présence du joueur et la composition du groupe classé avant d'inscrire la demande. Le Lobby lit l'accusé `tropicube:matchmaking:reply:<uuid>`. La demande et la réponse expirent après 10 secondes. Les files classées restent en mémoire de Velocity et expirent après 30 minutes. Les miroirs `matchmaking:player:<joueur>` et `sw:queue-since:<joueur>` conservent la même durée de vie. Un seul lot complet par template peut attendre une création. L'annulation ou une inscription plus récente invalide la réservation initiale.

Les mises à jour du document `instance:<id>` utilisent une comparaison atomique du document lu avant écriture pour conserver ses autres champs et sa durée de vie. Paper refuse les transitions tardives vers un état antérieur ou terminal. Les mini-jeux écrivent `tropicube:game:return:<id>` avec `PENDING` pour évacuer les joueurs, puis `READY` après la validation SQL. La clé dure 24 heures et sa transition est monotone. Velocity réconcilie la demande, conserve les joueurs en place si le lobby est indisponible et annonce l'arrêt après confirmation de la suppression Docker. Une suppression incomplète du conteneur ou du volume est réessayée toutes les 15 secondes.

La migration additive V015 crée `tropicube_match_reward_outbox`. SheepWars écrit le résultat, la cote, la maîtrise et une ligne de récompense par joueur dans la même transaction. Chaque Core peut reprendre une ligne en supprimant sa clé `(match_id, player_uuid)` dans la même transaction que les effets. Un rollback SQL restitue la ligne. Les missions utilisent la date de la partie. Une coupure brutale avant la première validation SQL peut encore perdre le résultat conservé en mémoire.

### Transferts classés et validation du résultat

Velocity attend la confirmation de connexion de chaque chef de groupe classé et réessaie les transferts en échec. Un serveur ayant accepté des joueurs reste disponible. La transaction de partie écrit la preuve de retour avec le résultat. Une tâche Core réconcilie les preuves arrivées à échéance quand le backend source cesse d’émettre son signal de vie ou publie `PENDING`, puis autorise le retour Redis avec `READY`. Paper reste responsable de la présentation de fin de partie tant qu’il est actif. Velocity supprime le conteneur, son volume et les clés d’instance.

## Instances de test et attente en jeu

Velocity réutilise la création Docker et le retour au lobby pour les instances `TEST`. La whitelist est enregistrée avec l’instance dès la création. Le proxy n’admet que le propriétaire avec la permission administrateur tant que la fonctionnalité est activée. Une seule instance de test peut réserver des ressources à la fois sur un Velocity, en respectant les limites Docker et les drains de maintenance. Le Lobby, le sélecteur proxy et les files écartent les tests. Les mini-jeux inhibent la persistance des résultats et les effets associés au classement, à la progression et aux récompenses. Les choix de kit et de royaumes ainsi que la disposition de barre SheepWars restent en mémoire pendant la session. Une reconnexion au réseau passe par le lobby avant de permettre la reprise via la commande de test.

Velocity est le seul auteur de `matchmaking:phase:<uuid>`. Chaque remplacement est un `SET` avec TTL. La préparation expire après 150 secondes et n’est lue que si le template correspond à la réservation existante. Le transfert expire après 15 secondes et porte un jeton unique effacé par comparaison de valeur à la fin de l’appel. Le Lobby lit ces clés hors du thread Paper et rend l’indicateur dans Jeux et le scoreboard. La réservation existante seule indique une file en attente.

La chasse aux balises se lance depuis **Social → Groupe** par le chef avec au moins deux membres présents dans le même lobby. Les participants partagent les découvertes. Les transferts et départs retirent le joueur, et la chasse se termine s’il reste moins de deux participants. La progression vit en mémoire dans le Lobby.

Le terrain SheepWars conserve le mode réseau `TEST` et ajoute un indicateur `training` au snapshot de l’instance. Velocity vérifie cet indicateur, l’option d’activation, l’état de l’instance et le propriétaire à l’entrée. Un test administrateur continue d’exiger sa permission et son option propres.
