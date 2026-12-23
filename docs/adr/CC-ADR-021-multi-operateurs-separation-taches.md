# CC-ADR-021 — Multi-opérateurs et séparation des tâches (R-05, R-16)

- **Statut** : **Accepted** (2026-12-23) — livré et prouvé sur base jetable (lot L11).
- **Portée** : lot L11 — rendre effective la séparation des tâches promise par [CC-ADR-007](CC-ADR-007-modele-operation-administrative.md) dès qu'un second administrateur existe : matrice de rôles effective, gouvernance des rôles, double contrôle (four-eyes) des actions d'administration sensibles, plafond et révocation ciblée des sessions. Migration additive V12, contrats `/control/v1` v0.11.0-draft, console Angular, preuves E2E dédiées.
- **Traçabilité** : suite de [CC-ADR-007](CC-ADR-007-modele-operation-administrative.md) (« la séparation demandeur/approbateur/exécutant et le double contrôle deviennent obligatoires dès qu'un second opérateur existe »), [CC-ADR-005](CC-ADR-005-identite-operateur-autonome.md), [CC-ADR-016](CC-ADR-016-durcissement-gate-6.md) (risques R-05, R-16), [CC-ADR-017](CC-ADR-017-identite-revocation-rotation.md) (administration des opérateurs). Le propriétaire a validé le 2026-12-23 le cadrage puis la livraison du lot (« go suite logique […] puis enchaîne ») : les décisions ci-dessous sont mises en œuvre et prouvées sur base jetable.
- **Contexte** : le pilote est mono-opérateur. Le rôle `ADMIN` peut créer, désactiver, réinitialiser un opérateur et faire tourner la paire Ed25519 avec pour seul garde-fou un step-up TOTP et un motif — le second facteur de la même personne, pas une seconde personne (R-05). Les rôles `OPERATOR`, `ADMIN`, `AUDITOR` existent (`cc_operator.roles`) et `OperatorPrincipal.permissions()` calcule `read`, `write`, `admin`, `audit.read`, mais `audit.read` n'est vérifié par aucune route (`AuditController` et `OperationController` appellent `OperatorGuard.requireRead`) : `AUDITOR` n'a aujourd'hui aucune capacité distincte d'un `OPERATOR` en lecture, et un `OPERATOR` lit l'audit brut (R-16). La table `cc_operation` prévoit déjà `requested_by`, `risk_level` (`L0..L3`), `approval_state` (`NOT_REQUIRED|PENDING_APPROVAL|APPROVED|REJECTED`) et `execution_state` (`… PENDING_APPROVAL → APPROVED …`), mais `OperationService.record` écrit toujours `NOT_REQUIRED` / `SUCCEEDED` ; la rotation de clé est déjà classée `L3`. Les sessions ont un TTL de 15 min (`cc.security.session-ttl`) sans plafond. La décision R-12 (coffre à secrets) reste différée avant toute ouverture multi-opérateurs.

## Décisions proposées

### D-L11-01 — Double contrôle automatique dès le 2e administrateur actif

- Le double contrôle (four-eyes) s'active **automatiquement** dès que le nombre d'opérateurs `ACTIVE` portant le rôle `ADMIN` est **≥ 2** à l'instant de la demande. Aucun commutateur d'environnement ne permet de le désactiver quand il est applicable (fail-closed).
- En dessous de 2 administrateurs actifs (pilote mono-opérateur), le comportement actuel est conservé (step-up TOTP + motif + audit corrélé) et l'opération porte la trace `approvalMode = SINGLE_OPERATOR` — résidu R-05 accepté et audité ([CC-ADR-007](CC-ADR-007-modele-operation-administrative.md)).
- Le contournement du double contrôle n'est possible que par la CLI de provisionnement (accès à l'hôte requis), hors API.
- La règle est ré-évaluée au moment de l'exécution : une demande créée en mode simple ou le jour où un 2e administrateur est activé ne peut pas contourner le double contrôle.

### D-L11-02 — Matrice des rôles et permissions effective (R-16)

