# CC-ADR-028 — Diagnostics de flotte du démarrage runtime : index d'audit, endpoint de diagnostic, filtres d'audit opérateur, métriques et alertes (L18)

- **Statut** : Accepted (owner-delegated, 2026-12-26)
- **Contexte** : les lots L16 (CC-ADR-026) et L17 (CC-ADR-027) produisent et consomment le bootstrap signé `GET /control/v1/installations/current/bootstrap` et tracent chaque pull ou refus dans le journal d'audit (`RUNTIME_BOOTSTRAP_PULLED`, `RUNTIME_BOOTSTRAP_REFUSED`, `INSTALLATION_AUTH_REJECTED`). L'opérateur ne dispose toutefois d'aucune vue de flotte consolidée pour répondre à « quelle installation a tiré son bootstrap, quand, avec quel résultat, et lesquelles sont en refus ou périmées ? » ; le journal d'audit n'offre pas de filtre serveur par cible ou action ; Prometheus et la supervision ne suivent pas le démarrage runtime.
- **Décideur** : propriétaire (périmètre « suite logique ») ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte et choix de périmètre

- Toutes les données nécessaires existent déjà dans `cc_installation`, `cc_managed_instance`, `cc_audit_event` et les métadonnées des événements de bootstrap : aucune table métier nouvelle, aucun nouvel événement d'audit pour la lecture.
- La tranche est livrée **dans le Control Center** (backend, console, contrat, preuves Gate 6), sans modifier `authority-pro` ni le legacy.
- Une seule migration additive `V17__fleet_bootstrap_diagnostics.sql` (deux index de lecture sur `cc_audit_event`), portant la chaîne Flyway à **V1–V17**.

## Décisions

### D-L18-01 — Migration V17 : index d'audit en lecture seule

- `cc_audit_event_target_idx (target_type, target_id, sequence DESC)` accélère les filtres opérateur par cible et les jointures latérales par installation.
- `cc_audit_event_action_idx (action, sequence DESC)` accélère les compteurs et filtres par action (`RUNTIME_BOOTSTRAP_PULLED`, `RUNTIME_BOOTSTRAP_REFUSED`, `INSTALLATION_AUTH_REJECTED`).
- Aucune nouvelle table, colonne ou donnée : la migration est purement additive et index-only.

### D-L18-02 — Endpoint opérateur de diagnostic par installation

- `GET /control/v1/operator/installations/{id}/bootstrap-diagnostics` (session opérateur, permission `read`) retourne un diagnostic en lecture seule, sans écriture d'audit.
- Réponse : `{ generatedAt, installation { id, instanceId, instanceName, edition, environment, status, keyFingerprint, hostname, appVersion, platform, enrolledAt, lastSeenAt, lastHealth?, revokedAt?, revokedReason? }, state, staleAfterSeconds, lastPull?, lastRefusal?, offlineCacheUntil?, offlineCacheActive, counts { pulledTotal, refusedTotal, authRejectedTotal, pulled24h, refused24h }, recentEvents[20] }`. Installation inconnue → `404 CC.NOT_FOUND`. Aucun secret ni clé privée dans la réponse.
- L'état est calculé par un domaine pur (`BootstrapDiagnostics.State`) : `REVOKED` (installation révoquée) prioritaire ; sinon `NEVER_PULLED` (aucun pull ni refus) ; sinon `REFUSED` (dernier refus plus récent que le dernier pull, ou pull absent) ; sinon `STALE` (dernier pull strictement plus ancien que `staleAfter`) ; sinon `HEALTHY`.
- Les refus regroupent `RUNTIME_BOOTSTRAP_REFUSED` (instance/client inactif) et `INSTALLATION_AUTH_REJECTED` (installation révoquée ou inconnue) ; `counts.refusedTotal` ne compte que `RUNTIME_BOOTSTRAP_REFUSED`, `counts.authRejectedTotal` compte `INSTALLATION_AUTH_REJECTED`, `counts.refused24h` et la série récente regroupent les deux.
- Fenêtre de fraîcheur configurable : `cc.runtime.bootstrap-diagnostics-stale-after` / `CC_RUNTIME_BOOTSTRAP_DIAGNOSTICS_STALE_AFTER`, défaut `PT24H`.
- Le service centralise le calcul d'état de flotte (`fleet()`) réutilisé par les métriques et la supervision, garantissant une sémantique unique.

### D-L18-03 — Filtres serveur du journal d'audit

- `GET /control/v1/operator/audit` accepte `targetType`, `targetId` et `action` en paramètres de requête, appliqués en SQL **avant** la pagination par séquence décroissante.
- Validation stricte (`400 CC.VALIDATION_FAILED`) : `targetType` selon `^[A-Z][A-Z0-9_]{1,39}$`, `action` selon `^[A-Z][A-Z0-9_]{1,79}$`, `targetId` selon `^[A-Za-z0-9_.:-]{1,128}$` ; `targetId` sans `targetType` refusé ; valeurs vides ignorées.
- Les filtres sont paramétrés (aucune concaténation de valeur) et répondent à la permission `audit.read` inchangée.

### D-L18-04 — Console opérateur

