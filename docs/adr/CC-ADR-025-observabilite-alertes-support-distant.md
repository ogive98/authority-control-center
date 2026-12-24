# CC-ADR-025 — Observabilité Prometheus, canaux d'alerte signés et console de support distant sous consentement (L15)

- **Statut** : Accepted (owner-delegated, 2026-12-24)
- **Contexte** : suite du programme propriétaire d'exploitation du Control Center (L11–L14) — le lot L15 complète l'observabilité engagée en L12 (métriques Prometheus et jauges métier, webhook d'alerte signé avec relances et déduplication, alerte de test idempotente) et livre la console de support distant annoncée en L14, strictement bornée à un abonnement actif et à un consentement temporaire audité.
- **Décideur** : propriétaire (périmètre du lot) ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte

Le lot L12 a livré la mesure continue des SLO (`cc_slo_minute`, `GET /operator/slo/overview`, console SLO, alertes journalisées `SLO_ALERT`), mais les alertes ne sortaient que dans le journal du serveur et aucune métrique n'était exposée à une supervision externe. Le lot L14 a posé le contrat d'identité et d'authenticité et annoncé hors périmètre « métriques Prometheus/business, canaux d'alerte, console de support distante par abonnement sous consentement audité ».

## Décisions

### D-L15-01 — Point de scrape Prometheus dédié, protégé par jeton Bearer

- Endpoint `GET /control/v1/metrics/prometheus` (hors session opérateur, hors Actuator dont l'exposition reste `health,info`), `Content-Type: text/plain;version=0.0.4`, `Cache-Control: no-store`.
- **Jetons** : `CC_METRICS_SCRAPE_TOKEN` (vide → endpoint désactivé et `404 CC.NOT_FOUND` ; en-tête absent ou erroné → `401`, comparaison en temps constant `MetricsRules.bearerMatches`). Aucun secret (jeton, secret webhook, mot de passe, clé MFA) n'apparaît dans la sortie.
- **Jauges** (rafraîchies à chaque scrape) : métier `cc.business.*` (clients, instances, installations actives ; licences émises/révoquées ; abonnements actifs ; factures ouvertes ; tickets ouverts ; comptes portail actifs ; clients OIDC actifs ; approbations en attente ; livraisons d'alertes en échec) ; build `cc.build.info{version}` ; SLO `cc.slo.availability.percent`, `cc.slo.requests{endpoint}`, `cc.slo.errors{endpoint}`, `cc.slo.p95.ms{endpoint}` (endpoints `health`, `login`, `heartbeat`, `license`). Les noms Prometheus sont normalisés en snake_case par Micrometer.
- Les compteurs HTTP génériques restent désactivés (`management.metrics.enable.http.server.requests: false`) au profit des compteurs SLO bornés.

### D-L15-02 — Canaux d'alerte, webhook signé HMAC, relances et déduplication

- Canal `LOG` (journalisation `SLO_ALERT`, actif par défaut) et canal `WEBHOOK` optionnel (`CC_ALERT_WEBHOOK_URL`, `CC_ALERT_WEBHOOK_SECRET`). Configuration exposée en lecture : `GET /control/v1/operator/alerts/channels` (`configured`, `detail`, `repeatIntervalSeconds`, `retryDelaySeconds`, `maxAttempts`).
- **Signature** : `X-CC-Signature: sha256=<hex(HMAC-SHA256(secret, timestamp + "." + body))>`, en-têtes `X-CC-Timestamp`, `X-CC-Alert-Id`. Charge v1 : `{version:1, source:"authority-control-center", code, severity, subjectType, subjectId, subjectLabel, message, observedAt}`.
- **Livraison** : seules les alertes non `INFO` sont poussées par `SloAlertMonitor` à chaque cycle d'évaluation (`cc.slo.evaluate-interval-ms`) ; déduplication par clé `code:subjectId:severity` (aucune nouvelle livraison avant `CC_ALERT_REPEAT_INTERVAL`, défaut `PT6H`) ; en cas d'échec, relance différée de `CC_ALERT_RETRY_DELAY` (défaut `PT1M`) avec incrément de tentative jusqu'à `CC_ALERT_MAX_ATTEMPTS` (défaut 3) ; chaque tentative est persistée dans `cc_alert_delivery` (`SENT|FAILED`, statut HTTP, erreur tronquée, durée ms).
- **Historique** : `GET /control/v1/operator/alerts/deliveries?limit=…` (session `read`, limite bornée).
- **Alerte de test** : `POST /control/v1/operator/alerts/test` (permission `write`, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, motif 8–500) envoie une alerte `ALERT_TEST` `INFO` sur le canal webhook ; sans canal externe configuré → `409 CC.CONFLICT` ; rejeu idempotent → même livraison. Opération `ALERT_TEST_SEND` et audit `ALERT_TEST_SENT`.
- La console **SLO** (`/slo`) ajoute la section « Canaux d'alerte » : canaux et cadence, formulaire d'alerte de test (réservé `write`), historique des livraisons et statuts.

### D-L15-03 — Console de support distant : abonnement actif + consentement ALL temporaire, aucune exécution distante

- **Préconditions cumulatives** pour ouvrir une session (`POST /control/v1/operator/support/tickets/{id}/remote-sessions`, permission `write`, CSRF, step-up, idempotence, motif) : consentement de diagnostic `ALL` actif du ticket sur l'instance (sinon `409 CC.REMOTE_CONSENT_REQUIRED`), abonnement `ACTIVE` du client à la date du jour (sinon `409 CC.REMOTE_SUBSCRIPTION_REQUIRED`), aucune autre session active sur le ticket/instance (`409 CC.CONFLICT`).
- **Durée** : `expiresAt = min(now + cc.support.remote-session-ttl (défaut PT4H), now + cc.support.remote-session-max-ttl (défaut PT8H), consent.validUntil)`. Une session unique par ticket/instance ; expiration paresseuse (`expireStale`) et clôture immédiate à la révocation du consentement (`SupportService.revokeConsent` → `revokeForConsent`, motif « Consent revoked »).
- **Lecture seule des données déjà reçues** : `GET /remote-sessions/{id}/views/{TELEMETRY|REGISTRY|COMMANDS|LICENSE}` ; chaque vue est journalisée (`SUPPORT_REMOTE_VIEWED` + action `VIEW_*` `ALLOWED`). Vue inconnue → `400 CC.VALIDATION_FAILED`.
- **Commandes** : `POST /remote-sessions/{id}/commands` n'accepte que la liste blanche signée existante (`HEALTH_CHECK`, `SYNC_NOW`, `COLLECT_TELEMETRY` avec paramètres validés par `CommandTypes`) via `CommandService.issue` (enveloppe Ed25519, nonce, expiration, idempotence dérivée `<clé>:command`) ; installation hors instance de la session → `400`, inconnue → `404`, installation inactive → `409`. Aucun shell, aucun accès base client.
- **Fin et révocation** : `POST /remote-sessions/{id}/end` (`ENDED`, opération `SUPPORT_REMOTE_SESSION_END`, audit `SUPPORT_REMOTE_SESSION_ENDED`, événement `REMOTE_SESSION_ENDED`) et `POST /remote-sessions/{id}/revoke` (`REVOKED`, opération `SUPPORT_REMOTE_SESSION_REVOKE`, audit `SUPPORT_REMOTE_SESSION_REVOKED`, événement `REMOTE_SESSION_REVOKED`) ; rejeu idempotent, seconde clôture → `409 CC.CONFLICT`.
- **Refus** : toute tentative sur session inactive/expirée/révoquée est refusée `409 CC.REMOTE_SESSION_INACTIVE`, persistée en action `DENIED` (`denial_code`) et auditée `SUPPORT_REMOTE_DENIED` ; la transaction de vue/commande/clôture ne annule pas ces traces (`noRollbackFor = ApiException.class`).
- **Événements de ticket** ajoutés par V16 : `REMOTE_SESSION_OPENED`, `REMOTE_SESSION_ENDED`, `REMOTE_SESSION_REVOKED`, `REMOTE_SESSION_EXPIRED`, `REMOTE_COMMAND_REQUESTED`.
- **Console Support** : section « Console de support distant (L15) » dans le ticket sélectionné — ouverture sous consentement `ALL`, liste des sessions, détail, vues TELEMETRY/REGISTRY/COMMANDS/LICENSE, demande de commande allowlistée, fin/révocation.

### D-L15-04 — Migration V16 additive et traçabilité

- `V16__observability_alerts_and_remote_support.sql` crée `cc_alert_delivery`, `cc_support_remote_session`, `cc_support_remote_action` (index de déduplication/liste, index unique partiel d'idempotence des actions, index par session) et élargit la contrainte d'événements de ticket. Aucune donnée existante modifiée ; retour arrière par restauration de sauvegarde préalable.
- Opérations journalisées : `SUPPORT_REMOTE_SESSION_OPEN`, `SUPPORT_REMOTE_SESSION_END`, `SUPPORT_REMOTE_SESSION_REVOKE`, `SUPPORT_REMOTE_COMMAND`, `ALERT_TEST_SEND` (et `COMMAND_ISSUE` dérivée par commande). Audits : `SUPPORT_REMOTE_SESSION_OPENED|ENDED|REVOKED`, `SUPPORT_REMOTE_VIEWED`, `SUPPORT_REMOTE_COMMAND_REQUESTED`, `SUPPORT_REMOTE_DENIED`, `ALERT_TEST_SENT`.

### D-L15-05 — Configuration et responsabilités propriétaire

- Nouvelles variables : `CC_METRICS_SCRAPE_TOKEN`, `CC_ALERT_WEBHOOK_URL`, `CC_ALERT_WEBHOOK_SECRET`, `CC_ALERT_WEBHOOK_TIMEOUT`, `CC_ALERT_REPEAT_INTERVAL`, `CC_ALERT_RETRY_DELAY`, `CC_ALERT_MAX_ATTEMPTS`, `CC_SUPPORT_REMOTE_SESSION_TTL`, `CC_SUPPORT_REMOTE_SESSION_MAX_TTL` (`.env.example`).
- Restent à la charge du propriétaire : génération et rotation du jeton de scrape, endpoint webhook réel et secret HMAC associé, règle de scrape Prometheus/Grafana et alerting externe, politique de consentement client et de conservation des actions de support ; le coffre de secrets reste soumis à R-12.

## Conséquences

- Les SLO et l'état métier sont exposés à une supervision externe sans ouvrir de session ni publier de secret ; les alertes sortantes sont signées, dédupliquées et tracées jusque dans l'historique des livraisons.
- Le support distant ne dispose d'aucun canal d'exécution arbitraire : il lit les données déjà reçues et ne demande que des commandes allowlistées signées, sous abonnement actif et consentement `ALL` temporaire révocable ; chaque vue, chaque refus et chaque commande sont audités.
- La migration V16 est additive ; la non-régression confirme les chaînes V1–V16 des huit suites Gate 6 existantes.

## Preuves (2026-12-24, bases jetables)

- `tools/gate6/observability-e2e.mjs` : **91/91** — migrations V1–V16 et tables V16 ; scrape sans jeton/mauvais jeton `401`, jeton valide `200 text/plain;version=0.0.4` sans cache, jauges build/métier/SLO, aucun secret exposé ; canaux LOG/WEBHOOK et cadence ; webhook signé HMAC vérifié sur chaque appel, échec `503` journalisé puis relance jusqu'au succès `200` (tentative ≥ 2), charge v1 complète, déduplication sans nouvelle livraison dans l'intervalle ; alerte de test (idempotence, step-up, CSRF, opération et audit uniques, livraison visible) ; configuration désactivée (`404` scrape, canal non configuré, test `409`) ; consentements `TELEMETRY`/`ALL`, préconditions d'ouverture (`400/403/404/409` dont `CC.REMOTE_CONSENT_REQUIRED` et `CC.REMOTE_SUBSCRIPTION_REQUIRED`), session active bornée par le consentement, rejeu idempotent et conflit de seconde session ; vues TELEMETRY/REGISTRY/COMMANDS/LICENSE auditées et actions `ALLOWED` ; commandes `HEALTH_CHECK`/`COLLECT_TELEMETRY` (garde-fous, liste blanche, idempotence, vue COMMANDS, opérations/audits/événements) ; révocation du consentement → session `REVOKED` automatiquement, vue refusée `CC.REMOTE_SESSION_INACTIVE` avec action `DENIED` et audits ; fin/révocation manuelles avec rejeu et conflits.
- Backend : `./mvnw -B test` — 174 tests, 0 échec, 1 skip ; `MetricsService` (jauges enregistrées après injection du registre) et `CommandService.issue` (`noRollbackFor = ApiException` pour préserver les traces de refus dans une transaction englobante) corrigés à la première exécution de la preuve.
- Frontend : `npm run build` vert (console SLO « Canaux d'alerte », console Support « Console de support distant (L15) »).
- Non-régression Gate 6 : voir rapport de lot et [`docs/GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md) (§3).
