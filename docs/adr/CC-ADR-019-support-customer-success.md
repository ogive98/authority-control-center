# CC-ADR-019 — Support & Customer Success : tickets et SLA dérivés, diagnostic sous consentement, interventions, documentation

- **Statut** : Accepted (2026-12-22)
- **Portée** : lot L9.3 — Support & Customer Success du Control Center : tickets (`INCIDENT|REQUEST|QUESTION|CHANGE`) avec numérotation `SUP-AAAA-%06d` et SLA dérivés par priorité (`P1`–`P4`), affectation, commentaires, cycle de vie (`OPEN|IN_PROGRESS|WAITING_CUSTOMER|RESOLVED|CLOSED`), satisfaction, diagnostic à distance **sous consentement temporaire** (≤ 7 jours) en lecture seule de la télémétrie et du registry déjà reçus, interventions (`REMOTE_SESSION|ON_SITE|GUIDANCE|CONFIGURATION`), base de connaissance (`INTERNAL|CUSTOMER`), historique client et tableau de bord.
- **Traçabilité** : suite de [CC-ADR-017](CC-ADR-017-identite-revocation-rotation.md) (L10.1) et [CC-ADR-018](CC-ADR-018-marketplace.md) (L9.2). Le propriétaire a demandé le 2026-12-21 d'enchaîner les quatre suites — acceptation Gate 6, lot identité R-21, L9.2 Marketplace, L9.3 Support — sans intervention de sa part ; les choix de conception ci-dessous sont **owner-delegated** (consignés comme `design-only`, datés 2026-12-22, aucune acceptation ADR distincte revendiquée).
- **Contexte** : les lots L4–L9.2 couvrent clients, instances, licences, entitlements, télémétrie, commandes, registry, releases, supervision, facturation et Marketplace. Il manquait le suivi des demandes clients : ticket, engagement de délai (SLA), assistance diagnostique bornée, intervention tracée, documentation réutilisable et vue consolidée par client. Le lot livre une migration additive `V11__support.sql` (les migrations V1–V10 restent inchangées) et des ajouts de contrat `/control/v1` (v0.10.0-draft). Aucune donnée métier ERP n'est lue ni stockée.

## Décisions

### D-L9.3-01 — Migration V11 additive

- `cc_support_ticket` : `id`, `number` unique `^SUP-[0-9]{4}-[0-9]{6}$`, `customer_id` (ref `cc_platform_customer`), `instance_id` optionnel (ref `cc_managed_instance`), `subject`, `description`, `category` ∈ `INCIDENT|REQUEST|QUESTION|CHANGE`, `priority` ∈ `P1|P2|P3|P4`, `status` ∈ `OPEN|IN_PROGRESS|WAITING_CUSTOMER|RESOLVED|CLOSED`, `assigned_to` optionnel (ref `cc_operator`), `sla_response_due_at`, `sla_resolution_due_at`, `first_response_at`, `resolved_at`, `closed_at`, `resolution_summary`, `satisfaction_score` (1..5) / `satisfaction_comment` / `satisfaction_at`, `created_at/by`, `updated_at` ; index liste `(created_at DESC, id DESC)`, client, `(status, priority)`, assigné.
- `cc_support_ticket_event` : journal par ticket (`CREATED`, `ASSIGNED`, `COMMENT`, `FIRST_RESPONSE`, `STATUS_CHANGED`, `PRIORITY_CHANGED`, `SATISFACTION_RECORDED`, `DIAGNOSTIC_CONSENT_GRANTED|REVOKED`, `INTERVENTION_CREATED|COMPLETED|CANCELLED`), `actor_type` ∈ `OPERATOR|SYSTEM`, `actor_id`, `body` optionnel, `metadata` JSONB, `occurred_at` ; index `(ticket_id, occurred_at ASC, id ASC)`.
- `cc_support_diagnostic_consent` : `id`, `ticket_id`, `customer_id`, `instance_id`, `scope` ∈ `TELEMETRY|REGISTRY|ALL`, `reason`, `valid_from`, `valid_until`, `status` ∈ `ACTIVE|REVOKED`, `granted_at/by`, `revoked_at/reason` ; contraintes `valid_until > valid_from` et `valid_until ≤ valid_from + 7 days`.
- `cc_support_intervention` : `id`, `ticket_id`, `instance_id` optionnel, `kind` ∈ `REMOTE_SESSION|ON_SITE|GUIDANCE|CONFIGURATION`, `summary`, `report` optionnel, `status` ∈ `PLANNED|COMPLETED|CANCELLED`, `started_at`, `ended_at`, `created_at/by`, `completed_at/by`, `cancelled_at/reason` ; contrainte : `COMPLETED` ⇒ `report` et `ended_at` non nuls.
- `cc_support_article` : `id`, `slug` unique `^[a-z][a-z0-9-]{1,59}$`, `title`, `body`, `audience` ∈ `INTERNAL|CUSTOMER`, `status` ∈ `DRAFT|PUBLISHED|WITHDRAWN`, `created_at/by`, `published_at`, `withdrawn_at/reason`.
- Aucune donnée métier ERP, aucun accès à une base client : le diagnostic ne lit que les tables déjà reçues par le CC (`cc_installation_telemetry`, `cc_installation_registry`, `cc_installation_component`).

