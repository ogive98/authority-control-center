# CC-ADR-008 — Contrats versionnés, API `/control/v1`, erreurs normalisées et audit corrélé

- Statut : Accepted (Gate 1 validé le 2026-12-17)
- Date : 2026-12-17
- Décideurs : propriétaire + architecture
- Domaines concernés : contrats, API, audit, compatibilité

## Contexte
Le pack exige des contrats versionnés et une compatibilité N/N-1 par contrat. Le socle AUTHORITY PRO applique déjà : `/api/v1`, RFC 9457, OpenAPI versionné avec test de dérive, corrélation. L'audit du CC doit inclure qui/quoi/quand/cible/pourquoi/résultat/approbateur/correlation_id/source/contexte de politique et être protégé contre l'altération. Aucun outbox/inbox n'existe (ADR-0006 PROPOSED). Le pack cite les chemins `/control/v1/operations` et `/control/v1/registry/components`.

## Décision
1. **API** : base `/control/v1` pour l'API de contrôle publique (opérateur et agent), séparée des routes internes ; versionnement N/N-1 ; évolutions additives uniquement ; dépréciation annoncée par en-tête/documentation.
2. **Documentation** : OpenAPI versionné dans le dépôt avec test de dérive en CI (patron `OpenApiContractDriftTest`) ; spec par contrat.
3. **Erreurs** : format RFC 9457 avec `code` stable, `traceId`, `instance` ; préfixe de type à fixer (proposé `urn:authority-cc:problem:<kind>`).
4. **Corrélation** : `X-Request-Id`/`correlation_id` accepté ou généré, propagé dans l'audit et les réponses ; toute opération sensible corrélée.
5. **Audit d'administration du CC** : append-only, champs obligatoires (acteur, action, cible, moment, raison, résultat, approbateur, correlation_id, source, contexte de politique) ; preuve d'intégrité par chaînage de hachage et/ou ancrage périodique (à préciser en phase 1).
6. **Événements** : contrats d'événements documentés mais livraison différée ; outbox/inbox introduits seulement si un besoin est prouvé (DEC-007) et via ADR.

## Options considérées
1. **API `/control/v1` + OpenAPI versionné + audit corrélé, événements différés** — proposée.
2. API non versionnée ou sans spec — rejetée.
3. Outbox et broker dès le squelette — rejetée (pas de besoin prouvé, coût).

## Conséquences
- Positives : interopérabilité, testabilité, alignement socle.
- Négatives : discipline documentaire à maintenir à chaque lot.
- Risques : R-07 (événements), R-14 (drift documentaire).
- Coûts opérationnels : génération et stockage des specs/digests.

## Sécurité et données
Contrats en lecture seule scopés par installation (pas de fuite cross-client : tests d'IDOR/BOLA) ; aucune donnée métier ; secrets jamais dans les contrats.

## Compatibilité et migration
N/N-1 ; migration expand/contract des schémas ; pas de rupture sans version majeure.

## Validation
Tests de dérive OpenAPI, tests de contrat agent ↔ API, tests d'accès négatif, vérification d'intégrité d'audit.
