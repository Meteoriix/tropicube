# Développement et contribution

Ce guide décrit le cycle de développement recommandé pour Tropicube, depuis la préparation du poste jusqu'à la validation d'une modification.

## Prérequis

- Git 2.40 ou plus récent ;
- JDK 25, avec `JAVA_HOME` correctement défini ;
- Docker Engine et Docker Compose v2 pour les validations d'infrastructure ;
- Node.js 24 pour reconstruire le site documentaire ;
- un IDE compatible EditorConfig, IntelliJ IDEA étant recommandé pour les modules Java.

Maven n'a pas besoin d'être installé globalement : `mvnw.cmd` et `mvnw` téléchargent la version 3.10.2 contrôlée par le projet.

## Organisation Git

Le dépôt local utilise `main` comme branche principale. Une modification isolée devrait être développée dans une branche courte :

```bash
git switch -c feature/description-courte
```

Avant chaque commit, vérifier `git status` afin d'exclure les secrets, les répertoires `target/` et les JAR copiés vers Docker. Le fichier `.env` ne doit jamais être versionné ; seul `.env.example` sert de modèle.

Les commits doivent rester atomiques et suivre la convention détaillée dans [Git, CI et versionnement](GIT_CI.md), par exemple `fix(lobby): synchronise le scoreboard après un changement de langue`. Une pull request doit préciser les tests automatisés et les scénarios validés en jeu.

## Compiler et tester

Sous Windows :

```powershell
.\mvnw.cmd clean verify
```

Sous Linux ou macOS :

```bash
bash ./mvnw clean verify
```

La commande compile tous les modules, applique les règles Maven Enforcer, exécute JUnit et génère un rapport JaCoCo dans le répertoire `target/site/jacoco/` de chaque module testé. Pour itérer sur un module tout en construisant ses dépendances :

```bash
bash ./mvnw -pl tropicube-sheepwars -am test
```

Les fichiers `tropicube-core/src/main/resources/languages/*.yml` et
`tropicube-velocity/src/main/resources/languages/*.yml` sont les sources de vérité des traductions.
Maven ne modifie pas les copies Docker. L’éditeur les synchronise à la sauvegarde. Après une édition manuelle, utiliser le contrôle explicite des ressources décrit ci-dessous.

L'[éditeur de langues](LANGUAGE_EDITOR.md) fournit une vue structurée, un mode YAML brut, des aperçus MiniMessage et un workflow LibreTranslate. Il se lance avec `language-editor.ps1` ou `language-editor.sh` ; ses tests frontend et backend font partie de la CI.

Les tests existants couvrent notamment les modèles Docker/Redis, la conversion des durées, la validité des ressources YAML et les invariants du catalogue SheepWars. Toute correction de bug devrait ajouter un test de non-régression lorsque le comportement peut être isolé de Paper ou Velocity.

Les interactions nécessitant un serveur réel — inventaires Bukkit, événements réseau, démarrage d'instances et routage Velocity — restent à valider sur une pile Docker de développement. Si leur volume augmente, l'étape suivante recommandée est de créer des tests d'intégration avec des adaptateurs Paper/Velocity plutôt que de simuler toute l'API serveur.

Tout nouveau texte joueur ou log technique doit respecter la [charte des messages Tropicube](MESSAGING_STYLE.md). Les textes sont écrits en MiniMessage ; les logs sont convertis en ANSI uniquement lorsque la console le permet.

## Contrôles d'infrastructure

Créer au préalable un `.env` local à partir du modèle. Les contrôles sans déploiement complet sont :

```bash
docker compose --env-file .env.example config --quiet
node docs-site/build.mjs
node docs-site/validate.mjs
bash -n deploy.sh
```

Sous PowerShell, la validation complète non destructive du déploiement est disponible avec :

```powershell
.\deploy.ps1 -OnlyImages -ValidateOnly
```

Le script Bash propose l'équivalent :

```bash
./deploy.sh --only-images --validate-only
```

## Intégration continue

