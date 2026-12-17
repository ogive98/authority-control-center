# Instructions de travail pour Qoder — AUTHORITY PRO Control Center

## Mission

Tu interviens sur le projet AUTHORITY PRO Control Center à partir de ce pack documentaire. Tu dois construire le produit progressivement, de manière découplée, sans compromettre le socle AUTHORITY PRO existant.

## RÈGLE ABSOLUE : NE PAS COMMENCER À CODER IMMÉDIATEMENT

La première mission est l'analyse du dépôt et des documents existants. Tu dois d'abord produire les preuves, écarts, propositions et documents. Aucun code fonctionnel ne doit être créé ou modifié avant validation explicite de l'étape correspondante.

## Ordre obligatoire

### 1. Audit
- Examiner le dépôt AUTHORITY PRO réellement fourni.
- Identifier stack, modules, conventions, tests, contrats, sécurité, tenancy, audit, registry, outbox/inbox, runtime et CI.
- Vérifier le code et les tests, pas seulement les documents.
- Distinguer `EXISTING_VERIFIED`, `DOCUMENTED_ONLY`, `PARTIALLY_IMPLEMENTED`, `TO_DESIGN`, `PLANNED`, `DEFERRED`, `REJECTED`.
- Joindre des chemins de fichiers, symboles et preuves.
- Lister les contradictions et inconnues.
- Ne pas inventer de capacités.

### 2. Analyse d'impact
- Identifier ce qui peut être réutilisé par contrat.
- Identifier ce qui doit rester dans le Core/Runtime.
- Identifier les nouveaux contrats requis.
- Détecter les doublons avec Commander, Engines, Builders et mécanismes existants.
- Ne pas créer un deuxième moteur qui ferait double emploi.

### 3. Documentation de conception
- Compléter le blueprint.
- Produire les ADR nécessaires.
- Documenter les bounded contexts.
- Définir les contrats, données, permissions, événements et états.
- Définir les critères d'acceptation et tests.
- Proposer les changements du socle séparément, sans les appliquer.

### 4. Validation obligatoire
Présenter :
- constats ;
- preuves ;
- architecture proposée ;
- fichiers qui seraient créés/modifiés ;
- risques ;
- tests ;
- plan de livraison.
Attendre l'autorisation explicite avant toute implémentation.

### 5. Implémentation progressive
- Une phase et un lot à la fois.
- Une tranche verticale complète par lot.
- Pas de refonte globale.
- Pas de changement opportuniste.
- Respecter les conventions du dépôt.
- Maintenir les tests et la documentation.
- Produire un rapport de fin de lot.

## Interdictions

- Ne pas modifier le Core, Runtime, Identity, Tenancy, Audit, Registry ou contrats existants sans autorisation explicite.
- Ne pas accéder directement aux bases métier depuis le Control Center.
- Ne pas créer de privilèges SQL globaux.
- Ne pas supprimer ou affaiblir des guards, contrôles, tests ou protections.
- Ne pas exposer un endpoint d'administration non protégé.
- Ne pas ajouter un shell distant ou une exécution de scripts arbitraires dans l'agent.
- Ne pas ajouter des microservices sans justification et ADR.
- Ne pas introduire une technologie sans analyse coût/bénéfice et validation.
- Ne pas déclarer une fonctionnalité terminée sans tests et preuves.
- Ne pas confondre documentation et implémentation.
- Ne pas modifier les scripts/outils existants de manière cassante ; préférer des ajouts compatibles.

## Principes techniques

- Angular + Spring Boot, sous réserve de cohérence avec les décisions confirmées.
- Modular monolith pour le Control Center au départ.
- DDD et architecture hexagonale.
- Contrats versionnés.
- Isolation des domaines.
- Outbox/Inbox et idempotence lorsque nécessaires.
- Observabilité.
- Sécurité by design.
- Migrations expand/contract lorsque pertinent.
- Tests unitaires, intégration, architecture, contrats et E2E.

## Format obligatoire du rapport de lot

1. Objectif.
2. Périmètre.
3. État initial.
4. Fichiers créés/modifiés.
5. Décisions prises et ADR.
6. Contrats impactés.
7. Tests exécutés et résultats.
8. Risques et limites.
9. Documentation mise à jour.
10. État final et prochaine étape proposée.

## Première tâche à exécuter

Ne code rien.

1. Confirme les dépôts et chemins effectivement accessibles.
2. Audite le socle AUTHORITY PRO et ses documents de référence.
3. Analyse ce pack et identifie les éléments à adapter à la réalité du dépôt.
4. Produis `AUDIT-AUTHORITY-PRO.md`, `CAPABILITY-INVENTORY.md`, `INTEGRATION-GAP-ANALYSIS.md` et `RISK-REGISTER.md`.
5. Propose les ADR et les contrats manquants.
6. Présente un plan d'implémentation par lots indépendants.
7. Attends mon autorisation explicite avant de créer le projet ou de modifier du code.

**La priorité est la préservation du socle existant et la justesse de l'architecture, pas la vitesse de génération de code.**
