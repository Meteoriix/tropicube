# Fallen Kingdoms d’Epicube — game design historique et cible Tropicube

## Statut et rôle du document

Cette page conserve les références historiques du Fallen Kingdoms d’Epicube et explique l'expérience adaptée par Tropicube. Au 14 septembre 2026, `tropicube-fallenkingdoms` fournit une V1 Paper jouable et le template Velocity actif utilise la carte Cactus.

La [spécification technique](FALLEN_KINGDOMS_TECHNICAL_SPEC.md) fixe les règles V1 Tropicube lorsqu'elles diffèrent de l'historique ou lorsqu'une source manque. Elle distingue les services réseau déjà disponibles des travaux qui restent à livrer. Les détails historiques incertains ne doivent jamais devenir une règle implicite du futur jeu.

## Adaptation Tropicube prévue

Tropicube conserve le cœur du mode : plusieurs équipes bâtissent, exploitent les ressources, défendent un cœur et organisent des sièges. La cible approuvée prévoit deux à cinq équipes équilibrées, trois à six joueurs par équipe en Quick Play, les kits Mineur, Fermier, Éclaireur, Enchanteur et Alchimiste, ainsi que les phases de préparation, JcJ, assaut, mort subite et résultat. Chaque joueur reçoit également 32 steaks au lancement.

Le parcours réseau cible suit les conventions actuelles : le joueur choisit Fallen Kingdoms depuis **Jeux**, rejoint une instance publique `QUICK_PLAY` ou crée une partie personnalisée publique ou privée s'il possède le niveau requis. Les choix d'équipe, de kit et de carte s'effectuent dans l'instance au moyen de menus localisés ; une arrivée après le verrouillage du roster est spectatrice. À la fin, Velocity transfère les joueurs vers un lobby puis détruit l'instance éphémère.

La chronologie cible découpe la partie en six jours de dix minutes : préparation au jour 1, JcJ à 10 minutes, assauts et vulnérabilité des cœurs à 20 minutes, mort subite à 40 minutes et résolution forcée à 60 minutes. Les joueurs construisent librement dans leur propre base ; dans la zone commune, seule la TNT peut être posée. Une base ennemie accepte elle aussi uniquement la TNT, à partir de l'assaut.

Le monde alterne cinq minutes de jour et cinq minutes de nuit à partir du lancement. La nuit conserve la moitié des apparitions naturelles de monstres et 10 % des Creepers naturels conservés apparaissent chargés. Le silex possède 25 % de chance de base et la poudre à canon des Creepers est doublée afin que la préparation des sièges reste viable. Avant l'assaut, les limites des bases ennemies sont matérialisées par une paroi de particules proche d'une world border et restent physiquement infranchissables.

La constitution des royaumes maximise les choix exprimés par les joueurs. Les couleurs actives sont sélectionnées dans le pool autorisé par la carte, sans priorité Bleu/Rouge ; seules les préférences incompatibles avec l'équilibre sont réaffectées, avec un tirage équitable entre joueurs à égalité.

Toutes les surfaces joueur doivent respecter les conventions Tropicube : Adventure/MiniMessage, les quatre langues `fr`, `en`, `de` et `es`, actions de clic explicites, cadrage `NetworkMenuStyle`, retour à gauche et fermeture à droite. Menus, hotbar, scoreboard et tablist se rafraîchissent après `/lang` sans reconnexion. Les clients Bedrock via Geyser/Floodgate participent au même flux et reçoivent les alternatives visuelles nécessaires lorsque le rendu Java n'est pas fiable.

Le scoreboard actif affiche le jour courant et le délai avant la prochaine phase. Les royaumes y sont nommés par leur couleur seule, comme dans le menu de choix d'équipe. Chaque joueur voit les pseudonymes colorés par royaume et uniquement ses alliés surlignés, y compris après reconnexion, réapparition ou changement d'identité. Le menu des kits détaille les quantités, variantes de potions et enchantements à partir de leur définition réelle. Lorsqu'un cœur subit un dégât valide, il devient globalement invulnérable pendant 20 ticks ; ses membres reçoivent une alerte sonore et une actionbar clignotante, sans masquer une alerte prioritaire de réapparition ou de territoire.

