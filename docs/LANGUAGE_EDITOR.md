# Éditeur de langues

L'éditeur de langues Tropicube est une application web locale destinée aux ressources MiniMessage et aux interfaces de Core, Lobby, SheepWars, Fallen Kingdoms et Velocity. Il découvre les langues ainsi que les manifestes `scoreboards.yml`, `tablists.yml` et `menus.yml`, utilise le français comme source et maintient leurs copies Docker.

## Démarrage

Java 25, Node.js 24, npm et le client Docker sont requis. Sous Windows, lancer `.\language-editor.ps1`. Sous Linux ou macOS, lancer `./language-editor.sh`. Le script construit l'application, la démarre dans un processus indépendant, ouvre le navigateur et rend ensuite le terminal. Fermer le terminal n'arrête donc pas l'éditeur.

Les commandes de cycle de vie sont identiques sur les deux plateformes :

```text
.\language-editor.ps1 start       # démarrage détaché (action par défaut)
.\language-editor.ps1 status      # état et PID
.\language-editor.ps1 stop        # arrêt du processus détaché
.\language-editor.ps1 foreground  # exécution attachée pour le diagnostic
```

Remplacer le nom du script par `./language-editor.sh` sous Linux ou macOS. `-NoBrowser` sous Windows ou `--no-browser` sous Linux et macOS empêche l'ouverture automatique du navigateur. Les PID et journaux d'exécution sont conservés localement sous `tools/language-editor/.runtime/` et ignorés par Git.

L'application écoute uniquement sur `http://127.0.0.1:8765`. `TROPICUBE_LANGUAGE_EDITOR_PORT` permet de remplacer ce port.

## Traduction

L'éditeur accepte tout endpoint compatible LibreTranslate. Le service local optionnel se démarre avec :

```bash
docker compose --env-file .env.example --profile language-editor up -d libretranslate
```

`LIBRETRANSLATE_URL` vaut `http://127.0.0.1:5000` par défaut. `LIBRETRANSLATE_API_KEY` permet d'utiliser une instance externe protégée et ne doit jamais être ajoutée au dépôt.

Utilisez le bouton de traduction du champ français pour demander des suggestions dans les langues sélectionnées. Relisez chaque suggestion puis choisissez **Utiliser** pour l’appliquer. Une saisie plus récente invalide la suggestion correspondante. Balises MiniMessage, placeholders, commandes, glossaire, termes protégés et symboles décoratifs sont conservés. Le brouillon reste disponible si LibreTranslate est indisponible.

L'onglet **Ne pas traduire** gère une liste globale de mots, phrases ou chaînes exactes. Une entrée est sensible à la casse, conserve sa ponctuation et reste identique dans les trois langues cibles. Les doublons et les entrées vides sont supprimés ; lorsque plusieurs entrées commencent au même endroit, la plus longue est retenue. Les ajouts, suppressions et modifications alimentent un brouillon. Le bouton principal **Enregistrer** l’écrit avec le reste du lot.

La validation reconnaît toutes les balises fournies par `StandardTags.defaults()` dans la version Adventure du projet, ainsi que les balises internes `<tc>` et `<sw>`. Dans la vue structurée, la touche Entrée insère directement un saut de ligne et l'éditeur l'enregistre sous la forme MiniMessage `<br>` (`<newline>` reste accepté comme alias long). Une ligne vide est donc conservée. Dans le mode YAML brut, écrire `<br>` sans espaces. Un lore composé de plusieurs lignes doit utiliser une seule clé et séparer ses lignes avec `<br>`. Lors de l'affichage d'un item, Core, Lobby et SheepWars convertissent aussi bien ces balises que les retours déjà enregistrés dans YAML en lignes de lore Minecraft distinctes ; les doubles retours restent des lignes vides et ne sont jamais envoyés au client comme des glyphes de contrôle.

La sérialisation conserve chaque chaîne YAML sur une seule ligne physique, quelle que soit sa longueur, afin de rester compatible avec la fusion de configuration des scripts de déploiement.

Dans les menus, chaque geste occupe sa propre ligne de lore et suit le format `▶ Clic gauche : ouvrir la fiche du jeu`. Traduis le geste et l’action dans chaque langue. Pour un bouton à plusieurs gestes, sépare les lignes avec `<br>`. Place les pictogrammes d’état, comme `✔` ou `⚠`, devant le libellé de l’état. Le sélecteur Jeux affiche aussi le clic droit pour les jeux disposant de files classées et Maj + clic gauche pour les parties publiques. La molette déclenche le même raccourci lorsque le client envoie ce geste en mode créatif.

Lors de la restauration d’un ancien catalogue Redis, Core remplace les libellés qui correspondent exactement aux anciennes valeurs embarquées et conserve les personnalisations.