| Permission | OPERATOR | ADMIN | AUDITOR |
|---|---|---|---|
| `read` (console, référentiels, supervision) | ✓ | ✓ | ✓ |
| `write` (création/émission/révocation métier) | ✓ | ✓ | — |
| `admin` (opérateurs, clés de signature) | — | ✓ | — |
| `audit.read` (audit brut, détail des opérations) | — | ✓ | ✓ |

- `audit.read` devient **effectif** : `GET /control/v1/operator/audit` et `GET /control/v1/operator/operations/{id}` exigent `audit.read` (`403 CC.FORBIDDEN` sinon). `GET /control/v1/operator/supervision/*` reste en `read` (read model de supervision).
- Un opérateur peut cumuler plusieurs rôles ; les permissions sont l'union. Le principal étant rechargé à chaque requête (CC-ADR-017), un changement de rôle s'applique immédiatement aux sessions en cours.
- `OperatorGuard` gagne `requireAuditRead` ; les routes concernées et la console sont alignées (D-L11-08).

### D-L11-03 — Gouvernance des rôles

- Nouvelle route `POST /control/v1/operator/operators/{id}/roles` (ADMIN, CSRF, `Idempotency-Key`, step-up, motif 8..500, opération `L1` ou `L3` si `ADMIN` touché, audit `OPERATOR_ROLES_CHANGED` avec `rolesBefore`/`rolesAfter`).
- Corps : `roles` non vide ⊆ {`OPERATOR`, `ADMIN`, `AUDITOR`} ; rôle inconnu → `400 CC.VALIDATION_FAILED` ; rôles inchangés → `409 CC.CONFLICT` ; modification de ses propres rôles → `409` ; retrait du rôle `ADMIN` au dernier administrateur actif → `409`.
- Soumise au double contrôle dès lors que le rôle `ADMIN` est accordé ou retiré (D-L11-04) ; une bascule `OPERATOR ↔ AUDITOR` reste à contrôle simple.
- Aucune révocation de session nécessaire : l'effet est immédiat (principal rechargé par requête).

### D-L11-04 — Double contrôle : liste fermée d'actions, acteurs, invariants

Actions soumises (liste fermée) :

