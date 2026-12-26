# CC-ADR-031 — Ancrage signé du journal d'audit : scellement périodique, témoin externe et vérification hors ligne (L21)

- **Statut** : Accepted (owner-delegated, 2026-12-26)
- **Contexte** : le journal d'audit est chaîné par empreinte SHA-256 depuis GENESIS (CC-ADR-008, CC-ADR-016) et exportable en CSV avec ses champs `prevHash`/`hash` (L20, CC-ADR-030). Un chaînage seul détecte une altération interne, mais il ne prouve pas que la tête du journal n'a pas été tronquée ni réécrite en bloc avant l'export : sans point d'ancrage signé externe, un attaquant avec accès base peut recalculer toute la chaîne et la faire paraître intacte. Il manque une preuve périodique, signée par la clé de signature active, fixant la tête du journal à un instant donné, et vérifiable hors ligne contre les clés publiques publiées.
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte et choix de périmètre

- La tranche est livrée dans le Control Center (backend, console, contrat, preuves Gate 6, runbook), sans modifier `authority-pro` ni le legacy.
- **Migration V19 additive** : nouvelle table `cc_audit_anchor`, la chaîne Flyway passe à **V1–V19** (chaîne de versions mise à jour dans toutes les suites Gate 6 existantes et `MigrationQualificationTest`).
- L'ancrage réutilise la clé de signature Ed25519 active et l'historique public `/control/v1/keys/history` (aucune clé nouvelle, aucun secret distribué aux vérificateurs).

## Décisions

### D-L21-01 — Format de l'ancre et chaînage des ancres