Le workflow `.github/workflows/ci.yml` s'exécute sur chaque pull request et chaque push vers `main`. Il contrôle :

- le wrapper Maven et le build `verify` sous Java 25 ;
- tous les tests JUnit et la génération des rapports JaCoCo ;
- la reconstruction déterministe du site HTML, ses liens et la présence de toutes les pages générées dans Git ;
- la résolution de `docker-compose.yml` avec `.env.example` ;
- la syntaxe de `deploy.sh` et de `deploy.ps1`.

Une pull request ne devrait pas être fusionnée tant que ce workflow échoue. Après publication du dépôt sur GitHub, activer une règle de protection de `main` exigeant le contrôle `Build, tests and static validation` et au moins une revue si plusieurs personnes contribuent.

## Mise à jour des dépendances

Dependabot vérifie chaque semaine les dépendances Maven et chaque mois les actions GitHub. Ses pull requests doivent être validées par la CI puis, pour Paper et Velocity, par un démarrage réel du proxy, du lobby et d'une partie SheepWars.

Une vérification manuelle complète reste possible avec :

```bash
bash ./mvnw org.codehaus.mojo:versions-maven-plugin:2.19.1:display-dependency-updates
```

Ne pas appliquer aveuglément une nouvelle version majeure : vérifier les notes de migration, les changements d'API et la compatibilité avec Minecraft 26.3. Paper 26.3 reste épinglé sur un build qualifié tant que sa branche est en canal alpha.

## Documentation et qualité

Les fichiers Markdown sont la source de vérité. Après leur modification, exécuter le générateur puis versionner les pages HTML mises à jour :

```bash
node docs-site/build.mjs
node docs-site/validate.mjs
```

`.editorconfig` harmonise l'UTF-8, l'indentation et les fins de ligne. `.gitattributes` force les scripts Bash et fichiers de configuration en LF, et les scripts Windows en CRLF. Les commentaires Java doivent expliquer une contrainte métier ou une décision non évidente, sans paraphraser le code.

Tout changement fonctionnel, de configuration ou d'exploitation doit mettre à jour la page documentaire concernée et [l'historique des changements](CHANGELOG.md). Les changements internes doivent au minimum être expliqués dans le corps du commit ; s'ils modifient une convention ou l'architecture, ils doivent également être documentés.

## Avant une pull request

1. Vérifier qu'aucun secret ni artefact compilé n'apparaît dans `git status`.
2. Lancer `clean verify` sur l'ensemble du réacteur Maven.
3. Reconstruire et valider le site si la documentation a changé.
4. Valider Docker Compose et les scripts touchés.
5. Tester en jeu tout flux dépendant de Paper, Velocity, Redis ou Docker.
6. Décrire précisément les vérifications dans la pull request.

## Tests SQL des clans

Le lanceur `python -B tools/ops/integration_tests.py` exécute les quatre scénarios de `ClanSqlTest` en CI Linux et en local. Il crée un schéma `clan_test` dans le MySQL jetable et donne accès au compte de test. Un réacteur Maven lancé seul ignore ces scénarios SQL si `TROPICUBE_CLAN_TEST_URL` est absent.

Les assertions couvrent invitations expirées, acceptations simultanées face à la capacité, permissions et transfert, écrans périmés après changement de clan, départ du dernier membre et contribution hebdomadaire affichée après changement de semaine. Les tests purs couvrent également les identités de clan, le délai de saisie, les droits graphiques, la pagination et la consommation atomique d'une saisie.

## Audit des références de langues

`PluginLanguageReferencesTest` analyse les sources Java de tous les modules Maven et les références des ressources, puis exige leur présence dans les quatre catalogues du fournisseur concerné (Core ou Velocity), sans secours de langue. Il contrôle aussi les arguments des appels de traduction directs et les familles dynamiques connues, notamment les énumérations, missions et entrées VIP configurées. Toute nouvelle famille de clés calculées doit compléter son registre explicite.

`YamlResourcesTest` complète cet audit avec la parité des arborescences, des placeholders et des styles MiniMessage, les doublons YAML et la synchronisation des copies Docker. Ces contrôles statiques ne remplacent pas la relecture linguistique ni les essais en jeu des textes calculés et des changements de langue.