Dix coffres neutres de Cactus restent vides pendant le jour 1, puis remplacent leur contenu au début de chaque jour 2 à 6 avec trois tirages pondérés. Les premières tables favorisent la poudre à canon et les ingrédients courants ; les chances de pommes dorées, TNT et diamants augmentent ensuite. Ces coffres préplacés sont utilisables uniquement pour retirer du butin : les dépôts, entonnoirs, déplacements et destructions sont bloqués afin qu'aucun objet joueur ne soit effacé au réapprovisionnement.

Le classement Fallen Kingdoms est prévu **après le socle V1**. Ses files seront des formats fixes propres au jeu et sa cote Elo est indépendante de celle de SheepWars : un joueur dispose d'une cote par jeu, non d'une cote réseau commune. Les règles de composition des files et la politique de variation de cote multi-royaumes seront définies lors de cette phase classée ; elles ne réutiliseront pas par défaut les formats 4v4/8v8 de SheepWars.

Le Fallen Kingdoms d’Epicube était un jeu Minecraft de stratégie, de survie et de PvP opposant plusieurs royaumes. Chaque équipe devait exploiter les ressources de la carte, s’équiper, défendre sa base puis attaquer les royaumes adverses afin de détruire leur cœur.

Il s’agissait d’une adaptation fortement automatisée du Fallen Kingdoms créé et popularisé dans la communauté Minecraft francophone par Zelvac. Epicube avait transformé le concept original — normalement organisé manuellement sur plusieurs heures — en un véritable mini-jeu public : équipes prédéfinies, cartes spécialisées, chronomètre, kits, protections de zones, objectifs automatiques, cœur à défendre et élimination gérée par le serveur.

> Epicube ayant fermé et ses anciennes pages officielles n’étant plus disponibles, certaines caractéristiques ont évolué au fil des années. La description ci-dessous reconstitue principalement la version historique des années 2014–2016, à partir de vidéos d’époque, de témoignages et de reproductions techniques du jeu.

## 1. Concept général

Chaque équipe représente un royaume et possède :

* une couleur ;
* une base située dans une zone protégée ;
* un point d’apparition ;
* un cœur matérialisé par un cristal de l’End ;
* des ressources naturelles à proximité ;
* des joueurs ayant chacun choisi un kit ;
* un nombre limité de membres, généralement jusqu’à six joueurs.

Les couleurs attestées sont :

* Bleu ;
* Rouge ;
* Vert ;
* Jaune ;
* Orange.

Une partie pouvait donc réunir jusqu’à cinq royaumes, potentiellement une trentaine de joueurs lorsque toutes les équipes étaient complètes.

La partie repose sur quatre activités principales :

1. récolter des ressources ;
2. construire et fortifier son royaume ;
3. combattre les joueurs ennemis ;
4. attaquer et détruire les cœurs adverses.

La dernière équipe dont le cœur demeure intact remporte la partie.

---

## 2. Différence avec le Fallen Kingdoms originel

Dans les règles originales, chaque équipe devait construire un royaume dans une zone délimitée, remplir plusieurs objectifs architecturaux ou matériels, puis pénétrer dans une salle des coffres ennemie et l’occuper pendant un certain temps.

La version Epicube simplifiait et automatisait cette condition de victoire :

| Fallen Kingdoms traditionnel                 | Adaptation Epicube                            |
| -------------------------------------------- | --------------------------------------------- |
| Salle des coffres construite par les joueurs | Cœur placé à l’avance dans chaque base        |
| Objectifs à construire avant l’assaut        | Progression principalement régie par le temps |
| Occupation de la salle adverse               | Destruction du cœur adverse                   |
| Arbitrage manuel des règles                  | Restrictions appliquées par le serveur        |
| Parties privées très longues                 | Mini-jeu public et plus rythmé                |
| Équipes constituées à l’avance               | Sélecteur automatique d’équipe                |
| Peu ou pas de classes                        | Système de kits spécialisés                   |

Le résultat conservait l’esprit du mode original — collecte, construction, diplomatie, guerre et siège — tout en proposant une partie plus accessible et moins dépendante d’un arbitre.

---

