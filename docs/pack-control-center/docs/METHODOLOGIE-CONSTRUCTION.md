# Méthodologie de construction découplée par étapes

## 1. Objectif

Construire le Control Center comme un produit indépendant, livrable progressivement, sans réécriture du socle AUTHORITY PRO et sans couplage prématuré aux détails internes du Runtime.

La méthode est **documentation-first, contracts-first, security-first, incremental delivery**.

## 2. Règles de travail

1. Analyser avant de concevoir.
2. Documenter avant de coder.
3. Valider les frontières avant les intégrations.
4. Construire des tranches verticales petites et complètes.
5. Ne jamais présumer qu'une fonction documentée est implémentée.
6. Ne jamais modifier le socle existant sans demande explicite.
7. Ne pas ajouter une technologie sans besoin et ADR.
8. Ne pas créer un microservice uniquement parce qu'un domaine a un nom distinct.
9. Chaque étape possède un livrable, des tests et un critère de sortie.
10. Une étape non validée bloque les dépendances qui en découlent.

## 3. Étape 0 — Audit et cartographie (aucun code produit)

### Travaux
- Auditer le dépôt AUTHORITY PRO actuel.
- Lire les documents d'architecture et d'état.
- Identifier les applications, modules, contrats, API, événements et mécanismes d'identité.
- Vérifier les capacités réelles par code et tests.
- Identifier les écarts entre documentation et implémentation.
- Cartographier les mécanismes de tenancy, audit, permissions, registry, outbox/inbox, runtime et déploiement.
- Identifier les contraintes de développement local et CI.

### Livrables
- `AUDIT-AUTHORITY-PRO.md`
- `CAPABILITY-INVENTORY.md`
- `INTEGRATION-GAP-ANALYSIS.md`
- `RISK-REGISTER.md`
- `CURRENT-STATE.md` mis à jour uniquement selon règles du dépôt, si autorisé.

### Sortie
Aucune hypothèse critique non étiquetée. Aucun changement de code au socle.

## 4. Étape 1 — Blueprint et architecture (aucun code produit)

### Travaux
- Valider Control Plane / Data Plane.
- Définir bounded contexts.
- Définir le modèle administratif.
- Définir les rôles et modèle d'autorisation.
- Définir les contrats de contrôle nécessaires.
- Définir les événements et opérations.
- Définir le protocole agent à haut niveau.
- Définir les menaces et frontières de confiance.
- Définir la stratégie de déploiement.

### Livrables
- Blueprint fonctionnel.
- Architecture cible.
- Diagrammes C4 et séquences.
- Modèle de menace.
- Catalogue de contrats.
- ADRs.
- Plan de migration et de compatibilité.

### Sortie
Validation explicite de l'architecture, des limites et des décisions irréversibles.

## 5. Étape 2 — UX et Design System

### Travaux
- Sitemap et navigation.
- Maquettes des écrans principaux.
- États loading/empty/error/offline/stale.
- Tables, filtres, recherche et pagination.
- Command palette.
- Accessibilité et responsive.
- FR/EN/IT/AR et RTL.
- Tokens visuels graphite/lime/cyan.

### Livrables
- Prototype UX.
- Design tokens.
- Composants de base.
- Spécifications d'interaction.
- Matrice des écrans et permissions.

### Sortie
Validation des parcours principaux avant développement fonctionnel massif.

## 6. Étape 3 — Squelette indépendant

### Travaux
- Créer le dépôt/projet Control Center selon décision de gouvernance.
- Initialiser Angular et Spring Boot.
- Pipeline CI.
- Qualité statique et tests.
- Configuration par environnement.
- Authentification d'administration intégrée au mécanisme validé.
- Audit de connexion et gestion des sessions.
- Health endpoints et observabilité minimale.

### Sortie
Build reproductible, tests verts, déploiement de test indépendant, aucune dépendance directe aux tables Runtime.

## 7. Étape 4 — Vertical slice d'administration

Construire une tranche complète :
- lecture d'un inventaire de test ;
- affichage frontend ;
- API backend ;
- autorisation ;
- audit ;
- tests ;
- documentation.