`ConfigUpdater` préserve les valeurs et commentaires existants lorsqu'il ajoute les clés d'une ressource embarquée. Si une ancienne configuration représente une section vide par `{}`, il développe cette écriture avant d'y insérer de nouvelles sous-clés afin de conserver un YAML valide. Les changements coordonnés de géométrie d'un menu (`rows`, cadre, boutons et régions dynamiques) utilisent une migration propre au module, car conserver seulement une partie de l'ancien agencement peut produire un manifeste valide mais inutilisable. Toute évolution de structure doit être couverte par un test partant de la forme réellement déployée avant la migration.

`RuntimeUiBundleTest` restaure une ancienne génération sur des catalogues déjà à jour et vérifie toutes les clés des quatre langues, la préservation des personnalisations, les appels répétés et le nettoyage des fichiers temporaires. Pour diagnostiquer un serveur actif, comparer également ses fichiers de langue aux ressources embarquées : une validation du dépôt seule ne prouve pas que la génération Redis restaurée est complète. Vérifier en jeu Social (amis, groupes, clans), les autres inventaires, le HUD et leur rafraîchissement après `/lang` sans reconnexion.

## Contrôles avant ouverture

Exécuter `python -m unittest discover -s tools/ops -p test_ops.py -v` pour les erreurs d'exploitation et `python tools/ops/integration_tests.py` avec Docker disponible pour les migrations/verrous/Redis réels. Les identifiants `integration-only` appartiennent exclusivement à cette pile jetable, jamais à la production. Les sources SQL historiques sont regroupées dans DatabaseSchema pour que le démarrage et les tests utilisent les mêmes tables de base.

L'objectif de charge initial est 50 joueurs sur un hôte Linux. Conserver les rapports Spark et diagnostics dans un stockage privé ; relever le p95 des ticks et les ressources après vingt cycles. Ne pas optimiser des requêtes ou des fréquences de rafraîchissement sans comparer un scénario identique avant/après.

## Validation des parcours joueur

Tests automatiques : navigation des types de partie (gauche, droit, Maj, molette et gestes ignorés), seuils d'XP restante, accès au catalogue, prochains déblocages triés, catalogue YAML invalide, unicité et immutabilité. Les suites de langues auditent les références de tous les plugins et la parité FR/EN/DE/ES, y compris les copies Docker.

Scénarios serveur Java/Bedrock à valider : hotbar Jeux/Social verte et localisée ; Profil avec tête Java/icône Bedrock ; sélecteur de jeux entièrement gris et indication d’ouverture de la fiche du jeu au clic principal ; Paramètres affiché normalement, en erreur après expiration Redis/MySQL et récupérable par Réessayer ; fermeture pendant chargement sans réouverture tardive ; retour après action ; Guide sans ouverture automatique ; raccourcis Java préservés ; `/lang` sans reconnexion ; Profil dans l'attente SheepWars sans entrées Lobby. Le serveur client réel reste nécessaire pour valider visuellement ces parcours.

### Validation du vestiaire

JUnit couvre le partitionnement des filtres, l'immuabilité des instantanés, l'accès suspendu sans perte de sélection, les sessions fermées/occupées, l'expiration des aperçus et les limites de rendu/destinataires. CosmeticIntegrationTest utilise uniquement une base jetable `tropicube_integration` en boucle locale : migration idempotente avec un compte préexistant, sélections persistantes après reconnexion, catégories indépendantes, répétition du déséquipement, revalidation VIP et suppression en cascade.

Le coût du rendu est instrumenté par `CosmeticEffects.metrics()` sur Paper : nombre de passages, nanosecondes cumulées, maximum et émissions par destinataire. Sur une pile de test avec clients, relever les différences sur 60 secondes, sans puis avec traînées (immobiles, mouvement dispersé, groupe dense, joueurs masqués, effets désactivés), et les timings Paper/TPS. Moyenne = delta totalNanos / delta calls. Les tests de logique ne constituent pas une mesure du coût réseau/client ni des performances Paper sous charge.