# 3. Le lobby et la préparation de la partie

Avant le lancement, les joueurs apparaissaient dans un lobby d’attente. Ils pouvaient y sélectionner leur équipe et leur kit grâce à des objets interactifs placés dans leur inventaire.

## Sélecteur d’équipe

Un objet, vraisemblablement une bannière, ouvrait l’interface de sélection des équipes. La couleur de la bannière pouvait refléter l’équipe choisie.

L’interface présentait les cinq royaumes disponibles ainsi que leur nombre actuel de joueurs. Un équilibrage pouvait empêcher ou limiter l’arrivée de trop nombreux joueurs dans la même équipe.

## Sélecteur de kit

Une étiquette permettait d’ouvrir le menu des kits. Le kit sélectionné déterminait le matériel obtenu au commencement de la partie.

## Retour au lobby

Un lit permettait de quitter le serveur de jeu et de retourner au lobby général d’Epicube.

## Tableau d’informations

Un scoreboard affichait notamment :

* le nom ou l’identifiant de la partie ;
* le temps restant avant le lancement ;
* la phase ou le jour en cours ;
* le nombre de joueurs dans chaque équipe ;
* l’état des royaumes ou de leurs cœurs ;
* éventuellement l’adresse d’Epicube.

Lorsque suffisamment de joueurs étaient présents, un compte à rebours annonçait le départ.

---

# 4. Les kits

Les équipements exacts ont pu varier selon les mises à jour, mais quatre grands kits de la version Epicube sont particulièrement bien documentés.

## Mineur

Le Mineur est spécialisé dans l’extraction rapide des ressources.

Équipement reconstitué :

* une pioche en pierre avec Efficacité I ;
* une pioche en fer partiellement usée avec Efficacité I.

Son rôle consiste à descendre rapidement dans les mines et à fournir au royaume :

* fer ;
* charbon ;
* or ;
* redstone ;
* lapis-lazuli ;
* diamants ;
* matériaux de construction.

Il procure un avantage immédiat au début, quand chaque minute passée à obtenir du fer ou des diamants compte.

## Fermier

Le Fermier assure l’approvisionnement en nourriture et peut améliorer le butin obtenu sur certains animaux.

Équipement reconstitué :

* seize poudres d’os ;
* une épée en bois usée ;
* Butin III ;
* Aura de feu I.

La poudre d’os accélère les cultures. L’épée enflammée permet de tuer les animaux tout en récupérant directement de la viande cuite, avec davantage de butin grâce à l’enchantement.

Selon les cartes, ce kit pouvait également interagir de manière particulièrement rentable avec certains monstres ou ressources personnalisés.

## Éclaireur

L’Éclaireur est consacré à la mobilité, à l’exploration et aux engagements rapides.

Il disposait de plusieurs potions de vitesse, sous différentes formes :

* potion de vitesse personnelle ;
* potion jetable de vitesse ;
* version de Vitesse II ;
* potion à durée prolongée ;
* potion jetable à durée prolongée.

Ses fonctions naturelles étaient :

* découvrir rapidement les accès aux mines ;
* surveiller les bases adverses ;
* rejoindre un combat ;
* poursuivre un ennemi ;
* battre en retraite ;
* transporter rapidement des ressources ou du matériel entre les joueurs.

## Enchanteur

L’Enchanteur fournit à son équipe une avance importante dans l’amélioration de l’équipement.

Matériel documenté :

* 128 fioles d’expérience ;
* une enclume ;
* plusieurs livres d’enchantement ;
* Tranchant I et II ;
* Protection I et II ;
* Épines I ;
* Recul II.

L’équipe doit toutefois disposer des niveaux nécessaires et des objets auxquels appliquer les livres. Ce kit devient particulièrement puissant si les ressources sont mutualisées : au lieu de conserver les livres pour lui-même, l’Enchanteur peut fabriquer les armes et armures des combattants du royaume.

## Complémentarité des rôles

Une équipe organisée pouvait répartir ses tâches ainsi :

* Mineur : minerais et diamants ;
* Fermier : nourriture et élevage ;
* Éclaireur : reconnaissance et mobilité ;
* Enchanteur : amélioration de l’équipement ;
* autres joueurs : construction, défense ou PvP.

