# SLO / SLI — Control Center (Gate 6)

- **Date d'approbation** : 2026-12-19 (cibles proposées, approuvées par le propriétaire — CC-ADR-016, D-L10-07)
- **Périmètre** : service Control Center en production (API `/control/v1`, console opérateur), pour toutes les éditions AUTHORITY.
- **Statut** : cibles retenues ; **mesure continue active depuis le lot L12 (2026-12-23, CC-ADR-022) et exposée au scrape Prometheus avec canaux d'alerte depuis le lot L15 (2026-12-24, CC-ADR-025)** — échantillonnage du trafic, agrégats par minute (`cc_slo_minute`, V13), API `GET /control/v1/operator/slo/overview`, console **SLO** et alertes journalisées. Les mesures ponctuelles restent valables ([`LOAD-TEST.md`](LOAD-TEST.md), [`RESTORE-AND-ROLLBACK-TEST.md`](RESTORE-AND-ROLLBACK-TEST.md)).

## 1. Indicateurs (SLI)

| SLI | Définition | Mesure actuelle |
|---|---|---|
| Disponibilité | Part du temps où `GET /control/v1/health` répond `200` | Mesure continue L12 (échantillonnage santé) + contrôle de santé de l'hôte ou du proxy |
| Latence de connexion opérateur | Durée de `POST /control/v1/operator/auth/login` (mot de passe correct) | Mesure continue L12 + `tools/gate6/load.mjs`, scénario `login` |
| Latence de battement signé | Durée de `POST /control/v1/installations/heartbeat` (signature Ed25519 valide) | Mesure continue L12 + `tools/gate6/load.mjs`, scénario `heartbeat` |
| Latence de retrait de licence | Durée de `GET /control/v1/installations/current/license` (signature Ed25519 valide) | Mesure continue L12 + `tools/gate6/load.mjs`, scénario `license` |
| Fraîcheur de sauvegarde | Âge de la dernière sauvegarde dont l'empreinte est vérifiée | Manifeste `cc-backup-*.json` dans `CC_SLO_STATUS_DIR` + journal de `tools/backup/cc-backup.sh` |
| Durée de restauration | Temps entre le début d'une restauration et un service qui authentifie et sert une licence identique | Manifeste `restore-*.json` dans `CC_SLO_STATUS_DIR` + `tools/gate6/restore-rollback-test.mjs` |

## 2. Objectifs (SLO)