- Une ancre est immuable et porte : `sequence` (identité), `anchorId` (UUID), `createdAt` (Instant tronqué à la microseconde), `headSequence`, `headHash`, `eventCount` (tête du journal d'audit au moment du scellement), `prevAnchorHash`, `anchorHash`, `keyId`, `signature`, `trigger` (`MANUAL|SCHEDULED`), `actorId`, `reason`.
- **Message canonique** (domaine pur `AuditAnchor`) : jointure par `\n` de `prevAnchorHash`, `anchorId`, `createdAt.isEmpty ? "" : createdAt.toString()`, `headSequence`, `headHash`, `eventCount`, `keyId` (`null` → chaîne vide). `anchorHash = SHA-256 hexadécimal` du message canonique.
- **Signature** : Ed25519 sur les octets UTF-8 du message canonique, encodée Base64 URL sans padding (`Base64.getUrlEncoder().withoutPadding()`), clé active `SigningKeyService.current()`.
- **Chaînage des ancres** : `prevAnchorHash` vaut `GENESIS` (64 zéros) pour la première ancre, puis `anchorHash` de l'ancre précédente ; toute suppression, réordonnancement ou réécriture d'une ancre rompt la chaîne.
- Table `cc_audit_anchor` : contrainte `trigger_kind IN ('MANUAL','SCHEDULED')`, index `(created_at DESC)`, commentaire descriptif. Aucun `UPDATE`/`DELETE` applicatif : la table est en ajout seul.

### D-L21-02 — Scellement manuel ADMIN idempotent

- `POST /control/v1/operator/audit/anchors` (session opérateur, rôle **ADMIN**, CSRF, `X-Step-Up-Code`, `Idempotency-Key` obligatoires, corps `{ reason }` de 8 à 500 caractères).
- Opération administrative **L2 simple contrôle** `AUDIT_ANCHOR_SEAL`, `executionState=SUCCEEDED`, enregistrée avant création de l'ancre avec `resultReference = "audit-anchor:<anchorId>"` (UUID pré-généré).
- **Rejeu idempotent** : un `Idempotency-Key` déjà utilisé pour `AUDIT_ANCHOR_SEAL` renvoie l'ancre stockée sans nouvelle création ni nouvel audit ; une clé déjà utilisée pour une autre opération → `409 CC.CONFLICT`. Garde-fous : anonyme `401 CC.SESSION_REQUIRED`, non ADMIN `403 CC.FORBIDDEN`, clé absente `400 CC.IDEMPOTENCY_REQUIRED`, step-up invalide `403 CC.STEP_UP_REQUIRED`, motif invalide `400 CC.VALIDATION_FAILED`.
- Chaque ancre créée émet un événement d'audit `OPERATOR AUDIT_ANCHOR_SEALED` (`targetType=AUDIT`, `targetId=anchor`, métadonnées `anchorId`, `headSequence`, `headHash`, `eventCount`, `keyId`, `anchorHash`, `trigger`, `operationId`).

### D-L21-03 — Scellement planifié `SYSTEM` silencieux

- `AuditAnchorScheduler` (`@Scheduled fixedDelay = cc.audit-anchor.interval-ms` défaut `3600000`, `initialDelay = cc.audit-anchor.initial-delay-ms` défaut `60000`), activable par `cc.audit-anchor.enabled` / `CC_AUDIT_ANCHOR_ENABLED` (défaut `true`).
- Un passage ne crée une ancre `SCHEDULED` (`actorId=anchor-scheduler`, audit `SYSTEM AUDIT_ANCHOR_SEALED`, sans `operationId`) que s'il existe au moins un **événement substantiel** après la dernière ancre (`sequence > latest.headSequence AND action <> 'AUDIT_ANCHOR_SEALED'`). Le scellement lui-même n'entretient donc pas de boucle de ré-ancrage ; journal vide ou inchangé → silence total (aucune ancre, aucun audit).

### D-L21-04 — Statut, pagination et témoin externe

- `GET /control/v1/operator/audit/anchors` (session opérateur, permission **`audit.read`**) avec `limit` 1..100 (défaut 25) et curseur `before` (séquence, `[0-9]{1,18}`, sinon `400 CC.VALIDATION_FAILED`) → `{ generatedAt, state (NONE|FRESH|STALE), maxAgeSeconds, total, headSequence, headHash, witness{ enabled, configured, lastWriteAt, lastError }, lastAnchor?, items[], nextCursor? }`.
- `state` : `NONE` sans ancre, `FRESH` si `now - latest.createdAt <= maxAge`, sinon `STALE` (`cc.audit-anchor.max-age` / `CC_AUDIT_ANCHOR_MAX_AGE`, défaut `PT2H`). Lecture seule, aucune écriture d'audit.
- **Témoin externe** : si `cc.audit-anchor.witness-file` / `CC_AUDIT_ANCHOR_WITNESS_FILE` est renseigné, chaque création d'ancre (manuelle ou planifiée) ajoute une ligne JSON (même format que l'export) au fichier en création/ajout ; un échec d'écriture (chemin invalide, répertoire) est capturé et exposé dans `witness.lastError = "WITNESS_WRITE_FAILED: <Exception>"` sans jamais perdre l'ancre ni faire échouer le scellement. `lastWriteAt` reflète la dernière écriture réussie du processus.

### D-L21-05 — Export JSONL audité et vérificateur hors ligne

- `GET /control/v1/operator/audit/anchors/export` (session opérateur, permission **`audit.read`**) : export des ancres par séquence croissante en `application/x-ndjson;charset=UTF-8`, pièce jointe `audit-anchors-YYYY-MM-DD.jsonl`, en-têtes `X-Report-Row-Count` et `X-Report-Truncated: false`. Chaque export réussi écrit `AUDIT_ANCHORS_EXPORTED` (`targetType=AUDIT`, `targetId=anchors`, métadonnées `rowCount`).
- **Vérificateur indépendant** `tools/gate6/audit-anchor-verify.mjs` (aucun accès réseau, aucun secret) : vérifie `prevAnchorHash` depuis GENESIS, recalcule `anchorHash`, vérifie la signature Ed25519 avec `/keys/history`, contrôle la tête croissante, puis couvre les ancres par l'export CSV du journal : séquences contiguës depuis 1, chaînage `prevHash`/empreinte SHA-256 de chaque événement, `headHash` égal à l'empreinte de la séquence `headSequence`, `eventCount` cohérent. CLI : `node tools/gate6/audit-anchor-verify.mjs <anchors.jsonl> <keys.json> <audit.csv>` → `ANCHORS_OK ...` (exit 0) ou `ANCHORS_BROKEN reason=...` (exit 1).