Les kits ne constituaient donc pas nécessairement des classes rigides. Une fois l’équipement distribué, tous les joueurs restaient libres de miner, construire ou combattre.

---

# 5. Les cartes

Epicube proposait plusieurs cartes spécifiquement conçues pour le mode. Parmi les noms attestés figurent notamment :

* Cactus ;
* Apocalypse ;
* Yeti.

Ces cartes ne se limitaient pas à un décor différent. Leur relief et leurs ressources modifiaient réellement la stratégie.

## Organisation générale

Chaque royaume disposait normalement :

* d’une base ou d’un emplacement constructible ;
* d’une structure en bedrock délimitant les éléments essentiels ;
* d’un cœur ;
* d’un passage permettant de rejoindre la surface ;
* d’un réseau de grottes ;
* de ressources réparties de façon équilibrée ;
* d’un accès au centre ou aux territoires communs.

Les bases étaient séparées afin de laisser une véritable zone d’exploration et de combat entre les royaumes.

## Carte Cactus

Cactus utilisait un environnement désertique. Des témoignages d’époque évoquent notamment :

* des cactus exploitables ;
* des ressources visibles à la sortie de la structure en bedrock ;
* des blocs de minerai ou des ressources spéciales ;
* des mécanismes personnalisés liés à certains monstres.

Une particularité communautaire attribuée à cette carte est la possibilité d’obtenir des diamants grâce à un mob tué dans des conditions précises, notamment après l’avoir enflammé. Il s’agissait vraisemblablement d’une mécanique propre à la carte ou au serveur, et non du Minecraft classique.

## Carte Apocalypse

Apocalypse proposait un terrain plus hostile mêlant notamment glace, lave et relief accidenté. Elle semble avoir favorisé :

* les chutes ;
* les dégâts environnementaux ;
* les déplacements risqués ;
* les défenses naturelles ;
* les combats dans des passages étroits.

## Carte Yeti

Yeti était une carte plus tardive, initialement présentée comme accessible aux joueurs VIP. Son environnement enneigé et montagneux renouvelait les itinéraires de minage et d’assaut.

---

# 6. La base d’un royaume

La base constitue à la fois :

* le foyer de l’équipe ;
* son atelier ;
* son entrepôt ;
* son point de réapparition ;
* sa forteresse ;
* l’emplacement de son cœur.

## Zone constructible

Les joueurs peuvent généralement poser et casser librement des blocs à l’intérieur de leur propre territoire. La limite est contrôlée automatiquement afin d’empêcher la construction anarchique sur toute la carte.

Cela oblige chaque équipe à concentrer ses infrastructures dans sa base :

* murs ;
* tours ;
* escaliers ;
* portes ;
* ateliers ;
* fours ;
* coffres ;
* fermes ;
* postes d’archers ;
* défenses autour du cœur.

## Le cœur

Le cœur du royaume est représenté par un cristal de l’End. Il constitue la condition d’existence de l’équipe.

Dans les reproductions techniques directement inspirées d’Epicube, ce cœur possède environ 500 points de vie. Cette valeur est crédible pour la version historique, mais peut avoir changé selon la période.

Ses propriétés principales sont :

* il appartient à une équipe précise ;
* les membres de cette équipe ne peuvent pas l’endommager ;
* les ennemis peuvent le frapper lorsque les assauts sont autorisés ;
* ses points de vie sont suivis par le serveur ;
* lorsqu’ils atteignent zéro, le royaume est éliminé.

Le cœur remplace donc à la fois le drapeau et la salle des coffres du jeu originel.

## Défense du cœur

Les joueurs peuvent concevoir une forteresse autour de lui, avec certaines limites imposées par le serveur. Une bonne défense peut utiliser :

* plusieurs épaisseurs de murs ;
* des couloirs étroits ;
* des angles permettant de tirer à l’arc ;
* des différences de hauteur ;
* des portes et passages contrôlés ;
* de faux accès ;
* des postes défensifs ;
* des matériaux résistants aux explosions.

Le cœur ne doit toutefois pas devenir totalement inaccessible. Les protections empêchent normalement les solutions abusives telles qu’un enfermement absolu dans la bedrock ou l’obsidienne.

