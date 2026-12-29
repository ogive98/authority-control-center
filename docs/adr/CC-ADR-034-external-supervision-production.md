# CC-ADR-034 — Supervision externe de production (L24)

- **Statut** : Accepted (owner-delegated, 2026-12-28)
- **Contexte** : la mesure SLO continue (L12) et les manifestes d'exploitation lisent uniquement les requêtes reçues par le service ; un arrêt complet du backend, du frontal ou de l'hôte ne produit aucune requête et n'est donc pas décompté comme indisponibilité (R-23). Par ailleurs, le point de scrape, les alertes et les sorties d'observabilité ne doivent exposer aucun secret ni URL de sonde paramétrée (R-25).
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte et choix de périmètre

- La tranche est livrée dans le Control Center (sonde hors processus, unités systemd, backend, console, contrat, preuves Gate 6, runbook), sans modifier `authority-pro` ni le legacy.
- **Aucune migration** : la chaîne Flyway reste à **V1–V19** au lot L24 (portée à **V1–V20** par le lot L26, CC-ADR-036, table `cc_agent_certificate`, puis à **V1–V21** par le lot L27, CC-ADR-037, tables `cc_billing_credit_note`/`cc_billing_reminder` et colonne `cgv_version`). Les relevés de sonde sont des fichiers JSON non secrets `external-probe-<stamp>-<pid>.json` déposés dans `CC_EXTERNAL_STATUS_DIR` (repli `CC_SLO_STATUS_DIR`), lus à la demande par le backend.
- **Sonde sur un hôte distinct recommandé** : le script fourni peut s'exécuter sur l'hôte de production via systemd, mais une interruption complète de l'hôte impose de déployer la sonde ailleurs (autre hôte, sonde réseau/promoteur externe) ou de s'appuyer sur un service de chien de garde externe ; le choix de l'hébergement et le réseau restent à la charge du propriétaire.

## Décisions

### D-L24-01 — Sonde externe hors processus `cc-external-probe.sh`

- Script bash `tools/supervision/cc-external-probe.sh` (`set -uo pipefail`, `umask 077`) exécutable par systemd ou cron, sans dépendance à la JVM.
- Variables : `CC_EXTERNAL_PROBE_URL` (défaut `http://127.0.0.1:8081/control/v1/health`, `http(s)://` obligatoire), `CC_EXTERNAL_STATUS_DIR` (repli `CC_SLO_STATUS_DIR`), `CC_EXTERNAL_PROBE_ID` (défaut `default`, `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`), `CC_EXTERNAL_PROBE_TIMEOUT_SECONDS` (1–60, défaut 5), `CC_EXTERNAL_PROBE_EXPECTED_STATUS` (100–599, défaut 200), `CC_EXTERNAL_PROBE_KEEP_COUNT` (≥ 1, défaut 2880), `CC_EXTERNAL_HEARTBEAT_URL` optionnel (`http(s)://`).
- Requête HTTP `curl` avec délai maximal et mesure de latence ; `curl` code 28 → `TIMEOUT`, codes 5/6/7 → `CONNECTION_FAILED`, autre échec → `CURL_FAILED` ; statut HTTP différent du statut attendu → `HTTP_STATUS` avec `httpStatus` renseigné.
- **Cible nettoyée** : suppression des identifiants (`user@`), de la requête (`?…`) et du fragment (`#…`) avant journalisation ou persistance ; la requête et ses éventuels secrets ne sont jamais écrits dans le manifeste ni dans les sorties.
- **Chien de garde** : `CC_EXTERNAL_HEARTBEAT_URL` n'est pingué que lorsque la sonde est `UP` (`heartbeatStatus=OK|FAILED`) ; sur `DOWN`, aucun appel n'est effectué (`SKIPPED`) ; sans URL, `DISABLED`. L'URL complète du chien de garde (chemin, jeton) n'est jamais journalisée ni persistée.
- **Manifeste non secret** `external-probe-<stamp>-<pid>.json` : `runId`, `probeId`, `checkedAt`, `finishedAt`, `status` (`UP|DOWN`), `httpStatus`, `latencyMs`, `errorCode`, `target` (nettoyée), `heartbeatStatus` (`OK|FAILED|SKIPPED|DISABLED`) ; écriture atomique (fichier temporaire même répertoire, `chmod 600`, `mv -f`).
- **Rétention** : conservation des `CC_EXTERNAL_PROBE_KEEP_COUNT` fichiers `external-probe-*.json` les plus récents (tri des noms, suppression des plus anciens au-delà).
- **Codes de sortie** : `0` sonde exécutée (`EXTERNAL_PROBE_UP …` ou `EXTERNAL_PROBE_DOWN …`, même en cas de cible indisponible) ; `2` échec de configuration ou d'écriture (`EXTERNAL_PROBE_FAILED code=… exit=2`) avec `STATUS_DIR_MISSING`, `PROBE_ID_INVALID`, `TIMEOUT_INVALID`, `EXPECTED_STATUS_INVALID`, `KEEP_COUNT_INVALID`, `INVALID_TARGET`, `INVALID_HEARTBEAT_URL`, `STATUS_DIR_UNWRITABLE`, `MANIFEST_WRITE_FAILED`.