Puis étendre progressivement aux clients, instances et licences, uniquement lorsque leurs contrats sont validés.

### Sortie
Une fonction complète de bout en bout, sécurisée et démontrée.

## 8. Étape 5 — Gestion des clients, tenants et licences

Ordre conseillé :
1. Référentiel client administratif.
2. Correspondance client/tenant/instance.
3. Lecture des états depuis contrats.
4. Opérations non destructives.
5. Workflow d'approbation.
6. Licences et entitlements.
7. Actions de cycle de vie après validation Runtime.

Ne pas créer une seconde source de vérité pour l'identité du tenant.

## 9. Étape 6 — Observabilité et Remote Agent

Construire d'abord la télémétrie passive :
- identité agent ;
- heartbeat ;
- version ;
- métriques de base ;
- état de synchronisation ;
- alertes.

Ensuite seulement, ajouter les commandes distantes à faible risque, puis les opérations plus sensibles avec signature, approbation et audit.

### Sortie
Agent authentifié, révocable, limité, observable et incapable d'exécuter des commandes arbitraires.

## 10. Étape 7 — Gouvernance produit et releases

- Registry et métadonnées.
- Dépendances et compatibilités.
- Inventaire des versions.
- Packages signés.
- Préflight.
- Rollout progressif.
- Post-check.
- Rollback lorsque possible.
- Feature flags.

La première version peut être en lecture seule pour le catalogue si les contrats Runtime ne sont pas prêts.

## 11. Étape 8 — Commander, AI et automatisations

- Cartographier les capacités existantes.
- Définir les responsabilités respectives.
- Éviter la duplication de moteur.
- Connecter les événements et métriques.
- Ajouter la supervision des workflows.
- Ajouter l'AI Gateway après décision.
- Séparer proposition IA, décision de policy et exécution.

## 12. Étape 9 — Fonctions commerciales et support

Ajouter billing, marketplace, support et communication par modules autonomes et connecteurs. Ne pas les rendre prérequis au fonctionnement du noyau de contrôle.

## 13. Étape 10 — Durcissement et production

- Tests de charge et résilience.
- Tests d'isolation et sécurité.
- Tests de restauration.
- Revue des permissions.
- Threat modeling mis à jour.
- Observabilité et alertes.
- Runbooks et astreinte.
- SLO/SLI.
- Procédure d'incident.
- Plan de reprise.
- Revue de release et approbation de production.

## 14. Définition of Ready

Une tâche est prête seulement si :
- le besoin est explicite ;
- le propriétaire fonctionnel est connu ;
- le périmètre est borné ;
- les dépendances sont identifiées ;
- le contrat est défini ou explicitement hors périmètre ;
- les risques sont connus ;
- les critères d'acceptation sont testables ;
- la documentation à modifier est identifiée.

## 15. Définition of Done

Une tâche est terminée seulement si :
- code conforme aux frontières ;
- tests appropriés passés ;
- contrôles sécurité passés ;
- migrations documentées ;
- observabilité ajoutée si nécessaire ;
- erreurs et états gérés ;
- documentation mise à jour ;
- compatibilité vérifiée ;
- preuve de test disponible ;
- aucune régression connue non acceptée.

## 16. Gestion des changements

Pour toute évolution du socle AUTHORITY PRO :
- proposer une RFC ;
- expliquer pourquoi le contrat existant ne suffit pas ;
- analyser les impacts et alternatives ;
- produire un ADR ;
- demander autorisation explicite ;
- implémenter en changement minimal ;
- tester et documenter ;
- préserver les comportements existants.

## 17. Gouvernance des lots

Chaque lot doit avoir :
- un identifiant ;
- un objectif unique ;
- les fichiers autorisés ;
- les fichiers interdits ;
- les dépendances ;
- les contrats ;
- les tests ;
- les critères d'acceptation ;
- les preuves ;
- une décision de validation.

Aucun lot ne doit inclure des améliorations opportunistes non approuvées.