1. `SIGNING_KEY_ROTATE` (déjà `L3`) — rotation de la paire Ed25519 de signature ;
2. `OPERATOR_CREATE` lorsque les rôles demandés contiennent `ADMIN` ;
3. `OPERATOR_ROLES_CHANGE` lorsque le rôle `ADMIN` est accordé ou retiré ;
4. `OPERATOR_DISABLE`, `OPERATOR_ENABLE`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_REVOKE_SESSIONS` lorsque la cible porte le rôle `ADMIN`.

Toute autre action `L1`/`L2` (métier, facturation, support, marketplace, création d'un opérateur `OPERATOR`/`AUDITOR`) reste à contrôle simple (step-up + motif).

Cycle de vie et acteurs :

- **Demande** : le demandeur (ADMIN actif, session valide, CSRF, `Idempotency-Key`, step-up, motif 8..500) appelle la route existante. Si le double contrôle s'applique, aucune action n'est exécutée : l'opération est créée `approval_state = PENDING_APPROVAL`, `execution_state = PENDING_APPROVAL`, `expires_at = now + cc.approval.ttl` (défaut 15 min), et la réponse est `202 Accepted` avec `{ operationId, operationType, approvalState, expiresAt }`.
- **Approbation** : un ADMIN actif **distinct du demandeur et distinct de la cible** appelle `POST /operator/approvals/{operationId}/approve` (CSRF, step-up propre, motif 8..500) → `approval_state = APPROVED`, `execution_state = APPROVED`, `decided_by`, `decided_at`, `decision_reason`. Auto-approbation, approbateur = cible ou approbateur sans permission `admin` → `403 CC.APPROVAL_FORBIDDEN`.
- **Exécution** : le **demandeur** re-soumet la requête initiale avec la même `Idempotency-Key` ; le serveur vérifie que l'opération est `APPROVED`, non expirée, non consommée, du même type et de même cible, et que le hash canonique de la charge (type, cible, paramètres non secrets, demandeur, motif ; [CanonicalJson](../../backend/src/main/java/com/authority/cc/shared/crypto/CanonicalJson.java), SHA-256) correspond à celui enregistré, puis exécute l'action et retourne la réponse normale. L'approbation est consommée (usage unique). Toute divergence de charge → `409 CC.APPROVAL_PAYLOAD_MISMATCH`.
- **Secrets** : les secrets éventuels (mot de passe temporaire, secret TOTP, clés de secours d'un opérateur créé ou réinitialisé) restent affichés **une seule fois au demandeur** lors de l'exécution ; ni la table des opérations ni l'approbateur ne les voient. Seul un résumé non secret de la charge (`payload_summary`) est conservé.
- **Rejet** : l'approbateur rejette avec motif → `REJECTED` / `CANCELLED` ; re-soumission → `409 CC.APPROVAL_REJECTED`. Le demandeur peut annuler sa demande `PENDING_APPROVAL` → `CANCELLED`.
- **Expiration** : une demande `PENDING_APPROVAL` ou `APPROVED` non exécutée dans le délai passe `EXPIRED` (à la lecture ou par balayage) ; re-soumission → `409 CC.APPROVAL_EXPIRED` ; audit `APPROVAL_EXPIRED`. Une nouvelle demande exige une nouvelle `Idempotency-Key`.
- **Aucun approbateur éligible** (ex. exactement deux ADMIN et la cible est l'un des deux, ou demandeur = seul ADMIN restant) → la demande est refusée d'emblée `409 CC.APPROVAL_UNAVAILABLE` ; pas de repli silencieux en contrôle simple.
- **Audit** : `APPROVAL_REQUESTED`, `APPROVAL_GRANTED`, `APPROVAL_REJECTED`, `APPROVAL_CANCELLED`, `APPROVAL_EXPIRED` ; l'exécution produit son audit métier habituel enrichi de `approvalOperationId` et `approverOperatorId`.

### D-L11-05 — Persistance : réutilisation de `cc_operation`, migration V12 additive

- Pas de nouvelle table de workflow : `cc_operation` (V2) porte déjà `requested_by`, `risk_level`, `approval_state`, `execution_state`, `idempotency_key`, `correlation_id`, `completed_at`.
- `V12__operator_approvals_and_roles.sql` (additive, V1–V11 inchangées) : ajout à `cc_operation` de `decided_by UUID REFERENCES cc_operator (id)`, `decided_at TIMESTAMPTZ`, `decision_reason TEXT`, `expires_at TIMESTAMPTZ`, `payload_hash TEXT`, `payload_summary JSONB` (toutes nullables : les lignes existantes restent valides) ; index partiel sur `expires_at` des opérations en attente (`PENDING_APPROVAL` ou `APPROVED` non exécutées).
- La contrainte `cc_operation_approval_state_check` est élargie en V12 à `CANCELLED` et `EXPIRED` ; index partiels `cc_operation_pending_idx` (`expires_at` des opérations en attente non exécutées) et `cc_operator_session_active_idx` (`operator_id, created_at` des sessions actives). `SINGLE_OPERATOR` est consigné dans les métadonnées d'audit et `payload_summary` (pas de nouvelle colonne).
- Idempotence : l'index unique existant `cc_operation_idempotency_idx` reste la source de vérité ; re-soumission d'une opération `SUCCEEDED` → même résultat (règle actuelle) ; `PENDING_APPROVAL` → même `202` ; `APPROVED` → exécution ; clé réutilisée pour une autre charge → `409 CC.CONFLICT` (règle actuelle).
- Aucune donnée de production touchée ; preuves sur base jetable uniquement.

### D-L11-06 — Contrats `/control/v1` (v0.11.0-draft)

- Mutations soumises : réponse `202 Accepted` avec la vue d'approbation (`{ operationId, operationType, approvalState: "PENDING_APPROVAL", expiresAt }`) uniquement quand le double contrôle s'applique ; réponses et codes inchangés en contrôle simple.
- Nouvelles routes (ADMIN) :
  - `GET /control/v1/operator/approvals?state=PENDING_APPROVAL|APPROVED&cursor&limit` — file d'approbation paginée (type, cible, demandeur, motif, échéance, résumé non secret) ;
  - `GET /control/v1/operator/approvals/{operationId}` — détail d'une demande ;
  - `POST /control/v1/operator/approvals/{operationId}/approve` — CSRF, step-up, motif, `Idempotency-Key` ;
  - `POST /control/v1/operator/approvals/{operationId}/reject` — CSRF, step-up, motif, `Idempotency-Key` ;
  - `POST /control/v1/operator/approvals/{operationId}/cancel` — demandeur uniquement, CSRF, `Idempotency-Key`.
- Nouveaux codes stables (RFC 9457) : `CC.APPROVAL_FORBIDDEN`, `CC.APPROVAL_EXPIRED`, `CC.APPROVAL_REJECTED`, `CC.APPROVAL_CANCELLED`, `CC.APPROVAL_PAYLOAD_MISMATCH`, `CC.APPROVAL_UNAVAILABLE`.
- Routes sessions : `GET /control/v1/operator/operators/{id}/sessions` (sessions actives, sans jeton ni hash CSRF) et `POST /control/v1/operator/operators/{id}/sessions/{sessionId}/revoke` (L2, `OPERATOR_SESSION_REVOKED` ciblée).
- Route rôles : `POST /control/v1/operator/operators/{id}/roles` (D-L11-03).
- OpenAPI `control-v1.openapi.yaml` et `CONTRACTS-CONTROL-V1.md` mis à jour à la livraison ; test de dérive en CI.

### D-L11-07 — Sessions : plafond et révocation ciblée

- Plafond de **5 sessions actives** par opérateur (configurable `cc.security.max-sessions`, défaut 5) : au-delà, la session active la plus ancienne est révoquée à la connexion (audit `OPERATOR_SESSION_EVICTED`, sans jeton ni secret).
- `GET /operator/operators/{id}/sessions` et `POST /operator/operators/{id}/sessions/{sessionId}/revoke` (ADMIN, CSRF, step-up, motif, `Idempotency-Key`, L2) ; la révocation ciblée est soumise à la règle D-L11-01 quand la cible est ADMIN via la révocation groupée existante, et reste à contrôle simple pour une session nommée.
- Les sessions expirées ne comptent pas dans le plafond.

### D-L11-08 — Console Angular

- Page `/operateurs` (ADMIN) enrichie : édition des rôles, badge « double contrôle actif » (nombre d'administrateurs actifs), file d'approbation (« À approuver », « Mes demandes ») avec approbation/rejet/annulation (motif + code TOTP), sessions actives avec révocation ciblée.
- Navigation et actions filtrées par les permissions de `/me` : Audit et Opérations masqués sans `audit.read` ; actions d'écriture masquées sans `write` ; écran Opérateurs réservé à `admin`.
- Les états `PENDING_APPROVAL` (202) sont affichés sans ambiguïté : « Demande enregistrée — en attente d'un second administrateur ».

### D-L11-09 — Preuves livrées (2026-12-23)

- Unitaires : matrice de permissions, machine d'états des approbations (`PENDING_APPROVAL → APPROVED → SUCCEEDED`, `REJECTED` / `CANCELLED` / `EXPIRED`), auto-approbation et approbateur = cible refusés, divergence de charge, expiration, usage unique, dernier administrateur, activation automatique selon le nombre d'ADMIN actifs, plafond de sessions — `mvnw test` : 147 tests, 0 échec (1 test conditionnel `MigrationQualificationTest`, qualifié séparément sur base jetable : 12 migrations appliquées, `validate` OK, exit 0) ; `ArchUnit` inchangé.
- Suite E2E dédiée `tools/gate6/approvals-e2e.mjs` sur base jetable : **166/166 contrôles** — 2 ADMIN, 1 OPERATOR, 1 AUDITOR ; repli `SINGLE_OPERATOR` en mono-opérateur ; double contrôle automatique dès la 2e ADMIN ; `202` → approbation → exécution idempotente ; divergence de charge ; refus d'auto-approbation et d'approbateur = cible ; `CC.APPROVAL_UNAVAILABLE` ; rejet ; annulation ; expiration `CC.APPROVAL_EXPIRED` ; audit ; matrice `audit.read` ; changement de rôles (`400`/`409`, promotion ADMIN en double contrôle) ; plafond de 5 sessions avec éviction (`OPERATOR_SESSION_EVICTED`) ; révocation ciblée (`OPERATOR_SESSION_REVOKED`) ; chaîne d'audit `--verify-audit`.
- Non-régression : `e2e.mjs` (42/42), `identity-e2e.mjs` (88/88), `marketplace-e2e.mjs` (66/66), `support-e2e.mjs` (98/98), `npm run build`, `node tools/check-docs.mjs` verts ; CI distante observée verte le 2026-12-23 : run GitHub Actions `51284709728` (commit `c352f61`), 6/6 jobs verts (`migrations`, `backend`, `security`, `frontend`, `documentation`, `images`), preuve `gh run view` (preuves locales et CI uniquement, aucune preuve en production).
- Documentation : ce ADR passe `Accepted` ; `CONTRACTS-CONTROL-V1.md` + OpenAPI `v0.11.0-draft`, `DATA-MODEL-CC.md` (V12), `THREAT-MODEL.md`, `RISK-REGISTER.md` (R-05, R-16, R-22), `runbooks/INCIDENT-RESPONSE.md` (§4 bis R-22), `README.md`, `PLAN-LOTS.md`, `GATE-6-VALIDATION.md`.

### D-L11-10 — Conditions d'ouverture (hors lot)

- La livraison de L11 ne vaut pas autorisation d'ouverture multi-opérateurs en production : l'ouverture reste conditionnée à la décision **R-12** (coffre à secrets à références opaques) et aux exercices de production (charge externe, restauration sur données réelles, `--verify-audit`) — [`../GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md) §2.
- Le lot est livré et prouvé sur base jetable uniquement, jamais sur la production.

