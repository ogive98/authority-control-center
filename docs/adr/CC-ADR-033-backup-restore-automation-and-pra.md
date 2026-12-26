# CC-ADR-033 — Sauvegarde/restauration automatisées et plan de reprise (L23)

- **Statut** : Accepted (owner-delegated, 2026-12-26)
- **Contexte** : les scripts `cc-backup.sh` et `cc-restore.sh` existent et sont prouvés manuellement sur base jetable, mais aucune enveloppe planifiée ne les orchestre (verrou, contrôle d'intégrité, rétention, manifestes d'exécution), l'API SLO ne lit aucun manifeste d'exécution planifiée, et aucun plan de reprise (PRA) n'est exposé à l'opérateur. Le registre des risques R-13 suit l'absence de sauvegarde/restauration automatisées prouvées.
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte et choix de périmètre

- La tranche est livrée dans le Control Center (scripts d'exploitation, unités systemd, backend, console, contrat, preuves Gate 6, runbook PRA), sans modifier `authority-pro` ni le legacy.
- **Aucune migration** : la chaîne Flyway reste à **V1–V19**. Les manifestes de sauvegarde, d'exécution planifiée et de restauration sont des fichiers JSON non secrets déposés dans `CC_SLO_STATUS_DIR`, lus à la demande par le backend.
- **Pas de sauvegarde hors site ni WORM/HSM intégrée** : le transport chiffré hors site, la conservation immuable et la planification sur l'hôte de production restent à la charge du propriétaire ; l'exercice de reprise sur les données réelles avant ouverture reste requis.

## Décisions

### D-L23-01 — Enveloppe de sauvegarde planifiée `cc-backup-scheduled.sh`

- Wrapper non interactif de `tools/backup/cc-backup.sh` : variables `CC_BACKUP_DIR`, `CC_BACKUP_PASSPHRASE_FILE` (ou `CC_BACKUP_PASSPHRASE`), `CC_DB_NAME`, `CC_SLO_STATUS_DIR`, `CC_BACKUP_KEEP_COUNT` (défaut 14), `CC_BACKUP_KEEP_DAYS` (défaut 30), `CC_BACKUP_PRUNE_ENABLED` (défaut `true`) ; variables PostgreSQL `PG*`/`CC_PG_*` héritées.
- Phrase secrète : fichier prioritaire lu en supprimant les fins de ligne CR/LF, ou variable ; fichier absent/illisible (`PASSPHRASE_FILE_MISSING`), phrase absente ou inférieure à 12 caractères (`PASSPHRASE_TOO_SHORT`) → échec sans archive.
- **Verrou d'exclusion** : répertoire `<backup_dir>/.cc-backup.lock` créé atomiquement ; si déjà détenu, l'exécution est classée `LOCKED` (code de sortie 3) sans nouvelle archive ni manifeste d'archive, le verrou existant n'est pas supprimé.
- **Intégrité** : après génération, l'enveloppe vérifie le fichier `.sha256` (échec `CHECKSUM_MISMATCH`) et relit le manifeste d'archive (`cc-backup-*.json` : `createdAt`, `file`, `schemaVersion`, `auditHeadSequence`).
- **Rétention** : seules les archives complètes (`.pgpa` + `.sha256` + manifeste) antérieures au-delà de `CC_BACKUP_KEEP_COUNT` ou plus vieilles que `CC_BACKUP_KEEP_DAYS` jours sont supprimées (`KEEP_DAYS=0` désactive le critère d'âge) ; les archives récentes sont conservées, compteurs `retainedArchives`/`prunedArchives` dans le manifeste d'exécution.
- **Manifeste d'exécution non secret** `backup-run-<stamp>-<pid>.json` : `runId`, `startedAt`, `finishedAt`, `status` (`OK|FAILED|LOCKED`), `exitCode`, `errorCode`, `archiveFile`, `sha256`, `sizeBytes`, `schemaVersion`, `auditHeadSequence`, `durationMs`, `checksumVerified`, `retainedArchives`, `prunedArchives`, `database` — jamais la phrase secrète ni son chemin.
- Sorties stables : `BACKUP_RUN_OK run=… archive=… sha256=… schema=… auditHead=… retained=… pruned=…` (exit 0), `BACKUP_RUN_FAILED code=… exit=2`, `BACKUP_RUN_LOCKED code=LOCKED exit=3`.

### D-L23-02 — Unités systemd et restauration par fichier de phrase secrète

- `tools/backup/systemd/cc-backup.service` : `Type=oneshot`, `User=authority-cc`, `WorkingDirectory=/opt/authority-control-center`, `EnvironmentFile=/etc/authority-cc/backup.env`, `ExecStart=/opt/authority-control-center/tools/backup/cc-backup-scheduled.sh`, `UMask=0077`, `Nice=10`, `NoNewPrivileges=true`, `PrivateTmp=true`, `ProtectHome=true`, `ProtectSystem=full`, `ReadWritePaths=/var/backups/authority-cc /var/lib/authority-cc/ops-status`.
- `tools/backup/systemd/cc-backup.timer` : `OnCalendar=*-*-* 02:30:00 UTC`, `Persistent=true`, `RandomizedDelaySec=5m`, `Unit=cc-backup.service`, `WantedBy=timers.target`.
- `tools/backup/systemd/backup.env.example` documente les variables d'environnement sans secret (phrase dans un fichier séparé `backup.passphrase` en mode 0600).
- `cc-restore.sh` accepte `CC_BACKUP_PASSPHRASE_FILE` (lecture avec suppression CR/LF) avant la validation existante de `CC_BACKUP_PASSPHRASE` ; les contrôles existants restent inchangés : refus d'une base cible non vide (`REFUSED`), vérification `CHECKSUM_OK`, manifeste `restore-*.json` (`completedAt`, `durationSeconds`, `database`, `file`), ancrage de la tête d'audit (`AUDIT_HEAD_ANCHORED`).

### D-L23-03 — Lecture des exécutions planifiées et API PRA

- `OpsStatusReader.backupRuns()` lit au plus 200 fichiers `backup-run-*.json` valides (`status` ∈ `OK|FAILED|LOCKED`, `startedAt` ISO), trie par `startedAt` décroissant puis `runId` décroissant, et renvoie `BackupRunSummary(configured, status NOT_CONFIGURED|MISSING|OK|FAILED|LOCKED, totalRuns, latest, recent ≤ 10)`. Les manifestes mal formés ou de statut inconnu sont ignorés.
- `PraService` (contexte `pra`, lecture seule) synthétise `GET /control/v1/operator/pra/status` (session opérateur, `OperatorGuard.requireRead`, aucun audit écrit à la lecture) :
  - `plan` : RPO 24 h (`backupMaxAgeHours`), RTO 14 400 s (4 h, `RESTORE_MAX_DURATION_SECONDS`), âge maximal d'exercice de restauration 90 jours (`restoreMaxAgeDays`).
  - `checks` : `BACKUP_FRESHNESS` (mappage statut sauvegarde `OK`→`OK`, `WARN|MISSING|NOT_CONFIGURED`→`WARN`, `BREACH`→`FAILED`), `SCHEDULED_BACKUP` (`OK`→`OK`, `MISSING|LOCKED|NOT_CONFIGURED`→`WARN`, `FAILED`→`FAILED` avec code d'erreur), `RESTORE_DRILL` (`OK`→`OK`, `WARN|MISSING|NOT_CONFIGURED`→`WARN`, `BREACH`→`FAILED`).
  - `state` : `NOT_CONFIGURED` si le répertoire de statut n'est pas configuré ; `FAILED` si au moins un contrôle `FAILED` ; `DEGRADED` si au moins un `WARN` ; `OK` sinon.

### D-L23-04 — Alertes SLO d'exécution planifiée

- `SloService` ajoute, lorsque `backupRuns.configured()` :
  - `SLO_BACKUP_RUN_FAILED` (CRITICAL, `OPS`, cible `backup-run`) si le dernier statut est `FAILED`, message incluant le `errorCode` ;
  - `SLO_BACKUP_RUN_LOCKED` (WARN, `OPS`, cible `backup-run`) si le dernier statut est `LOCKED`.
- Les alertes existantes (`SLO_BACKUP_MISSING`, `SLO_BACKUP_STALE`, `SLO_RESTORE_NOT_MEASURED`, `SLO_RESTORE_STALE`, `SLO_RESTORE_SLOW`) sont conservées.

### D-L23-05 — Console opérateur, contrats et documentation

- Page **SLO** : carte en lecture seule « Plan de reprise (PRA) » (état, cibles RPO/RTO/âge maximal, contrôles, dernière exécution, dix dernières exécutions), rechargée avec la page ; libellés `FAILED`→Échec, `DEGRADED`→Dégradé, `LOCKED`→Verrouillé.
- OpenAPI passe en `0.23.0-draft` : route `GET /operator/pra/status` (session opérateur, lecture), schémas `PraPlan`, `PraCheck`, `PraBackupRun`, `PraStatus`. `CONTRACTS-CONTROL-V1.md` (nouveau §3.22), blueprint architecture/modèle de données/menaces (`T-43`), registre des risques (`R-13`), plan des lots, Gate 6, runbook `docs/runbooks/BACKUP-RESTORE.md` et `.env.example`.
- **Hors périmètre / propriétaire** : planification sur l'hôte de production, transport hors site, conservation WORM/HSM, supervision externe de l'absence de sauvegarde, restitution des fichiers de secrets, exercice PRA sur les données de production avant ouverture.

## Conséquences

- La sauvegarde quotidienne est planifiable par systemd avec verrou, contrôle d'intégrité, rétention par nombre et par âge, manifeste non secret et codes de sortie stables.
- L'opérateur et les alertes SLO voient immédiatement une exécution planifiée échouée, verrouillée ou absente, ainsi que l'état synthétique du PRA.
- La restauration est prouvée de bout en bout sur base jetable à partir de la dernière archive, avec fichier de phrase secrète, refus des cibles non vides et détection d'altération.
- La chaîne Flyway reste à V1–V19 ; les suites Gate 6 existantes restent alignées (script de retour arrière recalé V18 → V19).

## Preuves (2026-12-26, bases jetables `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/backup-pra-e2e.mjs` : **60/60** sur `authority_cc_gate6_pra` — migrations V1–V19 sans V20 ; API PRA initiale `DEGRADED` (manifestes absents, plan et contrôles, lecture sans audit) ; unités systemd, exemple d'environnement, ADR-033 et runbook ; échec réel phrase secrète absente (exit 2, `PASSPHRASE_FILE_MISSING`, manifeste `FAILED`, aucune archive, alerte `SLO_BACKUP_RUN_FAILED` CRITICAL) ; sauvegarde réussie par fichier de phrase secrète (exit 0, archive + empreinte + manifeste, archive chiffrée sans clair, `SLO_BACKUP_RUN_LOCKED` absent) ; verrou concurrent (exit 3, `LOCKED`, manifeste, aucune nouvelle archive, alerte `SLO_BACKUP_RUN_LOCKED` WARN) ; rétention `KEEP_COUNT=2`/`KEEP_DAYS=0` (compteurs, première archive supprimée, dix dernières exécutions ordonnées) ; restauration de la dernière archive par fichier de phrase secrète vers une base vide propriétaire `cc_migrator` (`CHECKSUM_OK`, `schema=19`, `AUDIT_HEAD_ANCHORED`, PRA `OK`, SLO sans alerte, ligne cliente restituée, `--verify-audit` `AUDIT_CHAIN_OK`, redémarrage backend restauré et connexion opérateur) ; refus base non vide `REFUSED` et archive altérée `CHECKSUM_MISMATCH` ; manifeste futur `FAILED` manuel (`MANUAL_INJECTED`) → PRA `FAILED` + alerte CRITICAL puis retrait → `OK` ; aucune phrase secrète dans les sorties ni les manifestes.
- Suite `tools/gate6/restore-rollback-test.mjs` recalée V18 (`f02083d`) → V19 : **20/20, RTO 41 230 ms**.
- Backend : `./mvnw -B test` — **228 tests**, 0 échec, 0 erreur, 1 skip (dont `PraServiceTest`, `OpsStatusReaderTest` étendu aux exécutions planifiées).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.23.0-draft` validé avec PyYAML.
- Non-régression Gate 6 (seize suites) : `e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42, `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46, `audit-anchor-e2e` 55/55, `secret-vault-e2e` 58/58.
- Voir aussi [`PLAN-LOTS.md`](../PLAN-LOTS.md), [`runbooks/BACKUP-RESTORE.md`](../runbooks/BACKUP-RESTORE.md) et [`hardening/SLO-SLI.md`](../hardening/SLO-SLI.md).