- **Audit** : carte « Filtres » (type de cible, identifiant de cible, action, boutons Filtrer / Effacer) ; les filtres sont conservés lors du chargement des pages suivantes.
- **Instances** : action « Diagnostic » sur chaque installation, panneau de diagnostic (badge d'état, dernier pull réussi avec états licence/entitlement, dernier refus et motif, cache hors ligne actif/expiré, compteurs, 20 derniers événements de bootstrap avec métadonnées et corrélation) et badge d'état reporté dans la ligne de l'installation. Le panneau est réinitialisé au changement d'édition ou de sélection.
- Ton des badges : `HEALTHY` vert, `STALE` orange, `REFUSED`/`REVOKED` rouge, `NEVER_PULLED` neutre.

### D-L18-05 — Métriques Prometheus et alertes de supervision

- Nouvelles jauges `cc.business.runtime_bootstrap.pulls_24h` (pulls réussis sur 24 h), `cc.business.runtime_bootstrap.refusals_24h` (refus et rejets d'authentification sur 24 h) et `cc.business.runtime_bootstrap.stale_installations` (installations `ACTIVE` en état `STALE`), exposées en `cc_business_runtime_bootstrap_*` sur le scrape protégé par jeton.
- Nouvelles alertes de supervision, limitées aux installations `ACTIVE` et à l'édition filtrée : `RUNTIME_BOOTSTRAP_REFUSING` (état `REFUSED`, sévérité `WARN`, `subjectType=INSTALLATION`, `observedAt=lastRefusalAt`) et `RUNTIME_BOOTSTRAP_STALE` (état `STALE`, sévérité `WARN`, `observedAt=lastPullAt`), plafonnées à 20 par type (`observedAt` décroissant) ; `NEVER_PULLED` et `REVOKED` ne produisent pas d'alerte.

### D-L18-06 — Contrats, documentations et responsabilités

- OpenAPI passe en `0.18.0-draft` : paramètres `targetType`/`targetId`/`action` de `/operator/audit`, route `/operator/installations/{id}/bootstrap-diagnostics` et schémas de diagnostic.
- `CONTRACTS-CONTROL-V1.md` (§2, nouveau §3.17), blueprint architecture/modèle de données/menaces (`T-37`, `T-38`) et registre des risques (`R-26`) sont mis à jour.
- **Hors périmètre / propriétaire** : collecte externe Prometheus/Grafana et règles d'alerte, seuil de fraîcheur adapté à l'exploitation, déclinaison des diagnostics dans les éditions et le legacy.

## Conséquences

- L'opérateur dispose en un appel et dans la console d'un diagnostic fiable par installation (dernier pull, refus, compteurs, événements récents), calculé à la lecture sans écriture ni donnée nouvelle.
- Les refus et installations périmées sont visibles dans la supervision et exploitables par Prometheus, avec la même règle d'état que le diagnostic.
- Le journal d'audit devient filtrable côté serveur par cible et action, sans compromettre la pagination ni l'ordre des séquences.
- La chaîne Flyway passe à V1–V17 ; les suites Gate 6 existantes ont été alignées sur la nouvelle version de schéma.

## Preuves (2026-12-26, bases jetables `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/fleet-diagnostics-e2e.mjs` : **47/47** sur `authority_cc_gate6_fleet` — migrations V1–V17 et index V17 présents ; `401` sans session, `404 CC.NOT_FOUND` installation inconnue ; état initial `NEVER_PULLED` avec compteurs nuls, identité liée (`keyFingerprint` SHA-256 SPKI) et aucun secret, lecture sans écriture d'audit ; filtres d'audit cible/action/combiné, pagination filtrée, `400 CC.VALIDATION_FAILED` (`targetId` sans `targetType`, `targetType`/`action`/`targetId` invalides) ; pull réussi → `HEALTHY`, dernier pull complet (séquence, états, édition, `keyId`, cache hors ligne actif), compteurs et événement récent ; instance désactivée → `REFUSED`, refus `RUNTIME_BOOTSTRAP_REFUSED`/`INSTANCE_INACTIVE`, alerte `RUNTIME_BOOTSTRAP_REFUSING` puis retour `HEALTHY` et disparition de l'alerte après pull ; installation révoquée → `REVOKED`, `INSTALLATION_AUTH_REJECTED`/`REVOKED`, aucune alerte de bootstrap ; jauges `pulls_24h`/`refusals_24h` égales au journal d'audit, `stale_installations` nulle ; redémarrage avec `CC_RUNTIME_BOOTSTRAP_DIAGNOSTICS_STALE_AFTER=PT4S` → `STALE`, alerte `RUNTIME_BOOTSTRAP_STALE`, filtre d'édition respecté, jauge à 1, pull → `HEALTHY` et jauge à 0 ; chaîne d'audit valide (`--verify-audit`).
- Non-régression Gate 6 rejouée sur base jetable : `bootstrap-e2e.mjs` 38/38, `runtime-client-e2e.mjs` 45/45, `observability-e2e.mjs` 91/91, `e2e.mjs` 42/42, `identity-e2e.mjs` 88/88, `approvals-e2e.mjs` 166/166, `marketplace-e2e.mjs` 66/66, `oidc-e2e.mjs` 67/67, `portal-e2e.mjs` 56/56, `slo-e2e.mjs` 46/46, `support-e2e.mjs` 98/98.
- Backend : `./mvnw -B test` — **186 tests**, 0 échec, 0 erreur, 1 skip (dont 7 nouveaux tests `BootstrapDiagnosticsTest`).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.18.0-draft` validé avec PyYAML.
- Voir aussi [`GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