---

# 7. Récolte et économie de ressources

Au début de la partie, les équipes doivent devenir autonomes.

## Ressources essentielles

Les priorités sont généralement :

* bois pour les outils et les constructions ;
* nourriture pour survivre et régénérer ;
* charbon pour les torches et les fours ;
* fer pour les armures, épées, seaux et outils ;
* diamants pour l’équipement de haut niveau ;
* lapis-lazuli pour les enchantements ;
* redstone pour les mécanismes ;
* sable et poudre à canon pour la TNT ;
* ingrédients de potions lorsque l’alchimie est accessible.

## Travail collectif

Une équipe efficace centralise ses ressources dans des coffres communs et distribue le matériel selon les rôles.

Par exemple :

* les premiers fers servent aux pioches, seaux et armures ;
* les diamants ne sont pas nécessairement dépensés immédiatement ;
* les livres du kit Enchanteur sont réservés aux meilleures pièces ;
* une réserve d’équipement est préparée pour les joueurs morts ;
* de la nourriture et des blocs sont stockés près du point de réapparition ;
* une réserve spécifique est constituée pour les assauts.

## Mort d’un joueur

Tant que le cœur de son équipe est vivant, un joueur mort peut normalement réapparaître dans sa base. Il perd néanmoins le contenu de son inventaire, qui peut être :

* récupéré par ses alliés ;
* volé par l’adversaire ;
* détruit par une explosion, la lave ou le temps.

Les morts ont donc un coût matériel important, même si elles n’éliminent pas immédiatement le joueur.

---

# 8. Déroulement d’une partie

Le Fallen Kingdoms progresse par phases temporelles. Le scoreboard indique le jour ou le temps restant avant la prochaine étape.

Les minutages exacts ont varié, mais la structure suivante représente fidèlement le fonctionnement général.

## Phase 1 — Lancement et prise de possession

Les équipes sont téléportées dans leurs bases respectives. Les kits sont distribués et les joueurs commencent immédiatement à se répartir les tâches.

Premières décisions :

* qui descend miner ;
* qui récolte le bois ;
* qui cherche la nourriture ;
* qui installe les coffres et les fours ;
* qui construit les premiers murs ;
* quels objets doivent être mutualisés.

Le PvP et les attaques de bases sont normalement interdits ou techniquement désactivés durant cette phase.

## Phase 2 — Développement du royaume

L’équipe transforme son emplacement initial en véritable forteresse.

Elle doit simultanément :

* acquérir de meilleures armures ;
* sécuriser de la nourriture ;
* enchanter son équipement ;
* construire ses défenses ;
* reconnaître le terrain ;
* localiser les autres royaumes ;
* constituer des réserves.

Une équipe trop concentrée sur la construction risque d’être sous-équipée. Une équipe qui mine exclusivement risque de laisser son cœur exposé.

## Phase 3 — Ouverture du PvP

À l’expiration du premier délai, les combats entre joueurs deviennent possibles dans les zones communes.

Les joueurs peuvent alors :

* tendre des embuscades ;
* tuer des mineurs ennemis ;
* intercepter des ressources ;
* contrôler les passages stratégiques ;
* observer les défenses adverses ;
* repousser les éclaireurs ;
* préparer les futurs itinéraires d’assaut.

Le PvP peut donc commencer avant que les cœurs ne soient directement attaquables.

## Phase 4 — Préparation du siège

À mesure que l’assaut approche, les équipes préparent :

* TNT ;
* briquets ;
* arcs et flèches ;
* potions ;
* pioches ;
* nourriture ;
* armures de rechange ;
* blocs éventuellement autorisés ;
* points de rassemblement.

Les éclaireurs cherchent les côtés les moins protégés des forteresses. Des alliances temporaires peuvent se former, même si elles restent fragiles : une équipe aidée pendant un assaut peut devenir la cible suivante.

## Phase 5 — Ouverture des assauts

Lorsque la protection des cœurs prend fin, les royaumes deviennent pleinement vulnérables.

L’attaque d’une base comporte généralement plusieurs étapes :