### D-L9.3-02 — Tickets, numérotation et SLA dérivés

- `POST /operator/support/tickets` (L1, `SUPPORT_TICKET_CREATE`, audit `SUPPORT_TICKET_CREATED`) : client existant, instance optionnelle devant appartenir au client (`400`), sujet 3..160, description 10..4000, catégorie ∈ 4 valeurs, priorité ∈ `P1|P2|P3|P4`. Numéro `SUP-AAAA-%06d` par année UTC (séquence sous verrou consultatif transactionnel PostgreSQL).
- **SLA** : à la création, `slaResponseDueAt = createdAt + réponse` et `slaResolutionDueAt = createdAt + résolution` — réponse P1 1 h / P2 4 h / P3 8 h / P4 24 h ; résolution P1 8 h / P2 24 h / P3 72 h / P4 120 h. Un changement de priorité **recalcule** les deux échéances depuis `createdAt`.
- **États dérivés** (jamais stockés) : réponse `PENDING|OVERDUE|MET|BREACHED` (MET si première réponse ≤ échéance, BREACHED sinon) ; résolution `PENDING|OVERDUE|MET|BREACHED` (MET si résolue ≤ échéance, BREACHED sinon) ; état global `BREACHED > OVERDUE > CLOSED > MET > ON_TRACK` (MET exige statut `RESOLVED` et réponse + résolution MET).
- `GET /operator/support/tickets` : filtres `status`, `priority`, `customerId`, `instanceId`, `assignedTo`, curseur composite `createdAt|id`, `limit` 1..100 (défaut 50). `GET /operator/support/incidents` : tickets de priorité `P1|P2` non résolus et non clôturés (`status ∉ {RESOLVED, CLOSED}`), même pagination.

### D-L9.3-03 — Cycle de vie, affectation, commentaires, satisfaction

- `POST /operator/support/tickets/{id}/assign` (L2, `SUPPORT_TICKET_ASSIGN`, audit `SUPPORT_TICKET_ASSIGNED`) : opérateur cible `ACTIVE` (`400` sinon), déjà assigné au même opérateur → `409`.
- `POST /operator/support/tickets/{id}/priority` (L2, `SUPPORT_TICKET_PRIORITY`, audit `SUPPORT_TICKET_PRIORITY_CHANGED`) : priorité identique → `409` ; recalcul SLA ; événement `PRIORITY_CHANGED`.
- `POST /operator/support/tickets/{id}/comments` (L1, `SUPPORT_TICKET_COMMENT`, audit `SUPPORT_TICKET_COMMENTED`) : corps 1..4000, drapeau `customerVisible` (défaut faux), événement `COMMENT` ; le **premier** commentaire pose `firstResponseAt` et l'événement `FIRST_RESPONSE` (`via: COMMENT`).
- `POST /operator/support/tickets/{id}/status` (L2, `SUPPORT_TICKET_STATUS`, audit `SUPPORT_TICKET_STATUS_CHANGED`) : transitions `OPEN → IN_PROGRESS|WAITING_CUSTOMER|RESOLVED` ; `IN_PROGRESS ↔ WAITING_CUSTOMER` ; `IN_PROGRESS|WAITING_CUSTOMER → RESOLVED` ; `RESOLVED → CLOSED|IN_PROGRESS` ; `CLOSED` terminal ; cible identique ou transition invalide → `409`. `RESOLVED` exige `resolutionSummary` 8..1000 et pose `resolvedAt` ; `CLOSED` pose `closedAt` ; la **première** transition vers un statut autre que `IN_PROGRESS` sans réponse préalable pose `firstResponseAt` (`via: <statut>`).
- `POST /operator/support/tickets/{id}/satisfaction` (L1, `SUPPORT_TICKET_SATISFACTION`, audit `SUPPORT_TICKET_SATISFACTION_RECORDED`) : score 1..5, commentaire ≤ 1000 optionnel ; uniquement ticket `RESOLVED|CLOSED` (`409` sinon), **une seule fois** (`409` si déjà enregistrée).
- Un ticket `CLOSED` refuse en `409` toute assignation, changement de priorité, commentaire, changement de statut, consentement ou intervention. Revenir à `IN_PROGRESS` depuis `RESOLVED` efface `resolvedAt` et `resolutionSummary`.