Toutes les ressources utilisent des placeholders nommés canoniques comme `{player}`, `{balance}` ou `{countdown}`. Deux emplacements qui reçoivent la même information réutilisent le même nom ; les anciens noms dérivés des clés de traduction ont été regroupés, tandis que les informations différentes disposent de noms explicites comme `{instance_id}`, `{notification_id}` ou `{request_id}`. Le placeholder global `{instance_name}` renvoie le nom visible de l'instance Paper courante (`SERVER_NAME`) ou, pour un message Velocity destiné à un joueur, le nom du serveur auquel il est connecté. `{player_grade}` renvoie le préfixe MiniMessage du grade du joueur destinataire, sans son pseudo ; Core le lit depuis son cache local et Velocity depuis le cache Redis alimenté à la connexion et lors d'un changement de grade. L'adaptateur interne des anciens appels Java ignore ces placeholders globaux lorsqu'il associe les arguments restants dans leur ordre déclaré, sans réintroduire de placeholder positionnel dans les fichiers de langue. Une valeur texte est échappée avant son insertion MiniMessage ; seul un composant explicitement riche conserve son style.

## Édition et sécurité

- la vue structurée permet de chercher par clé ou dans le texte des quatre langues, puis de créer, renommer et supprimer une clé ;
- le mode YAML français convient aux changements groupés ;
- les aperçus couvrent chat, titres, actionbar, inventaires, lores, scoreboard et tablist ;
- la validation contrôle YAML, parité des clés, placeholders et balises autorisées ;
- une écriture est refusée si l'un des fichiers effectivement modifiés dans le brouillon a changé depuis son ouverture ; les manifestes non modifiés ne participent pas au contrôle de conflit ;
- les quatre sources et leurs miroirs Docker sont remplacés ensemble, avec rollback sur erreur ;
- **Recharger en jeu** distribue la révision sauvegardée aux cibles actives et demande un rechargement par instance. Après un échec partiel, la même action permet de réessayer sur les cibles concernées.
- le bouton `Appliquer` reste désactivé pendant l'opération afin d'éviter deux écritures concurrentes ; un conflit ou une erreur conserve le brouillon et s'affiche dans la barre d'état ;
- la barre d'état distingue les fichiers enregistrés d'un rechargement live complet, partiel ou impossible. Une erreur live n'annule pas les sources déjà enregistrées.
- l'onglet Scoreboards regroupe les variantes d'un même scoreboard, permet d'éditer son titre et chacune de ses lignes dans les quatre langues, affiche leur rendu MiniMessage avec les valeurs d'exemple des placeholders, puis permet d'ajouter, retirer ou réordonner ses quinze lignes Minecraft ;
- l'onglet Tablists regroupe Lobby et SheepWars par variante d'état, édite en-tête et pied dans les quatre langues et prévisualise l'ensemble autour de joueurs d'exemple ;
- l'onglet Menus affiche la grille de l'inventaire, les boutons requis, les zones dynamiques et les propriétés localisées des items ;
- l'onglet Placeholders inventorie automatiquement tous les placeholders nommés canoniques de Core et Velocity, décrit précisément l'information métier fournie par chacun, permet de les rechercher et affiche chaque module et clé de traduction qui les utilise ;
- l'onglet Ne pas traduire ajoute, modifie et retire les chaînes globales que LibreTranslate ne doit jamais recevoir ;
- pendant l'édition structurée d'un texte, le sélecteur compact en bas à droite recherche les mêmes placeholders, affiche leur description et insère le jeton choisi à la position du curseur ;
- les brouillons de manifestes disposent d'un historique annuler/rétablir, du glisser-déposer et d'un récapitulatif avant application.

La synchronisation live utilise exclusivement le client Docker local, des conteneurs Tropicube actifs et leur RCON interne. Elle ne publie aucun port supplémentaire et ne lit aucun mot de passe. `TROPICUBE_DOCKER_COMMAND` permet de remplacer le nom de l'exécutable `docker`. Une première livraison de cette version reste nécessaire pour installer le moteur. Les applications suivantes ne nécessitent plus de rebuild : Core publie une génération complète et hashée dans Redis, et toute nouvelle instance la restaure avant d'initialiser ses langues et interfaces.

L'aperçu des items cherche le client Minecraft 26.3 local. `TROPICUBE_MINECRAFT_CLIENT_JAR` permet d'indiquer explicitement son JAR ; les textures lues sont conservées uniquement en mémoire par l'éditeur.

Le catalogue versionné `tools/language-editor/catalog.yml` contient la liste `protectedTerms`, le glossaire, les corrections de contexte et les exemples de placeholders. Les traductions automatiques restent des propositions : relire au minimum l'anglais et vérifier en jeu les interfaces sensibles à la largeur du texte.

## Validation

```bash
npm --prefix tools/language-editor/frontend ci
npm --prefix tools/language-editor/frontend test
npm --prefix tools/language-editor/frontend run build
./mvnw -f tools/language-editor/backend/pom.xml verify
```

## Sauvegardes concurrentes

**Enregistrer** valide puis sauvegarde les brouillons ouverts ensemble, y compris les copies Docker, les manifestes d’interface et le catalogue. Le changement de module conserve ses brouillons. Une modification concurrente renvoie HTTP 409 en indiquant les ressources en conflit. Conservez votre brouillon et réconciliez ces fichiers avant de sauvegarder à nouveau. Le rechargement en jeu utilise une action distincte liée à la révision sauvegardée.
