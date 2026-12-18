# CC-ADR-014 — Supervision en lecture seule des connexions, commandes et opérations

- **Statut** : Accepted (2026-12-18)
- **Portée** : lot L8.1 — supervision des connexions (état dérivé du dernier contact), de l'activité des commandes (débit, latence, taux d'échec, tendance 7 jours) et de l'historique des opérations, avec alertes calculées ; Gate 6 (observabilité)
- **Traçabilité** : décisions **owner-delegated** (2026-12-18). Le propriétaire a délégué les décisions recommandées (« prends les décisions recommandées à ma place, ne te bloque pas ») ; elles sont consignées comme `design-only` — aucune acceptation ADR formelle distincte n'est revendiquée.
- **Contexte** : le cahier des charges (§09 Commander & Connectivity Center) exige l'inventaire des connexions et automatisations, l'état, le débit, la latence, le taux d'échec et l'historique d'exécution. L'architecture interdit de réimplémenter les moteurs du Runtime (Commander ADR-0031, registry ADR-0029, AI Gateway ADR-0033) : le CC fournit l'**administration, les politiques, les autorisations et l'observabilité**. Les données existent déjà (V1–V6 : installations, télémétrie, registre, commandes, opérations, audit) ; ce lot les agrège sans nouvelle table.

## Décisions

### D-L8-01 — Read model dérivé, lecture seule, aucune table propre

- Le module `supervision` est un **read model dérivé** calculé à la demande sur les tables existantes (`cc_installation`, `cc_managed_instance`, `cc_platform_customer`, `cc_installation_telemetry`, `cc_installation_registry`, `cc_command`, `cc_operation`). Aucune migration, aucune table de synthèse, aucune écriture, aucun événement : les lectures ne modifient ni statut, ni audit, ni compteurs.
- Les endpoints sont sous `/control/v1/operator/supervision/**`, authentifiés par session opérateur et contrôlés par `OperatorGuard.requireRead(principal)` (permission `read`). Tout le périmètre `edition` suit les conventions existantes (`EditionCodes.normalize`, absent = vue consolidée toutes éditions).
- Domain pur (`supervision.domain`, testé ArchUnit) : `ConnectionStates` (dérivation de l'état de connexion, réutilise `TelemetryFreshness`) et `SupervisionMetrics` (taux d'échec arrondi, arrondis, rang de sévérité).

### D-L8-02 — Contrat de supervision (`0.6.0-draft`, ajouts uniquement)

- `GET /control/v1/operator/supervision/overview?edition=` → `{ generatedAt, edition?, thresholds{ staleAfterSeconds, offlineAfterSeconds, commandExpiringSeconds }, connections{ total, active, revoked, byState, byHealth }, commands{ total, open, byStatus, completed, failureRatePercent?, last24h, averageDeliverySeconds?, averageCompletionSeconds?, daily[7] }, operations{ total, last24h, byRiskLevel, byType }, alerts[] }`.
  - `byState` contient toujours les 5 clés `ONLINE|STALE|OFFLINE|NEVER|REVOKED` ; `byStatus` les 6 statuts de commande ; `byHealth` `OK|DEGRADED|FAILING|UNKNOWN` ; `byRiskLevel` `L0..L3` (complétés en cas de valeur future).
- `GET /control/v1/operator/supervision/connections?edition=&state=&cursor=&limit=` (1..100, défaut 50) : liste paginée des installations (tri `sortAt` décroissant puis `installationId` décroissant, où `sortAt` = dernier contact ou `enrolledAt` à défaut). `state` invalide → 400 `CC.VALIDATION_FAILED`. Curseur composite opaque `instant|uuid` encodant la position exacte `(sortAt, installationId)` ; réponse `{ generatedAt, edition?, thresholds, items[], nextCursor? }`.
- `GET /control/v1/operator/supervision/operations?edition=&type=&riskLevel=&cursor=&limit=` : historique des opérations tracées (`requestedAt` décroissant puis `id` décroissant, même curseur composite). Filtres validés : `riskLevel` ∈ `L0..L3`, `type` `^[A-Z][A-Z0-9_]{1,39}$` (normalisé majuscules), sinon 400.
- **Rattachement d'édition des opérations** : `EDITION` → `target_id` ; `INSTANCE`/`INSTALLATION`/`COMMAND` → édition de l'instance cible ; `LICENSE`/`ENTITLEMENT` → `edition_code` de la cible ; `RELEASE` → `edition_code` du manifeste (nul = toutes éditions, donc exclu d'un filtre d'édition). `CUSTOMER`, `TENANT`, `COMPONENT` ne sont pas rattachables et sont exclus lorsque le filtre d'édition est actif ; en vue consolidée ils sont présents avec `editionCode` absent.

### D-L8-03 — États de connexion et fraîcheur

- Dernier contact = `max(last_seen_at, telemetry.received_at, registry.received_at)` (heartbeat, télémétrie, registre) ; la déclaration de registre n'écrit pas `last_seen_at` mais prouve un contact.
- Dérivation : installation `REVOKED` → `REVOKED` (prioritaire) ; sinon `TelemetryFreshness.derive(lastContact, now, staleAfter, offlineAfter)` : `FRESH` → `ONLINE`, `STALE` → `STALE`, `OFFLINE` → `OFFLINE`, aucun contact → `NEVER`. Seuils hérités de la configuration existante : `cc.telemetry.stale-after` (défaut PT2M) et `cc.telemetry.offline-after` (défaut PT5M). Un horodatage futur est traité comme contact frais.
- Santé = `telemetry.health` sinon `installation.last_health` sinon `UNKNOWN` ; version = télémétrie sinon installation ; dérive horaire = télémétrie sinon installation. `ageSeconds` = âge du dernier contact (0 si futur).