### D-L21-06 — Console opérateur

- Page **Audit** : carte « Ancrage signé de la chaîne » avec badge d'état (`NONE`/`FRESH`/`STALE`), tête courante, nombre d'ancres, témoin configuré et alerte `lastError`, boutons « Exporter JSONL » et « Rafraîchir », tableau des ancres (séquence, date, tête, événements, clé, déclencheur, motif), et formulaire ADMIN de scellement manuel (motif ≥ 8 caractères + code TOTP à 6 chiffres, clé d'idempotence générée).

### D-L21-07 — Contrats, documentations et responsabilités

- OpenAPI passe en `0.21.0-draft` : routes `/operator/audit/anchors` (GET/POST), `/operator/audit/anchors/export` (GET), schémas `AuditAnchorView`/`AuditAnchorsPage`/`AuditAnchorWitnessStatus`/`AuditAnchorSealRequest`.
- `CONTRACTS-CONTROL-V1.md` (nouveau §3.20), blueprint architecture/modèle de données/menaces (`T-41`), registre des risques (`R-27`), plan des lots, Gate 6 et runbook `docs/runbooks/AUDIT-ANCHORING.md`.
- **Hors périmètre / propriétaire** : choix de la périodicité et du témoin externe (stockage WORM, envoi à un journal externe), conservation des exports JSONL/CSV, vérification périodique hors ligne, supervision Prometheus/Grafana des états `NONE`/`STALE`.

## Conséquences

- La tête du journal d'audit est scellée périodiquement par une ancre signée Ed25519 et chaînée ; toute troncature ou réécriture du journal entre deux ancres est détectée hors ligne contre les ancres et `/keys/history`.
- Le scellement manuel ADMIN est tracé, step-up et idempotent ; le scellement planifié ne produit aucun bruit à vide.
- Un témoin externe optionnel duplique chaque ancre hors base sans jamais bloquer ni perdre un scellement ; son échec est visible dans le statut.
- La chaîne Flyway passe à V1–V19 ; toutes les suites Gate 6 existantes sont alignées sur l'attente de la migration V19.

## Preuves (2026-12-26, bases jetables `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/audit-anchor-e2e.mjs` : **55/55** sur `authority_cc_gate6_anchor` — migrations V1–V19 ; garde-fous `401`/`403`/`400 CC.IDEMPOTENCY_REQUIRED`/`403 CC.STEP_UP_REQUIRED`/`400 CC.VALIDATION_FAILED` ; scellement manuel (tête, compteur d'événements, `prevAnchorHash=GENESIS`, signature, audit `AUDIT_ANCHOR_SEALED`, ligne témoin), état `FRESH` puis `STALE`, rejeu idempotent sans doublon, conflit `409 CC.CONFLICT` via une clé d'une autre opération ; rotation de clé puis seconde ancre signée par la nouvelle clé, chaînage `prevAnchorHash`, témoin 2 lignes ; pagination `limit`/`before` et valeurs invalides ; export JSONL (garde-fous, en-têtes, permission `audit.read` AUDITOR, audit `AUDIT_ANCHORS_EXPORTED`) ; vérification hors ligne complète (`verifyBundle` : ancres + clés + export CSV du journal) ; tests d'altération (tête, signature, ancre retirée, CSV tronqué, ligne d'audit modifiée) tous rejetés ; scellement planifié `SYSTEM` (`actor-scheduler` → `anchor-scheduler`, court intervalle), échec témoin exposé `WITNESS_WRITE_FAILED` sans perte d'ancre, silence après stabilisation ; `--verify-audit` valide avant et après.
- Backend : `./mvnw -B test` — **213 tests**, 0 échec, 0 erreur, 1 skip (dont `AuditAnchorTest`).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.21.0-draft` validé avec PyYAML.
- Non-régression Gate 6 (14 suites existantes, mêmes bases jetables) : `e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42, `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46.
- Voir aussi [`PLAN-LOTS.md`](../PLAN-LOTS.md) et [`runbooks/AUDIT-ANCHORING.md`](../runbooks/AUDIT-ANCHORING.md).