1. rejoindre le territoire ennemi ;
2. repousser ou contourner ses défenseurs ;
3. ouvrir une brèche ;
4. progresser jusqu’au cœur ;
5. empêcher les défenseurs de revenir ;
6. infliger suffisamment de dégâts au cristal ;
7. survivre à la contre-attaque.

La TNT tient une place importante dans cette guerre de siège. Elle permet de détruire les fortifications sans autoriser nécessairement les attaquants à casser librement tous les blocs adverses à la pioche.

## Phase 6 — Destruction d’un royaume

Lorsque le cœur atteint zéro :

* l’équipe correspondante est déclarée éliminée ;
* ses joueurs ne peuvent plus réapparaître pour défendre le royaume ;
* ils sont téléportés hors de la partie active ;
* ils passent en mode spectateur ou retournent au lobby ;
* leur couleur disparaît ou est barrée du scoreboard.

Selon la version, les survivants pouvaient être éliminés immédiatement par le serveur, ou disposer de quelques instants avant leur transfert.

La base et les ressources de l’équipe vaincue peuvent alors devenir un enjeu pour les royaumes restants.

## Phase 7 — Fin de partie

Les assauts se poursuivent jusqu’à ce qu’il ne reste plus qu’un cœur en vie.

La dernière équipe active remporte la partie. Le serveur annonce les vainqueurs, affiche éventuellement les statistiques, puis renvoie les joueurs au lobby ou relance une nouvelle carte.

---

# 9. Construction et restrictions

L’essence du jeu exige que la construction soit possible sans permettre des abus qui rendraient la partie interminable.

## Dans sa propre base

Les joueurs peuvent généralement :

* casser et poser des blocs ;
* construire une forteresse ;
* installer des coffres et des fours ;
* cultiver ;
* créer des mécanismes ;
* modifier le relief ;
* aménager des défenses.

## En dehors de sa base

Les restrictions historiques du Fallen Kingdoms interdisent normalement la pose libre de blocs hors de son territoire. Certaines exceptions peuvent exister :

* torches ;
* TNT ;
* redstone et éléments nécessaires à son activation ;
* eau ;
* jeunes pousses ;
* éventuellement échelles ou éléments propres à une carte.

La version Epicube appliquait automatiquement une partie de ces règles.

Cette limitation empêche :

* les tours de blocs permettant de franchir instantanément un mur ;
* les ponts improvisés partout ;
* le blocage des routes ;
* la création d’une seconde base hors territoire ;
* l’enfermement d’autres joueurs ;
* la dégradation massive de la carte.

## Dans une base ennemie

Les attaquants ne peuvent normalement pas démolir librement une forteresse à la pioche. Ils doivent utiliser les moyens de siège autorisés, notamment la TNT, ou exploiter les ouvertures laissées par les défenseurs. Un portillon intact ne constitue pas une telle ouverture : même laissé ouvert, il demeure infranchissable aux royaumes adverses jusqu'à la neutralisation de la base.

Cela donne une véritable utilité :

* aux murs ;
* aux portes ;
* aux explosions ;
* aux assauts coordonnés ;
* à la connaissance de l’architecture adverse.

## Obsidienne et protections abusives

L’obsidienne est traditionnellement interdite comme matériau défensif, car elle annulerait presque complètement l’intérêt de la TNT.

Sont également contraires à l’esprit du mode :

* enfermer totalement le cœur sans accès ;
* utiliser la bedrock comme défense artificielle ;
* exploiter un bug pour traverser un mur ;
* pénétrer dans une base avec une perle de l’End si cela contourne toutes les défenses ;
* utiliser un portail du Nether pour apparaître directement dans une forteresse ;
* creuser sous une zone protégée lorsqu’une règle ou le plugin l’interdit.

---

# 10. Combat et assauts

## PvP classique

Le combat reprend les mécaniques du Minecraft de l’époque d’Epicube, principalement autour de la version 1.7/1.8 :

* épées sans délai de recharge moderne ;
* arcs ;
* armures en fer ou diamant ;
* pommes dorées ;
* potions ;
* enchantements ;
* seaux d’eau et de lave lorsque permis ;
* dégâts de chute et dangers environnementaux.

## Importance de la mort