### D-L8-04 — Indicateurs et alertes dérivées

- Commandes : `open` = `ISSUED + DELIVERED` ; `completed` = `SUCCEEDED + FAILED` ; **taux d'échec** = `FAILED / (SUCCEEDED + FAILED)` en pourcentage arrondi à 0,1 (`absent` si aucune commande terminée) ; `last24h` par statut (date de référence `coalesce(completed_at, issued_at)`) ; latences moyennes `delivered_at - issued_at` (commandes livrées/terminées) et `completed_at - delivered_at` (commandes terminées livrées), arrondies à 0,001 s ; activité `daily` sur 7 jours UTC (jour courant inclus) : émises par date d'émission, réussies/échouées/expirées/annulées par date de completion.
- Opérations : `total`, `last24h` (`requested_at >= now - 24 h`), `byRiskLevel`, `byType` (tri par volume décroissant puis type).
- Alertes calculées (aucune persistance, aucun acquittement à ce lot), triées sévérité (`CRITICAL`, `WARN`, `INFO`) puis date d'observation décroissante :
  - `INSTALLATION_HEALTH_FAILING` (CRITICAL) / `INSTALLATION_HEALTH_DEGRADED` (WARN) pour une installation `ACTIVE` ;
  - `INSTALLATION_OFFLINE` (CRITICAL) pour une installation `ACTIVE` sans contact depuis plus de `offline-after` ;
  - `COMMAND_FAILED_24H` (WARN) et `COMMAND_EXPIRED_24H` (INFO), 20 plus récentes par catégorie ;
  - `COMMAND_EXPIRING` (WARN) : commandes `ISSUED|DELIVERED` dont l'expiration tombe dans `cc.supervision.command-expiring-window` (défaut PT5M, surcharge `CC_SUPERVISION_COMMAND_EXPIRING`), 20 plus proches de l'expiration.
- Les installations `REVOKED` n'émettent aucune alerte de santé/connexion ; la vue consolidée respecte le même périmètre.

### D-L8-05 — Console opérateur, tests et différés

- Console : onglet « Supervision » (`/supervision`), **page d'accueil après connexion** (redirection par défaut), lecture seule : 3 cartes KPI encadrées (connexions avec jauge segmentée et seuils de fraîcheur, commandes avec jauge de taux d'échec à seuils 5 %/20 % et latences, opérations avec répartition par risque et top types), liste d'alertes coloration par sévérité, activité 7 jours en barres (émises/réussies/échouées), tableau Connexions filtrable par état, tableau Opérations filtrable par risque et type, pagination curseur « Charger plus », sélecteur d'édition et rafraîchissement manuel. Garde anti-courses (`reloadSeq`) sur chaque chargement.
- Tests : unitaires domaine (`ConnectionStatesTest`, `SupervisionMetricsTest`), ArchUnit (pureté `supervision.domain`), E2E API sur PostgreSQL jetable (états dérivés, agrégats, taux d'échec, latences, activité, alertes, filtres, pagination curseur, validation 400, isolation par édition, absence d'écriture) et E2E navigateur (rendu, filtres, rafraîchissement, capture d'écran).
- Différés : notifications externes (e-mail/webhooks), persistance et acquittement des alertes (`cc_alert` reste différé), tendances au-delà de 7 jours, supervision outbox/inbox, workers, scheduler et files (aucun de ces composants n'existe encore dans le CC), auto-remédiation (relève du Commander), évaluation AI Gateway (DEC-013, livrée séparément en L8.2, documentation seule).

## Conséquences

- Aucune migration : le schéma reste en V6. `application.yml` gagne `cc.supervision.command-expiring-window` (défaut PT5M).
- OpenAPI passe en `0.6.0-draft` (ajouts : `/operator/supervision/overview`, `/operator/supervision/connections`, `/operator/supervision/operations` ; schémas `SupervisionOverview`, `SupervisionThresholds`, `SupervisionConnectionSummary`, `SupervisionCommandSummary`, `SupervisionDailyActivity`, `SupervisionOperationSummary`, `SupervisionAlert`, `SupervisionConnection`, `SupervisionConnectionsPage`, `SupervisionOperation`, `SupervisionOperationsPage`).
- Le socle AUTHORITY PRO et le Runtime ne sont pas modifiés ; aucune écriture, aucun accès SQL hors base admin du CC, aucun shell.

## Références

- CC-ADR-006 (agent passif), CC-ADR-007 (opérations), CC-ADR-008 (contrats/audit), CC-ADR-010 (éditions), CC-ADR-012 (télémétrie/commandes), CC-ADR-013 (registry/releases).
- `docs/contracts/CONTRACTS-CONTROL-V1.md` §2, `docs/contracts/control-v1.openapi.yaml` 0.6.0-draft.
- `docs/blueprint/DATA-MODEL-CC.md` §2.8 (vue dérivée), `docs/blueprint/EVALUATION-DEC-013-AI-GATEWAY.md`.