### D-L24-02 — Unités systemd

- `tools/supervision/systemd/cc-external-probe.service` : `Type=oneshot`, `User=authority-cc`, `Group=authority-cc`, `WorkingDirectory=/opt/authority-control-center`, `EnvironmentFile=/etc/authority-cc/external-probe.env`, `ExecStart=/opt/authority-control-center/tools/supervision/cc-external-probe.sh`, `UMask=0077`, `Nice=5`, `NoNewPrivileges=true`, `PrivateTmp=true`, `ProtectHome=true`, `ProtectSystem=full`, `ReadWritePaths=/var/lib/authority-cc/ops-status`.
- `tools/supervision/systemd/cc-external-probe.timer` : `OnCalendar=*-*-* *:*:00`, `AccuracySec=5s`, `Persistent=false`, `Unit=cc-external-probe.service`, `WantedBy=timers.target`.
- `tools/supervision/systemd/probe.env.example` documente les variables sans secret avec une URL d'exemple `.invalid` et un chien de garde commenté.

### D-L24-03 — Lecture des relevés et API lecture seule

- `OpsStatusReader.externalProbes(now, maxAge, required)` lit au plus 2 880 fichiers `external-probe-*.json` valides, triés par `checkedAt` décroissant puis `runId` décroissant ; les manifestes mal formés, de date invalide ou de statut inconnu sont ignorés.
- Sémantique : répertoire vide → `configured=false`, `NOT_CONFIGURED` ; aucun relevé valide et `required=true` → `configured=true`, `MISSING` ; aucun relevé valide et `required=false` → `configured=false`, `NOT_CONFIGURED` (compatibilité avec les installations qui configurent `CC_SLO_STATUS_DIR` sans sonde externe) ; avec relevés : dernier `DOWN` → `DOWN`, sinon âge > âge max → `STALE`, sinon `UP`.
- Agrégats : compteurs `probes24h`/`up24h`/`down24h` sur les relevés valides des dernières 24 h, `availabilityPercent24h = round2(up24h × 100 / probes24h)` (null si aucun relevé), `consecutiveFailures` = série de `DOWN` en tête des relevés les plus récents, `recent` ≤ 20, `stale` booléen.
- Configuration : `cc.slo.external-max-age` / `CC_EXTERNAL_PROBE_MAX_AGE` (défaut `PT5M`), `cc.slo.external-required` / `CC_EXTERNAL_SUPERVISION_REQUIRED` (défaut `false`).
- API : `GET /control/v1/operator/external-supervision/status` (session opérateur, `OperatorGuard.requireRead`, lecture seule, aucune écriture d'audit) expose `ExternalSupervisionStatus` et les `ExternalProbe` récents sans secret ni requête.

### D-L24-04 — Alertes SLO et métriques Prometheus

- `SloService` ajoute, lorsque la supervision externe est configurée :
  - `SLO_EXTERNAL_PROBE_MISSING` (WARN, `OPS`, cible `external-probe`) si état `MISSING` ;
  - `SLO_EXTERNAL_PROBE_DOWN` (CRITICAL, `OPS`, cible `external-probe`) si état `DOWN`, message incluant `errorCode` ou le statut HTTP ;
  - `SLO_EXTERNAL_PROBE_STALE` (WARN, `OPS`, cible `external-probe`) si état `STALE`, message incluant l'âge maximal en secondes.
- `MetricsService` expose les jauges `cc_slo_external_probe_up` (1 si `UP`, 0 si `DOWN|STALE|MISSING`, NaN non configuré), `cc_slo_external_availability_percent` et `cc_slo_external_probe_age_seconds` (NaN si indisponible), sans URL ni secret.

### D-L24-05 — Console, contrats et documentation

- Page **SLO** : carte en lecture seule « Supervision externe » (état, mode configuré/requis, âge max, relevés 24 h, disponibilité externe, échecs consécutifs, dernier relevé, tableau des 20 relevés récents), rechargée avec la page ; libellés `UP`→En ligne, `DOWN`→Hors ligne, `STALE`→Périmé.
- OpenAPI passe en `0.24.0-draft` : route `GET /operator/external-supervision/status` (session opérateur), schémas `ExternalProbe`, `ExternalSupervisionStatus`, codes d'alerte ajoutés à `SloAlert`. `CONTRACTS-CONTROL-V1.md` (§3.23), blueprint architecture/modèle de données/menaces (`T-44`), registre des risques (`R-23`, `R-25`), plan des lots, Gate 6, runbook `docs/runbooks/EXTERNAL-SUPERVISION.md` et `.env.example`.
- **Hors périmètre / propriétaire** : déploiement de la sonde sur un hôte distinct ou un service externe, chien de garde externe (service de dead-man), URL publique HTTPS/proxy/pare-feu, collecte Prometheus/Grafana et règles d'alerte externes, supervision de bout en bout sur les données de production.

## Conséquences

- Un arrêt complet du service ou une panne de la sonde est visible par `DOWN`, `STALE` ou `MISSING` avec alertes SLO et jauges Prometheus, sans dépendre du trafic reçu par le backend.
- Les URLs complètes, requêtes et jetons de chien de garde ne sont ni journalisés ni persistés ; la sonde s'exécute avec un utilisateur dédié et un durcissement systemd.
- La chaîne Flyway reste à V1–V19 au lot L24 (V1–V20 depuis L26, CC-ADR-036 ; V1–V21 depuis L27, CC-ADR-037) ; les suites Gate 6 existantes restent compatibles grâce au mode requis désactivé par défaut.

## Preuves (2026-12-28, base jetable `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/external-supervision-e2e.mjs` : **60/60** (exit 0, base `authority_cc_gate6_external`) — migrations V1–V19 sans V20 ; refus anonyme 401 ; état initial requis `MISSING` et alerte WARN sans audit ; gardes de configuration de la sonde (sortie 2) ; unités systemd, script et documentation alignés ; sonde réelle `UP` avec chien de garde pingué une fois et URL secrète absente des sorties, manifestes, API et métriques ; sonde réelle `DOWN` contre port fermé (aucun chien de garde, alerte CRITICAL, disponibilité 50 %, sonde 0) ; agrégats 33,33 %/2 échecs consécutifs/ordre récent ; relevé périmé `STALE` et alerte WARN ; retrait → `MISSING` ; manifestes mal formés ou de statut inconnu ignorés ; mode optionnel `NOT_CONFIGURED` sans alerte ni valeur métrique ; absence de fuite de requête ou de jeton.
- Backend : `./mvnw -B test` — **231 tests**, 0 échec, 0 erreur, 1 skip (`OpsStatusReaderTest` étendu aux relevés externes).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.24.0-draft` validé avec PyYAML.
- Non-régression Gate 6 : dix-sept suites existantes toutes vertes — (`e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42, `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46, `audit-anchor-e2e` 55/55, `secret-vault-e2e` 58/58, `backup-pra-e2e` 60/60) ; retour arrière V18 → V19 : `tools/gate6/restore-rollback-test.mjs` **20/20**, RTO 21 375 ms.
- Voir aussi [`PLAN-LOTS.md`](../PLAN-LOTS.md), [`runbooks/EXTERNAL-SUPERVISION.md`](../runbooks/EXTERNAL-SUPERVISION.md) et [`hardening/SLO-SLI.md`](../hardening/SLO-SLI.md).