### Validation des achats et audit des inventaires (2026-09-10)

L'intégration MySQL vérifie huit achats concurrents du même objet (un succès, sept réponses déjà acquis, un seul débit/journal), deux achats concurrents dépassant ensemble le solde, le solde insuffisant au centime près, un prix confirmé obsolète, l'absence d'équipement implicite et un échec injecté lors de l'écriture du journal. Ce dernier annule le débit et l'acquisition et autorise une nouvelle tentative. Une nouvelle connexion retrouve acquisitions et sélections ; la suppression joueur les retire en cascade. Les tests sont exécutés via `python tools/ops/integration_tests.py`, qui ne cible que son projet Docker jetable.

La revue statique couvre les constructeurs d'inventaires Core, Lobby, SheepWars et les sélecteurs de salle d'attente Fallen Kingdoms. L'audit automatique des clés et placeholders couvre les quatre langues de tous les plugins. Les tests de rendu typé vérifient aussi qu'un libellé localisé ne devient pas une chaîne de balises visibles et que les objets gratuits se rendent sans argument positionnel superflu.

| Inventaires examinés | Résultat de la revue statique |
|---|---|
| Core Profil, détails, missions, notifications | Cadre partagé et libellés localisés ; chargements annulables, compteurs rechargés, icônes Bedrock corrigées, retour notifications réaligné à gauche. |
| Lobby Jeux, modes, Classé, serveurs publics, parties personnalisées | Cadre principal gris ; clic gauche Quick Play explicite ; raccourcis Classé/public conservés ; navigation publique réalignée ; disponibilité issue des caches existants, chargement Classé protégé. |
| Lobby Social, demandes d'amis, invitations, clans | Utilisent les primitives partagées et les langues ; aucune règle sociale modifiée. Les gestes spécialisés préexistants restent à vérifier sur les clients. |
| Lobby Paramètres, Langues, Boutique/Grades | Paramètres échoue vers Réessayer après cinq secondes sans Redis ou MySQL ; chargement Boutique protégé, actualisation des parcours après langue ; fermeture Langues réalignée ; grades conservés. |
| Lobby Guide, Progression, Vestiaire, fiche, confirmation | Toutes les actions nouvelles au clic gauche, retours/fermeture explicites, instantanés relus, aperçus distincts des mutations ; filtre vide et panne de chargement affichés. |
| SheepWars classes/kits, maîtrise, équipes, vote/choix carte, paramètres, whitelist/enclume | Primitives partagées présentes. Écarts historiques : certains menus utilisent seulement le fond neutre et les retours des paramètres occupent 49/26/22/53 selon la page. Aucun changement de ces menus ni des règles de jeu dans cette livraison. |

Les actions historiques de renouvellement individuel des missions et de suppression individuelle des notifications conservent aussi leurs raccourcis au clic droit ; les nouveaux parcours de jeu et de personnalisation ne les nécessitent pas. Cette revue statique n'est pas une validation visuelle Java/Bedrock de tous les inventaires.

**Validation manuelle restante :** parcourir tous les nouveaux écrans au clic gauche sur Java et Bedrock, acheter/confirmer puis se reconnecter, observer les aperçus depuis un second client (ils doivent rester privés), désactiver les effets, masquer des joueurs, perdre/récupérer l'accès VIP, changer de lobby, utiliser `/lang` sur fiche/confirmation et arrêter Lobby pendant une lecture/aperçu. Vérifier les réclamations de missions, notifications, grades et Profil dans l'attente SheepWars. Les durées du renderer sont instrumentées, mais aucune mesure Paper sous charge avec clients n'a été réalisée dans cet environnement ; ne pas interpréter les temps JUnit/MySQL comme des performances des traînées.

Les rapports Surefire sous `target/surefire-reports/` donnent les résultats et le nombre de cas ignorés du lot courant. `deploy.ps1 -OnlyImages -ValidateOnly` contrôle les artefacts et synchronise leur contexte de build sans construire ni redémarrer les conteneurs.