### D-L9.3-04 — Diagnostic sous consentement temporaire

- `POST /operator/support/tickets/{id}/diagnostic-consents` (L2, `SUPPORT_CONSENT_GRANT`, audit `SUPPORT_DIAGNOSTIC_CONSENT_GRANTED`, référence `support-consent:<uuid>`) : ticket non `CLOSED`, instance du **client du ticket** (`400`), `scope` ∈ `TELEMETRY|REGISTRY|ALL`, `validUntil` ISO-8601 strictement futur et **≤ 7 jours** (`400`), un seul consentement `ACTIVE` par `(ticket, instance)` — y compris expiré non révoqué → `409`.
- `POST /operator/support/diagnostic-consents/{id}/revoke` (L2, `SUPPORT_CONSENT_REVOKE`, audit `SUPPORT_DIAGNOSTIC_CONSENT_REVOKED`) : `ACTIVE → REVOKED`, déjà révoqué → `409`.
- `GET /operator/support/tickets/{id}/diagnostics` (lecture) : pour chaque consentement **actif à l'instant présent** (`status = ACTIVE`, `validFrom ≤ now < validUntil`), renvoie en lecture seule la télémétrie et/ou les instantanés de registry **déjà reçus** pour cette instance selon le périmètre (`TELEMETRY`, `REGISTRY`, `ALL`). Chaque lecture est auditée `SUPPORT_DIAGNOSTIC_VIEWED` (numéro de ticket, nombre de consentements actifs). Un consentement révoqué ou expiré ne donne plus rien ; l'expiration est dérivée à la lecture.
- Le consentement est accordé et révoqué par l'opérateur (saisie du consentement obtenu hors du CC) : ce n'est pas un consentement signé par le client final. Aucune session distante, aucune commande, aucune écriture sur l'instance.

### D-L9.3-05 — Interventions

- `POST /operator/support/tickets/{id}/interventions` (L1, `SUPPORT_INTERVENTION_CREATE`, audit `SUPPORT_INTERVENTION_CREATED`) : ticket non `CLOSED`, instance optionnelle du client du ticket, `kind` ∈ `REMOTE_SESSION|ON_SITE|GUIDANCE|CONFIGURATION`, résumé 8..500, `startedAt` optionnel ISO (défaut maintenant, jamais futur → `400`) ; création `PLANNED`.
- `POST /operator/support/interventions/{id}/complete` (L2, `SUPPORT_INTERVENTION_COMPLETE`, audit `SUPPORT_INTERVENTION_COMPLETED`) : `PLANNED → COMPLETED`, compte rendu 8..2000, `endedAt` optionnel (défaut maintenant ; ≥ `startedAt` et jamais futur → `400`) ; non `PLANNED` → `409`.
- `POST /operator/support/interventions/{id}/cancel` (L2, `SUPPORT_INTERVENTION_CANCEL`, audit `SUPPORT_INTERVENTION_CANCELLED`) : `PLANNED → CANCELLED`, motif ; non `PLANNED` → `409`.
- Une intervention est une **déclaration tracée** d'une assistance réalisée ou prévue ; le CC n'établit aucune connexion à distance et n'exécute aucune action sur l'instance.

### D-L9.3-06 — Base de connaissance