### D-L11-11 — Hors périmètre

- OIDC / SSO, auto-inscription, invitations et notifications par e-mail, MFA WebAuthn, politique de mot de passe au-delà de 12..200 caractères, ABAC par client ou édition, audit WORM, coffre à secrets (R-12), double contrôle des opérations métier `L2` existantes (facturation, licences, entitlements, marketplace, support) : la liste fermée D-L11-04 est la seule couverte.

## Séquencement livré (étapes courtes)

1. **Cadrage** : CC-ADR-021 validé par le propriétaire le 2026-12-23 ;
2. V12 + backend (matrice et `requireAuditRead`, rôles, approbations, sessions) + tests unitaires ;
3. contrats `/control/v1` + OpenAPI + console Angular ;
4. suite E2E `approvals-e2e.mjs` + non-régression + documentation ;
5. commit, CI distante verte observée, clôture ou mise à jour de R-05/R-16.

## Risques et compromis

- **R-22 (nouveau, mitigé)** — verrouillage par perte du second administrateur : si deux ADMIN existent et que la cible est l'un d'eux, aucune approbation n'est possible (`CC.APPROVAL_UNAVAILABLE`). Mitigation : invariant du dernier ADMIN actif conservé, refus explicite sans repli silencieux, approbation possible par un 3e ADMIN, CLI de provisionnement `--provision` (accès hôte) comme break-glass, procédure documentée dans [`../runbooks/INCIDENT-RESPONSE.md`](../runbooks/INCIDENT-RESPONSE.md) §4 bis ; couvert par `approvals-e2e.mjs`.
- **UX** : deux acteurs et un délai borné (15 min) pour les actions d'administration des ADMIN et la rotation de clé ; assumé au nom de la séparation des tâches et limité à la liste fermée.
- **Charge** : une écriture `cc_operation` supplémentaire par action sensible ; négligeable.
- **Compatibilité** : nouvelle exigence `audit.read` ; un `OPERATOR` perd l'accès brut à `/operator/audit` et `/operator/operations/{id}` (le pilote mono-opérateur est `ADMIN`, donc sans régression).

## Références

- [CC-ADR-007](CC-ADR-007-modele-operation-administrative.md), [CC-ADR-005](CC-ADR-005-identite-operateur-autonome.md), [CC-ADR-016](CC-ADR-016-durcissement-gate-6.md), [CC-ADR-017](CC-ADR-017-identite-revocation-rotation.md)
- [`../RISK-REGISTER.md`](../RISK-REGISTER.md) (R-05, R-16), [`../blueprint/DATA-MODEL-CC.md`](../blueprint/DATA-MODEL-CC.md) §2.5 bis, [`../blueprint/THREAT-MODEL.md`](../blueprint/THREAT-MODEL.md)
- [`../contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md), [`../GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md)
