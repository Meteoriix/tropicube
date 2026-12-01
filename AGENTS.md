# Instructions durables pour les agents Tropicube

Ce fichier s’applique à tout le dépôt. Les procédures détaillées sont dans [Développement](docs/DEVELOPMENT.md), [Git et CI](docs/GIT_CI.md), [Déploiement](docs/DEPLOYMENT.md) et [Éditeur de langues](docs/LANGUAGE_EDITOR.md).

## Architecture et compatibilité

- Minecraft 26.3 et Java 25 sont les cibles. Le Wrapper fixe Maven. Conserver les versions Paper et Velocity explicitement épinglées avec leurs mappings et leurs dépôts. Qualifier ensemble les API et les binaires du lot avant une migration. Ne jamais ajouter paper-mojangapi.
- Docker API fournit les modèles et les clients Docker/Redis. Language API fournit le rendu et les contrats de langue. Velocity gère les instances et le routage. Core gère les données et services réseau. Lobby, SheepWars et Fallen Kingdoms gardent leurs propres interfaces et règles métier. Le réacteur inclut également le backend de l’éditeur de langues. Le frontend de l’éditeur et les outils d’exploitation se trouvent sous tools/.
- Réutiliser une abstraction selon sa responsabilité. Une nouvelle fonctionnalité ne dépend pas du métier d’un autre jeu. Généraliser dans Core ou les API partagées lorsqu’au moins deux consommateurs ont le même besoin.
- Éviter les accès réseau, SQL, Redis, Docker et disque bloquants sur les threads serveur. Faire les mutations Paper sur le scheduler serveur. Borner les files et les délais, fermer les tâches et les ressources au shutdown et ignorer les résultats tardifs. Modéliser les transitions de partie et les rendre idempotentes.
- Valider les configurations au chargement, conserver les valeurs déployées et documenter les défauts. Décrire les clés Redis, leur TTL, leur atomicité et leurs consommateurs. Ajouter les migrations SQL dans l’ordre, avec les index et la compatibilité des données. Préserver les migrations déjà en service.
- Garder les ports Paper privés et le secret de forwarding dans l’environnement. Ne versionner aucun secret, export SQL, JAR tiers ou fichier joueur. Garder les régions Minecraft sous Git LFS.

## Modifications et validation

- Lire le statut Git, le POM, les configurations et la documentation concernés. Examiner les consommateurs avant de modifier un contrat. Préserver les modifications utilisateur. Éviter les refactorings annexes.
- Isoler la logique métier des adaptateurs et privilégier les tests JUnit sur des entrées et sorties. Ajouter une régression pour une correction isolable. Couvrir les erreurs, reprises, appels répétés et annulations lorsque le changement les affecte.
- Choisir les contrôles selon la modification. Les textes passent par la validation commune et la vérification des copies Docker. Un changement de logique lance les tests ciblés. Un contrat partagé, une dépendance ou un changement transversal lance le réacteur complet. Les modifications d’exploitation vérifient les scripts et une pile Docker isolée. Signaler les scénarios Java ou Bedrock qui nécessitent un client.
- Documenter les API publiques et les comportements non évidents. Utiliser une indentation de quatre espaces en Java, UTF-8 et .editorconfig. Expliquer les invariants dans les commentaires plutôt que de paraphraser le code.
- Mettre à jour la documentation et le changelog pour chaque changement fonctionnel ou d’exploitation. Actualiser les pages de commandes, configuration, architecture ou déploiement selon les contrats touchés. Régénérer et valider docs-site/ avec les sources françaises et anglaises concernées.

## Langues et interfaces

- Employer Adventure Components, MiniMessage, ItemBuilder et NetworkMenuStyle. Garder le fond gris neutre, les actions principales au centre, le retour à gauche et la fermeture à droite en dernière ligne. Préserver les emplacements du Lobby 0 Jeux, 2 Social, 4 Profil et 8 Boutique.
- Donner aux joueurs des libellés, des états et des gestes explicites dans les quatre langues. Localiser les titres, le lore et les états d’erreur. Employer la tête réelle du joueur lorsqu’elle est disponible. Ne pas exposer les identifiants techniques.
- Conserver les clés dans les catalogues embarqués Core et Velocity et synchroniser leurs copies Docker par l’éditeur ou le contrôle explicite du dépôt. Garder le type et les occurrences des placeholders dans les quatre langues, ainsi que l’ordre des premiers arguments lorsque l’appel est positionnel. Suivre la palette du contexte. Les textes et les manifestes doivent passer la même validation dans l’éditeur et la CI.
- Examiner les écrans touchés, y compris les clics gauche, droit et molette, la navigation et les états vides, chargés ou indisponibles. Pour un composant commun, vérifier tous ses consommateurs. Tester le rafraîchissement après /lang sans reconnexion quand une interface est mise en cache.

## Mini-jeux et Git

- Avant d’implémenter un game design, lire sa source complète et analyser les jeux existants. Présenter le tableau « réutilisable tel quel / à généraliser / propre aux jeux existants / nouveau ». Résoudre les ambiguïtés structurantes et appliquer la procédure de [création d’un mini-jeu](docs/DEVELOPMENT.md#creer-un-nouveau-mini-jeu).
- Une fois les tests de la modification réussis, faire un commit distinct par changement cohérent, sauf demande contraire, identité Git absente ou présence de changements impossibles à séparer. Respecter les conventions de Git et CI. Inspecter le diff indexé et les secrets, puis contrôler Git LFS si des cartes changent. Préserver l’historique publié. Un push ou un tag exige une autorisation explicite.