## Ressources Docker et cartes

Le build Maven écrit dans les répertoires `target/`. Après une modification d'une ressource embarquée, utiliser `node tools/ops/check-repository-resources.mjs --sync tropicube-core:languages/fr.yml` pour actualiser explicitement les copies Docker et relire le diff. Sans paramètre, la commande vérifie la parité et les pointeurs Git LFS. Les configurations principales de Velocity, du Lobby et de SheepWars ont des surcharges Docker déclarées dans ce script. Éditer ces surcharges en tenant compte de l'environnement de déploiement.


## Choisir les contrôles

- Texte : valider dans l’éditeur, contrôler les diagnostics communs et la parité Docker. Rejouer le parcours en jeu si le rendu ou un écran actif change.
- Code : lancer les tests ciblés avec le Wrapper et les dépendances du module, puis le réacteur pour les contrats partagés ou les changements transversaux.
- Exploitation et dépendances : valider les scripts natifs, Compose, MySQL et Redis jetables et le lot isolé. Vérifier la restauration pour tout changement des données ou images de stockage.

## Ajouter une fonctionnalité depuis un game design

Le fichier de game design `.md` fourni par l'utilisateur est la source fonctionnelle principale. Lire ce fichier intégralement avant de coder, puis confronter chaque règle au code des mini-jeux déjà présents afin de réutiliser les conventions éprouvées sans copier leurs responsabilités métier propres.

Transformer le game design en éléments vérifiables :

- boucle de jeu et conditions de victoire/défaite ;
- états et transitions ;
- équipes, rôles, classes, kits, objets et capacités ;
- règles de combat, temporisations et équilibrage configurable ;
- cartes, spawns, limites du monde et restauration ;
- interface joueur, commandes, permissions, messages et sons ;
- données persistantes, statistiques, reconnexion et abandon ;
- interactions avec lobby, Velocity, Redis, Docker et Core ;
- critères d'acceptation, tests automatiques et scénarios en jeu.

Produire avant l'implémentation un tableau comparatif des éléments réutilisables, à généraliser, propres aux jeux existants et nouveaux. Signaler les ambiguïtés qui changeraient fortement le résultat. Pour les détails réversibles, choisir une valeur par défaut configurable et documenter l'hypothèse.

Séparer le domaine du framework : modèles et règles métier Java purs, services applicatifs, puis adaptateurs Paper/Velocity/Redis. Modéliser le cycle de partie avec une machine à états explicite, rendre les transitions idempotentes et empêcher qu'un événement tardif agisse sur une partie terminée. Les listeners et tâches ne doivent plus pouvoir agir après la fin ou l'arrêt.

## Créer un nouveau mini-jeu

Pour un mini-jeu autonome :

1. lire le fichier game design `.md` fourni, analyser SheepWars et tout autre mini-jeu existant, puis produire le tableau réutilisable/généralisable/existant/nouveau ;
2. résoudre ou signaler les ambiguïtés importantes avant de figer l'architecture ;
3. créer un module Maven `tropicube-<nom>` et l'ajouter au POM parent ;
4. réutiliser Core et Docker API sans dupliquer leurs responsabilités et sans dépendre du métier de SheepWars ou d'un autre jeu ;
5. créer le descripteur Paper, la configuration validée, les fichiers de langue séparés et les ressources nécessaires ;
6. modéliser le cycle par une machine à états explicite et placer règles/catalogues dans des classes testables indépendantes de Bukkit ;
7. rendre configurables durées, équipes, kits, règles et équilibrage, sans valeurs métier dispersées dans le code ;
8. ajouter commandes, permissions et textes localisés harmonisés ;
9. gérer démarrage, compte à rebours, partie, fin, reconnexion, arrêt, désactivation des listeners et annulation de toutes les tâches ;
10. ajouter template Docker, configuration, monde ou mécanisme de chargement de carte ;
11. intégrer la création/routage Velocity, Redis, Compose et les deux scripts de déploiement ;
12. ajouter les tests unitaires à chaque logique pure et les scénarios d'intégration nécessaires ;
13. après chaque étape cohérente, exécuter les tests et le build Maven concernés sans introduire de stub masquant une erreur ;
14. créer une page complète de game design dans `docs/`, l'ajouter à `docs-site/build.mjs`, puis documenter commandes, configuration, architecture et déploiement ;
15. relire le diff, signaler risques et éléments non testés, vérifier Windows/Linux, reconstruire le site, exécuter le réacteur complet et committer par étapes cohérentes.