- `GET /operator/support/articles` : filtres `audience` ∈ `INTERNAL|CUSTOMER`, `status` ∈ `DRAFT|PUBLISHED|WITHDRAWN`, curseur `createdAt|id`, `limit` 1..100.
- `POST /operator/support/articles` (L1, `SUPPORT_ARTICLE_CREATE`, audit `SUPPORT_ARTICLE_CREATED`) : `slug` normalisé en minuscules puis `^[a-z][a-z0-9-]{1,59}$` (`400`), titre 3..160, corps 8..10000, audience ∈ `INTERNAL|CUSTOMER`, slug unique (`409`) ; création `DRAFT`.
- `POST /operator/support/articles/{id}/publish` (L2, `SUPPORT_ARTICLE_PUBLISH`, audit `SUPPORT_ARTICLE_PUBLISHED`) : `DRAFT → PUBLISHED` ; non `DRAFT` → `409`.
- `POST /operator/support/articles/{id}/withdraw` (L2, `SUPPORT_ARTICLE_WITHDRAW`, audit `SUPPORT_ARTICLE_WITHDRAWN`) : `PUBLISHED → WITHDRAWN`, motif ; non `PUBLISHED` → `409`.

### D-L9.3-07 — Tableau de bord, incidents et historique client

- `GET /operator/support/overview` (lecture) : `tickets` (total, ouverts, non assignés ouverts, incidents ouverts, résolus 30 derniers jours, `byStatus`/`byPriority`/`byCategory` avec zéros), `sla` (violations globales/réponse/résolution, durées moyennes de première réponse et de résolution), `satisfaction` (nombre, moyenne), `diagnostics` (consentements actifs/total), `interventions` et `articles` (total + par statut avec zéros), `monthly` (6 points mensuels UTC : créés, résolus, clôturés).
- `GET /operator/support/customers/{customerId}/history` (lecture) : client (`404` s'il n'existe pas), totaux (tickets, ouverts, incidents ouverts `P1|P2` non résolus/clôturés, consentements actifs), satisfaction (réponses, moyenne), 20 derniers tickets (création décroissante), 20 dernières interventions du client, articles `CUSTOMER` publiés (20 max) ; chaque ticket porte ses états SLA dérivés.

### D-L9.3-08 — Modèle d'opération, idempotence et audit