| Service | Indicateur | Cible |
|---|---|---|
| API Control Center | Disponibilité mensuelle | ≥ 99,5 % du mois (environ 3 h 39 min d'indisponibilité autorisée) |
| Connexion opérateur | p95 | < 2 s |
| Battement signé (agent) | p95 | < 500 ms |
| Retrait de licence (agent) | p95 | < 300 ms |
| Sauvegarde | Fréquence | quotidienne (perte de données maximale : 24 h) |
| Restauration | Délai | < 4 h |

### Conditions de mesure des latences

- Les cibles de latence s'appliquent à la **charge nominale : 10 requêtes simultanées au plus par type de requête**, mesurées côté client, réseau local, base PostgreSQL dédiée.
- La chaîne d'audit impose un ordre total aux écritures auditées (verrou adviser de transaction). Au-delà de la charge nominale, les requêtes attendent leur tour : la latence augmente sans erreur. Voir [`LOAD-TEST.md`](LOAD-TEST.md).
- La connexion opérateur inclut le hachage du mot de passe (BCrypt, coût 12) ; c'est le scénario le plus coûteux du service.

## 3. Budgets d'erreur et conduite à tenir

| SLO | Budget sur 28 jours | En cas de dépassement |
|---|---|---|
| Disponibilité 99,5 % | 3 h 21 min | Incident ; analyse dans [`../runbooks/INCIDENT-RESPONSE.md`](../runbooks/INCIDENT-RESPONSE.md) |
| Latences | 5 % des requêtes au-delà de la cible, sur un test de charge nominal | Reprise du test de charge ; si la cible reste dépassée à charge nominale, incident de performance |
| Sauvegarde quotidienne | 1 sauvegarde manquante | Sauvegarde immédiate, puis vérification de l'ordonnanceur |
| Restauration | Aucun exercice de plus de 90 jours | Nouvel exercice de restauration et de retour arrière |

## 4. Résultats de référence (2026-12-19) et rejeu post-remédiation (2026-12-22)

Mesures sur le poste de développement (12 processeurs, 8 Go de mémoire, générateur de charge, serveur et base sur la même machine) — [`LOAD-TEST.md`](LOAD-TEST.md) :

| Indicateur | Référence 2026-12-19 (10 simultanées) | Rejeu 2026-12-22 (10 simultanées) | Cible |
|---|---|---|---|
| Connexion opérateur p95 | 437 ms | 651 ms | < 2 s |
| Battement signé p95 | 180 ms | 282 ms | < 500 ms |
| Retrait de licence p95 | 48 ms | 72 ms | < 300 ms |
| Erreurs | 0 | 0 | 0 |
| Restauration et retour arrière | 15 s | 18 s | < 4 h |

Les deux rejeux respectent les cibles ; la variance entre rejeux est liée au poste local partagé. Le rejeu 2026-12-22 est postérieur à la remédiation CC-ADR-020 (Spring Boot 4.1.4, Angular paresseux 22.3.4, PostgreSQL 16.16, projections SQL explicites, limites mémoire). Voir [`REMEDIATION-2026-12-22.md`](REMEDIATION-2026-12-22.md) et [`RESTORE-AND-ROLLBACK-TEST.md`](RESTORE-AND-ROLLBACK-TEST.md).

La première mesure en production devra être refaite depuis l'extérieur, à charge nominale, pour confirmer ces valeurs.

## 5. Mesure continue (lot L12, CC-ADR-022)

- **Échantillonnage** : filtre servlet sur les 4 routes SLI (`GET /control/v1/health`, `POST /control/v1/operator/auth/login`, `POST /control/v1/installations/heartbeat`, `GET /control/v1/installations/current/license`). 2xx = succès mesuré ; 5xx et 429 = erreur ; autres 4xx ignorés.
- **Stockage** : accumulateurs en mémoire par minute (`SloRecorder`), vidés en upsert additif vers `cc_slo_minute` toutes les `CC_SLO_FLUSH_INTERVAL_MS` (défaut 30 s), rétention `CC_SLO_RETENTION_DAYS` (défaut 35 jours). Histogramme à bornes `{50, 100, 200, 300, 500, 1000, 2000, 5000, 10000}` ms + `le_inf` ; percentiles **conservateurs** (borne supérieure du bucket, minimum 50 ms pour toute mesure ≤ 50 ms). Un percentile conservateur ne sous-estime jamais la latence.
- **API** : `GET /control/v1/operator/slo/overview?window=1h|24h|7d|28d` (défaut `24h`, fenêtre inconnue `400 CC.VALIDATION_FAILED`), session opérateur (`read`). Pas d'agrégation : 1 min (1 h), 10 min (24 h), 1 h (7 j), 6 h (28 j). Budget d'erreur 28 jours calculé depuis la cible (`201,6 min` à 99,5 %).
- **Statuts et seuils** : disponibilité `BREACH` sous la cible, `WARN` si budget d'erreur restant < 25 % ; latence `BREACH` au-delà de la cible p95, `WARN` au-delà de 80 % de la cible ; sauvegarde `WARN` > 24 h, `BREACH` > 48 h ; restauration `WARN` > 90 jours ou > 4 h.
- **Alertes** : `SLO_NO_DATA` (aucune sonde santé depuis 10 min), `SLO_AVAILABILITY_BREACH` (CRITICAL), `SLO_AVAILABILITY_BUDGET_LOW`, `SLO_LATENCY_BREACH`, `SLO_BACKUP_MISSING`, `SLO_BACKUP_STALE` (WARN/CRITICAL), `SLO_RESTORE_NOT_MEASURED` (INFO), `SLO_RESTORE_STALE`, `SLO_RESTORE_SLOW`, depuis L23 `SLO_BACKUP_RUN_FAILED` (CRITICAL, code d'erreur du dernier manifeste) et `SLO_BACKUP_RUN_LOCKED` (WARN), et depuis L24 `SLO_EXTERNAL_PROBE_MISSING` (WARN), `SLO_EXTERNAL_PROBE_DOWN` (CRITICAL, code d'erreur ou statut HTTP) et `SLO_EXTERNAL_PROBE_STALE` (WARN). `SloAlertMonitor` journalise `SLO_ALERT <CODE> <sujet> <message>` à chaque changement (ERROR si CRITICAL) sans attendre la console, et `SLO_ALERTS_CLEARED` à la disparition.
- **Manifestes d'exploitation** : `CC_SLO_STATUS_DIR` (répertoire local optionnel, fichiers JSON non secrets) ; `tools/backup/cc-backup.sh` y dépose `cc-backup-<stamp>.json`, `tools/backup/cc-backup-scheduled.sh` y dépose `backup-run-<stamp>-<pid>.json` (`OK|FAILED|LOCKED`, code d'erreur, archive, empreinte, rétention), `tools/backup/cc-restore.sh` y dépose `restore-<stamp>.json` ; `tools/supervision/cc-external-probe.sh` dépose `external-probe-<stamp>-<pid>.json` dans `CC_EXTERNAL_STATUS_DIR` (repli `CC_SLO_STATUS_DIR`). Non configuré = `NOT_CONFIGURED`, aucune alerte (l'absence de relevé externe sans mode requis reste `NOT_CONFIGURED`).
- **PRA (L23, CC-ADR-033)** : `GET /control/v1/operator/pra/status` (session opérateur, lecture seule, aucun audit écrit) synthétise l'état `NOT_CONFIGURED|DEGRADED|OK|FAILED`, le plan (RPO 24 h, RTO 14 400 s, exercice de restauration ≤ 90 jours), les contrôles `BACKUP_FRESHNESS`, `SCHEDULED_BACKUP`, `RESTORE_DRILL` et les dix dernières exécutions planifiées (tri `startedAt` puis `runId` décroissants).
- **Supervision externe (L24, CC-ADR-034)** : sonde hors processus `tools/supervision/cc-external-probe.sh` (unités systemd `cc-external-probe.service`/`cc-external-probe.timer`, exemple `probe.env.example`), manifestes non secrets `external-probe-*.json`, `GET /control/v1/operator/external-supervision/status` (session opérateur, lecture seule, aucun audit) — états `NOT_CONFIGURED|MISSING|UP|DOWN|STALE`, âge max `CC_EXTERNAL_PROBE_MAX_AGE` (défaut `PT5M`), mode requis `CC_EXTERNAL_SUPERVISION_REQUIRED` (défaut `false`), disponibilité 24 h, échecs consécutifs et 20 relevés récents ; cible nettoyée et chien de garde optionnel jamais journalisé.
- **Console** : route `/slo` (page paresseuse) — cartes KPI, carte « Plan de reprise (PRA) », carte « Supervision externe », alertes, séries de disponibilité et p95 par endpoint, détail des latences.
- **Configuration** : `CC_SLO_FLUSH_INTERVAL_MS`, `CC_SLO_EVALUATE_INTERVAL_MS`, `CC_SLO_EVALUATE_INITIAL_DELAY_MS`, `CC_SLO_STATUS_DIR`, `CC_SLO_RETENTION_DAYS`, `CC_SLO_AVAILABILITY_TARGET`, `CC_SLO_LOGIN_P95_MS`, `CC_SLO_HEARTBEAT_P95_MS`, `CC_SLO_LICENSE_P95_MS`, `CC_SLO_BACKUP_MAX_AGE_HOURS`, `CC_SLO_RESTORE_MAX_AGE_DAYS`, `CC_EXTERNAL_STATUS_DIR`, `CC_EXTERNAL_PROBE_URL`, `CC_EXTERNAL_PROBE_ID`, `CC_EXTERNAL_PROBE_TIMEOUT_SECONDS`, `CC_EXTERNAL_PROBE_EXPECTED_STATUS`, `CC_EXTERNAL_PROBE_KEEP_COUNT`, `CC_EXTERNAL_HEARTBEAT_URL`, `CC_EXTERNAL_PROBE_MAX_AGE`, `CC_EXTERNAL_SUPERVISION_REQUIRED`.
- **Limite connue** : la disponibilité interne est celle des requêtes **reçues** par le service ; un arrêt complet est détecté par `SLO_NO_DATA` (WARN) mais n'est pas décompté comme indisponibilité. Depuis L24, la sonde externe fournie couvre ce cas (`DOWN`/`STALE`/`MISSING`) ; son déploiement sur un hôte distinct, un chien de garde hébergé hors de l'hôte supervisé, une URL publique HTTPS/proxy et la collecte Prometheus/Grafana restent à la charge du propriétaire (R-23, R-25).
- **Preuve** : `tools/gate6/slo-e2e.mjs` (46 contrôles sur 46, base jetable) ; PRA et exécutions planifiées : `tools/gate6/backup-pra-e2e.mjs` (60/60, base jetable) ; supervision externe : `tools/gate6/external-supervision-e2e.mjs` (60/60, base jetable).

## 6. Observabilité Prometheus, canaux d'alerte et support distant (lot L15, CC-ADR-025)

- **Scrape Prometheus** : `GET /control/v1/metrics/prometheus` hors Actuator (Actuator reste limité à `health,info`). `CC_METRICS_SCRAPE_TOKEN` vide → `404 CC.NOT_FOUND` ; `Authorization: Bearer <jeton>` absent ou incorrect → `401 CC.UNAUTHORIZED` (comparaison en temps constant). Succès → `200`, `Content-Type: text/plain; version=0.0.4; charset=utf-8`, `Cache-Control: no-store`. Jauges (noms Prometheus snake_case) : `cc_business_customers_active`, `cc_business_instances_active`, `cc_business_installations_active`, `cc_business_licenses_issued`, `cc_business_licenses_revoked`, `cc_business_subscriptions_active`, `cc_business_invoices_open`, `cc_business_tickets_open`, `cc_business_portal_accounts_active`, `cc_business_oidc_clients_active`, `cc_business_approvals_pending`, `cc_business_alert_deliveries_failed`, `cc_build_info{version}`, `cc_slo_availability_percent`, `cc_slo_requests{endpoint}`, `cc_slo_errors{endpoint}`, `cc_slo_p95_ms{endpoint}`, `cc_slo_external_probe_up`, `cc_slo_external_availability_percent`, `cc_slo_external_probe_age_seconds`. Aucun secret, aucune URL de sonde ni identité nominative ; `http.server.requests` désactivé.
- **Canaux d'alerte** : `LOG` toujours actif ; `WEBHOOK` actif si `CC_ALERT_WEBHOOK_URL` et `CC_ALERT_WEBHOOK_SECRET` sont fournis. `SloAlertMonitor` transmet les alertes `WARN|CRITICAL` (hors `INFO`) ; clé de déduplication `code:subjectId:severity`, relance après `CC_ALERT_RETRY_DELAY` jusqu'à `CC_ALERT_MAX_ATTEMPTS`, pas de nouvelle livraison avant `CC_ALERT_REPEAT_INTERVAL`. Chaque tentative `SENT|FAILED` est historisée dans `cc_alert_delivery` (sans secret) et consultable via `GET /control/v1/operator/alerts/deliveries`.
- **Webhook signé** : `POST` JSON de charge v1 `{version:1, source:"authority-control-center", code, severity, subjectType, subjectId, subjectLabel, message, observedAt}`, en-têtes `X-CC-Signature: sha256=<hex(HMAC-SHA256(secret, timestamp + "." + corps brut))>`, `X-CC-Timestamp`, `X-CC-Alert-Id` ; timeout `CC_ALERT_WEBHOOK_TIMEOUT`.
- **Console SLO** : état des canaux, envoi d'une alerte de test (session, CSRF, step-up, motif, `Idempotency-Key` ; opération `ALERT_TEST_SEND`, audit `ALERT_TEST_SENT`, alerte `ALERT_TEST` `INFO`), historique des livraisons.
- **Support distant (console Support)** : session ouverte sous abonnement actif et consentement `ALL` temporaire, vues TELEMETRY/REGISTRY/COMMANDS/LICENSE auditées (`SUPPORT_REMOTE_VIEWED`), commandes allowlistées signées (`HEALTH_CHECK`, `SYNC_NOW`, `COLLECT_TELEMETRY`), fin/révocation, révocation automatique à la révocation du consentement, refus persistés `DENIED` + audit `SUPPORT_REMOTE_DENIED`. Aucune exécution de shell, aucune donnée ERP, aucune base cliente ; aucune métrique Prometheus n'expose le détail des sessions ou des secrets.
- **Configuration** : `CC_METRICS_SCRAPE_TOKEN`, `CC_ALERT_WEBHOOK_URL`, `CC_ALERT_WEBHOOK_SECRET`, `CC_ALERT_WEBHOOK_TIMEOUT`, `CC_ALERT_REPEAT_INTERVAL`, `CC_ALERT_RETRY_DELAY`, `CC_ALERT_MAX_ATTEMPTS`, `CC_SUPPORT_REMOTE_SESSION_TTL`, `CC_SUPPORT_REMOTE_SESSION_MAX_TTL`.
- **Limite connue** : sans jeton de scrape fourni, le point de scrape reste désactivé (`404`) ; la supervision Prometheus/Grafana, la rotation du jeton et du secret HMAC, et la politique de consentement client restent à la charge du propriétaire (R-25).
- **Preuve** : `tools/gate6/observability-e2e.mjs` (91 contrôles sur 91, base jetable, migration V16) — scrape protégé, jauges métier/SLO, webhook échoué puis relancé et vérifié HMAC, déduplication, alerte de test et idempotence, préconditions et refus du support distant, vues/commandes/fin/révocation et audits.
