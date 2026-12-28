# PROPOSITION D'IMPACT SUR LE SOCLE AUTHORITY PRO (non appliquée)

- **Date** : 2026-12-17 — Phase 1, document séparé à présenter au propriétaire du socle.
- **Statut** : **proposition documentaire**, aucune modification du dépôt `authority-pro`, aucun ADR authority-pro créé (numérotation à attribuer après audit par le propriétaire du socle).
- **Pourquoi** : le Control Center (AUTHORITY PRO uniquement, CC-ADR-009) émet une licence (droit) et des entitlements (capacités). Le Runtime AUTHORITY PRO doit pouvoir les recevoir/appliquer sans que le CC n'accède à ses données. Or l'audit constate : ADR-0032 (installation → activation → entitlement → flag → permission) approuvé mais **non implémenté** ; pas d'API HTTP d'administration (ADR-0019–0021) ; ADR-0003 interdit tout `platform_scope`/bypass RLS ; base principale figée en V1 (ADR-0015).

## 1. Ce qui ne change pas

- Aucun accès du CC à la base ou aux API internes d'AUTHORITY PRO ; aucun privilège SQL ; pas de `platform_scope`.
- Access reste la décision finale d'accès ; une licence/entitlement n'est jamais une permission (ADR-0032).
- Aucun second moteur : Commander (ADR-0031), registry (ADR-0029), catalogue (ADR-0030) restent propriété du Runtime.
- Aucune modification de Core/Identity/Tenancy/Audit/Registry sans ADR explicite.

## 2. Changements proposés (à instruire séparément)

1. **Surface de contrôle minimale** : soit un endpoint de pull sortant consommé par l'instance (agent) — `GET /control/v1/installations/current/license` et `…/entitlements` côté CC — et un point d'entrée côté Runtime pour recevoir l'affectation (ex. contrat `/api/v1/control/entitlements` ou ingestion locale par l'agent), soit une synchronisation institutionnelle équivalente. Décision à prendre dans un ADR authority-pro dédié.
2. **Activation des entrées** : implémenter ADR-0032 (portes activation → entitlement → feature flag → permission), en lecture des affectations signées par le CC ; la validation de signature se fait avec la clé publique publiée par le CC (`/control/v1/keys/license`).
3. **Niveau de base** : si les entrées entitlement/flags nécessitent de nouvelles tables runtime, rouvrir la décision ADR-0015 (base principale en V1) ou définir une base dédiée qualifiée avant tout lot d'intégration.
4. **Audit** : ajouter des événements d'audit control-plane pour l'ingestion des entitlements (famille `audit.control_plane_records` existante, sans nouvelle arête non autorisée — cf. ADR-0026).

## 3. Impacts et contrats manquants côté socle

| Contrat / changement | Nature | Test attendu |
|---|---|---|
| Schéma de réception licence/entitlement (DTO versionné) | nouveau contrat public | tests de contrat + rejet des champs inconnus |
| Vérification de signature (Ed25519, `keyId`, canonicalisation) | nouveau composant | vecteurs de test, clé retirée/rotée |
| Application des portes ADR-0032 | évolution runtime | tests des 4+1 portes, refus par défaut, Access décisif |
| Journalisation audit control-plane | extension | corrélation, acteur service/instance, idempotence |

## 4. Questions pour le propriétaire du socle

1. Sens de synchronisation retenu (pull par l'agent, push signé, autre) ?
2. L'agent est-il un composant d'infrastructure séparé (Java 21) ou un module du Runtime ? (CC-ADR-006 propose Java 21 ; décision Gate 1)
3. Réouverture ADR-0015 / niveau de migration nécessaire avant tout lot d'intégration ?
4. Quel lot de la roadmap AUTHORITY PRO porte ADR-0032 (implementation) ? Le CC pilote peut-il livrer L4.1 (licence tirée par l'agent, **sans** application dans le Runtime) avant cette implémentation ?

## 5. Ce qui est explicitement non appliqué ici

Aucun fichier du dépôt `authority-pro` n'est modifié ; aucune migration ; aucun endpoint ; aucun ADR authority-pro. Ce document n'est qu'une entrée de discussion pour le Gate 1 du Control Center et un futur ADR côté socle.

Voir aussi la proposition dédiée au **client runtime embarqué** (protection OS/TPM de la clé d'installation, UX d'enrôlement, cache atomique, ordre de démarrage et refus), livrée avec L25 et également non appliquée : [`ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md`](ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md).