Une élimination temporaire retire un défenseur du combat pendant le temps nécessaire à sa réapparition et à son rééquipement. Quelques secondes peuvent suffire aux attaquants pour atteindre le cœur.

Le jeu récompense donc davantage la coordination que le simple nombre de victimes.

## Assaut coordonné

Une attaque efficace peut comporter :

* un joueur chargé de la TNT ;
* des combattants protégeant le poseur ;
* un archer maintenant les défenseurs à distance ;
* un éclaireur cherchant une autre entrée ;
* un joueur conservant du matériel de secours ;
* une diversion sur une autre façade.

## Défense active

Défendre ne consiste pas seulement à attendre devant le cristal. Une équipe peut :

* intercepter les ennemis avant leur arrivée ;
* combattre depuis les murailles ;
* effectuer une sortie ;
* désamorcer ou faire exploser prématurément la TNT ;
* réparer les dégâts lorsque les règles le permettent ;
* attaquer la base ennemie pendant que celle-ci est dégarnie.

---

# 11. Diplomatie et stratégie

Avec plusieurs royaumes, la diplomatie devient une mécanique émergente importante.

Les équipes peuvent :

* conclure une non-agression temporaire ;
* coordonner un assaut contre le royaume dominant ;
* échanger des informations ;
* faire croire à une attaque ;
* provoquer un combat entre deux adversaires ;
* rompre une alliance au moment opportun.

Ces alliances ne sont généralement pas garanties par le serveur. Elles reposent sur la parole des joueurs et peuvent être trahies.

Un royaume très puissant ou possédant beaucoup de joueurs attire naturellement l’attention des autres. À l’inverse, une équipe discrète peut conserver ses forces jusqu’à la fin pendant que les adversaires s’épuisent.

---

# 12. Interface et automatisations

L’adaptation Epicube se distinguait par son niveau d’automatisation.

Le serveur prenait vraisemblablement en charge :

* la constitution des équipes ;
* la coloration des noms ;
* la prévention du friendly fire ;
* la téléportation vers les bases ;
* la distribution des kits ;
* le compte à rebours ;
* l’affichage du jour et du temps ;
* la protection des zones ;
* l’activation progressive du PvP ;
* l’ouverture de la phase d’assaut ;
* les points de vie des cœurs ;
* l’élimination d’un royaume ;
* le passage en spectateur ;
* la détection de la dernière équipe ;
* le retour au lobby.

## Scoreboard

Il pouvait présenter :

* `-FK-` ou le nom du mode ;
* le numéro du jour ;
* l’heure ou le chronomètre ;
* la liste des équipes ;
* le nombre de joueurs par équipe ;
* l’état ou la vie des cœurs ;
* l’identifiant du serveur ;
* l’adresse d’Epicube.

## Messages et annonces

Des messages avertissaient vraisemblablement les joueurs lors :

* du démarrage ;
* du changement de phase ;
* de l’activation du PvP ;
* de la possibilité d’attaquer les bases ;
* des dégâts importants infligés à un cœur ;
* de la destruction d’un royaume ;
* de la victoire finale.

---

# 13. Fonctionnalités remarquables à retenir

La version Epicube peut être résumée par les fonctionnalités suivantes :

* jusqu’à cinq équipes colorées ;
* environ six joueurs maximum par équipe ;
* cartes dédiées et symétriques ;
* ressources et événements propres à certaines cartes ;
* lobby d’attente ;
* sélection d’équipe par interface ;
* quatre kits complémentaires ;
* scoreboard en temps réel ;
* progression découpée en jours ou phases ;
* protection initiale des joueurs et des royaumes ;
* ouverture différée du PvP ;
* ouverture différée des assauts ;
* zones de construction délimitées ;
* restrictions de pose et de destruction ;
* combat d’équipe ;
* construction libre dans son royaume ;
* minage et survie ;
* enchantement et potions ;
* guerre de siège à la TNT ;
* cœur représenté par un cristal de l’End ;
* santé personnalisée du cœur, autour de 500 PV dans les reproductions ;
* impossibilité de frapper son propre cœur ;
* réapparition tant que le cœur survit ;
* élimination automatique lors de sa destruction ;
* mode spectateur pour les équipes éliminées ;
* diplomatie émergente ;
* dernière équipe vivante déclarée gagnante.