- Les 14 mutations suivent le modèle d'opération administrative : CSRF → `Idempotency-Key` (`400 CC.IDEMPOTENCY_REQUIRED`) → rejeu **avant** step-up (même résultat `200`) → step-up TOTP (`403 CC.STEP_UP_REQUIRED`) → motif 8..500 → opération `L1` ou `L2` → audit corrélé. Clé réutilisée pour une autre opération → `409 CC.CONFLICT`.
- Opérations : `SUPPORT_TICKET_CREATE` (L1), `SUPPORT_TICKET_ASSIGN` (L2), `SUPPORT_TICKET_PRIORITY` (L2), `SUPPORT_TICKET_COMMENT` (L1), `SUPPORT_TICKET_STATUS` (L2), `SUPPORT_TICKET_SATISFACTION` (L1), `SUPPORT_CONSENT_GRANT|REVOKE` (L2), `SUPPORT_INTERVENTION_CREATE` (L1), `SUPPORT_INTERVENTION_COMPLETE|CANCEL` (L2), `SUPPORT_ARTICLE_CREATE` (L1), `SUPPORT_ARTICLE_PUBLISH|WITHDRAW` (L2). Références d'idempotence : `support-ticket:<uuid>`, `support-consent:<uuid>`, `support-intervention:<uuid>`, `support-article:<uuid>`.
- Audits : `SUPPORT_TICKET_CREATED|ASSIGNED|PRIORITY_CHANGED|COMMENTED|STATUS_CHANGED|SATISFACTION_RECORDED`, `SUPPORT_DIAGNOSTIC_CONSENT_GRANTED|REVOKED`, `SUPPORT_DIAGNOSTIC_VIEWED`, `SUPPORT_INTERVENTION_CREATED|COMPLETED|CANCELLED`, `SUPPORT_ARTICLE_CREATED|PUBLISHED|WITHDRAWN` (aucun secret ; métadonnées : identifiant d'opération, numéro de ticket, identifiants, états, aucun contenu de télémétrie).
- Aucun champ inconnu accepté, énumérations fermées, listes bornées (`events` 500 max, consentements et interventions 100 max par détail de ticket).

### D-L9.3-09 — Console Angular

- Page `/support` (navigation principale, après Marketplace) : tableau de bord (cartes, répartitions, activité 6 mois), création et filtres de tickets, détail du ticket sélectionné (SLA, assignation, priorité, statut avec résumé de résolution, commentaire visible client, satisfaction, événements, consentements, diagnostic, interventions), base de connaissance (création, publication, retrait), historique client recherché par identifiant. Chaque action sensible demande motif + code TOTP, utilise `Idempotency-Key`, rafraîchit les vues et affiche les erreurs RFC 9457.

### D-L9.3-10 — Limites conservées

- Pas de session distante réelle, pas de prise de main, pas de collecte de diagnostic à la demande : le diagnostic lit uniquement les données déjà reçues par le CC et ne transmet rien à l'instance.
- Pas de portail client ni de messagerie (e-mail, chat) : les commentaires sont des notes opérateur internes ou visibles client, sans envoi automatique.
- Le consentement de diagnostic est un enregistrement opérateur chronologique à fenêtre courte et révocable, non un consentement signé par le client final ; aucune donnée métier ERP, aucune base client, aucun accès SQL hors base admin du CC.

## Preuves (base jetable uniquement)

- Suite `tools/gate6/support-e2e.mjs` : **98 contrôles sur 98** sur base dédiée `authority_cc_gate6_support` (conteneur `cc-gate6-pg`, port 5441, jamais la production) — migrations V1–V11, tickets (idempotence, step-up, validation, numérotation `SUP-AAAA-%06d`, SLA par priorité), listes/filtres/curseur/incidents, assignation, priorité et recalcul SLA, commentaires/première réponse/transitions/résolution/clôture/satisfaction/réouverture/refus `409` d'un ticket clôturé, consentements de diagnostic (périmètres `TELEMETRY|REGISTRY|ALL`, fenêtre ≤ 7 jours, doublon `409`, révocation, audits `SUPPORT_DIAGNOSTIC_VIEWED`), interventions (création, clôture, annulation, validations, `409`), articles (slug, doublon, publication, retrait), historique client (totaux, 20 derniers, articles publiés, client inconnu `404`), tableau de bord (répartitions, SLA, satisfaction, consentements, interventions, articles, 6 mois), comptages d'opérations et d'audits.
- Backend : `./mvnw test` (130 tests, 0 échec ; dont `SupportCodesTest` et `ArchitectureTest` étendu au domaine `support`) ; `./mvnw package` OK. Frontend : `npm run build` OK. Documentation : `node tools/check-docs.mjs` OK.
- Suites existantes rejouées sur migrations V1–V11 : `tools/gate6/e2e.mjs` **42/42**, `tools/gate6/identity-e2e.mjs` **88/88**, `tools/gate6/marketplace-e2e.mjs` **66/66**.
- **La CI GitHub Actions n'est pas revendiquée** (facturation du compte, jobs bloqués avant démarrage) : preuves locales uniquement.

## Conséquences

- Le périmètre L9 est complet : facturation (L9.1), Marketplace (L9.2), Support (L9.3).
- Les suites `tools/gate6/e2e.mjs`, `identity-e2e.mjs` et `marketplace-e2e.mjs` attendent désormais les migrations V1–V11.
- Le diagnostic à distance reste borné aux données déjà reçues et à une fenêtre de consentement de 7 jours ; l'assistance exécutée sur l'instance reste hors du CC et seulement déclarée.

## Références

- [`docs/contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md), [`docs/contracts/control-v1.openapi.yaml`](../contracts/control-v1.openapi.yaml)
- [`docs/blueprint/DATA-MODEL-CC.md`](../blueprint/DATA-MODEL-CC.md), [`docs/blueprint/THREAT-MODEL.md`](../blueprint/THREAT-MODEL.md)
- [`docs/RISK-REGISTER.md`](../RISK-REGISTER.md), [`docs/PLAN-LOTS.md`](../PLAN-LOTS.md)
- [`docs/adr/CC-ADR-012-telemetrie-commandes-allowlistees.md`](CC-ADR-012-telemetrie-commandes-allowlistees.md), [`docs/adr/CC-ADR-013-registry-gouvernance-manifestes-release.md`](CC-ADR-013-registry-gouvernance-manifestes-release.md), [`docs/adr/CC-ADR-015-facturation-domaine-separe.md`](CC-ADR-015-facturation-domaine-separe.md), [`docs/adr/CC-ADR-018-marketplace.md`](CC-ADR-018-marketplace.md)