Le module ne doit pas supposer une seule instance, conserver un état global entre deux parties ou faire confiance à un événement Redis sans valider l'identifiant et le propriétaire de l'instance.

## Tester seul un mini-jeu

Sur le réseau principal, activer `TROPICUBE_SOLO_TESTS=true` dans le `.env` de Compose et appliquer le lot en suivant la [procédure de déploiement](DEPLOYMENT.md). Depuis ton lobby habituel, connecte-toi avec ton compte administrateur et lance les commandes ci-dessous. Le réseau utilise ses images actives. Une nouvelle version de ton mini-jeu doit donc être livrée avant de pouvoir l’essayer sur ce réseau.

### Variante avec pile locale

Construire un lot local avec `pwsh -File deploy.ps1 -SkipRestart` sous Windows ou `./deploy.sh --skip-restart` sous Linux. Démarrer ensuite le lobby de test. Le lanceur réutilise la pile en cours ou choisit le dernier lot complet. On peut préciser le tag UTC en argument.

```powershell
python -B tools/ops/playtest.py start
```

Connecter Minecraft Java à l’adresse affichée. Après la première connexion, attribuer le niveau administrateur au profil créé dans la base de test.

```powershell
python -B tools/ops/playtest.py grant TonPseudo
```

### Commandes en jeu

- Depuis le lobby, lancer `/tropi test sheepwars`. Dans le menu hôte, choisir la carte et le kit puis démarrer. Une cible immobile apparaît au point de départ adverse. La cible permet de tester les dégâts applicables aux entités. Les interactions exclusivement entre joueurs requièrent plusieurs clients.
- Lancer `/tropi test stop` pour revenir au lobby et nettoyer l’instance. Lancer ensuite `/tropi test fallenkingdoms`. Choisir carte, kit et royaume puis lancer `/fkadmin start`. `/fkadmin next` avance du stade courant au suivant, jusqu’à la fin après la mort subite.
- Relancer la commande du même jeu pour rejoindre sa session en cours. Après deux minutes sans joueur, Velocity commence le nettoyage. `playtest.py logs` affiche les journaux. `playtest.py stop` arrête la pile et supprime ses volumes, y compris les profils de test.

La pile interactive publie le port Java sur `127.0.0.1`. Les vérifications Bedrock, les files et les combats entre joueurs se font sur la pile habituelle de qualification.

### Ce que vérifie le smoke test

Après la construction d’un lot, `python -B tools/ops/smoke_test.py <tag-UTC>` démarre une pile Docker temporaire. Le script attend que Velocity réponde et que le lobby et les deux mini-jeux signalent leur disponibilité. Il vérifie le rechargement des langues, simule un retour de partie en attente puis prêt, et contrôle le nettoyage des conteneurs et volumes. Le manifeste ne passe à l’état réussi qu’après la suppression du projet temporaire. Les journaux du test restent sous `.runtime/smoke`. La jouabilité, les menus et le parcours solo se vérifient avec de vrais clients.

## Vérification Java et Bedrock sur la pile interactive

Lancer `python -B tools/ops/playtest.py start --bedrock-port`, puis se connecter aux adresses affichées avec les deux clients. Pour tester les commandes administrateur, transmettre à `grant` le pseudo exact vu en jeu, préfixe Floodgate compris. Vérifier la fiche Jeu au clic principal, le changement de langue dans un écran ouvert, un transfert, puis le retour au lobby. Rejouer un refus temporaire de `/rejoin` pendant la grâce et vérifier que le second essai reste possible.