---

# 14. Exemple de partie complète

Une équipe bleue de cinq joueurs commence sur Cactus.

Un Mineur descend immédiatement dans les galeries avec ses pioches. Le Fermier récupère le bois, fait pousser du blé et abat les animaux avec son épée enchantée. L’Enchanteur place son enclume et conserve ses livres jusqu’au retour des mineurs. L’Éclaireur cartographie les accès aux royaumes rouge et jaune tandis que le dernier joueur construit une première muraille.

Après quelques minutes, l’équipe possède des armures en fer, deux diamants, une réserve de nourriture et une défense rudimentaire. Les meilleurs enchantements sont appliqués aux deux combattants principaux.

Le PvP s’active. L’Éclaireur bleu repère un mineur rouge isolé, l’élimine et rapporte son fer. Pendant ce temps, les Jaunes observent la base bleue sans pouvoir encore attaquer le cœur.

Lorsque les assauts sont autorisés, les Rouges et les Jaunes se battent. Les Bleus profitent de la situation pour attaquer les Rouges par une façade peu défendue. La TNT ouvre le mur, mais les défenseurs réapparaissent et repoussent la première tentative.

Les Bleus reviennent avec davantage d’explosifs. Deux joueurs retiennent les défenseurs, tandis qu’un troisième atteint le cristal et réduit progressivement sa vie. Le cœur rouge est détruit : tous les Rouges sont éliminés et passent spectateurs.

Les Jaunes attaquent alors la base bleue pendant que l’escouade est encore loin. Les défenseurs restés sur place gagnent juste assez de temps pour permettre le retour de leurs alliés. Après un dernier siège et plusieurs morts, le cœur jaune tombe.

Si les autres royaumes ont déjà été éliminés, l’équipe bleue devient le dernier royaume vivant et remporte la partie.

---

# 15. Ce qui rendait le mode particulier

Le Fallen Kingdoms d’Epicube ne se résumait ni à un UHC, ni à un jeu de destruction de lit, ni à une simple capture d’objectif.

Son intérêt provenait du mélange de plusieurs dimensions :

* la progression d’une survie accélérée ;
* la spécialisation apportée par les kits ;
* la créativité de la construction ;
* la préparation économique ;
* le PvP en monde ouvert ;
* la défense d’une forteresse personnalisée ;
* la guerre de siège ;
* la diplomatie entre cinq équipes ;
* une condition de victoire permanente et très lisible.

Chaque partie produisait une histoire différente : royaume suréquipé mais mal défendu, forteresse imprenable manquant de ressources, alliance contre l’équipe dominante, attaque surprise ou cœur détruit à quelques secondes près.

## Fiabilité des informations

Les éléments les mieux attestés sont les cinq couleurs, la limite d’environ six joueurs, les cartes Cactus, Apocalypse et Yeti, les quatre kits, le cristal faisant office de cœur, l’élimination d’une équipe lors de sa destruction et le passage des perdants en spectateur.

Les valeurs exactes — durée de chaque phase, inventaires au point de durabilité près, vie exacte du cœur et exceptions de construction — ont probablement changé au cours de l’exploitation d’Epicube. La valeur de 500 PV et les inventaires détaillés des kits proviennent notamment d’une [reconstitution technique « style Epicube » publiée en 2016](https://skript-mc.fr/forum/topic/8182-un-skript-fallenkindoms-style-epicube/), et doivent donc être considérés comme une très bonne reconstitution plutôt que comme une documentation officielle encore vérifiable.

Sources complémentaires : [vidéo promotionnelle d’Epicube](https://www.youtube.com/watch?v=lYZv11VIid8), [partie sur la carte Apocalypse](https://www.youtube.com/watch?v=zhPhpN6Nh4A), [playlist historique sur Epicube](https://www.youtube.com/playlist?list=PLzHrXSFcjLGp4OiA-NKbECQmPdT1-nnsB), [règles communautaires du concept originel](https://www.jeuxvideo.com/forums/1-24777-2074535-1-0-1-0-principe-regles-du-fallen-kingdom.htm).
