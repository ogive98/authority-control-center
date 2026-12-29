# CC-ADR-037 — Facturation avancée : TVA/CGV, avoirs, relances, multi-devise, export comptable (L27)

- **Statut** : Accepted (owner-delegated, 2026-12-29)
- **Contexte** : la facturation L9.1 (CC-ADR-015) couvre offres, abonnements, factures, encaissements manuels et tableau de bord. Le lot L27 ajoute les règles nécessaires à une exploitation commerciale réelle : mention TVA et version des CGV à l'émission, avoirs plafonnés au solde restant, relances manuelles et planifiées bornées à trois niveaux, paiements en devise cohérente et export comptable CSV déterministe et audité.
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur base jetable.

## Contexte et choix de périmètre

- La tranche est livrée **dans le Control Center** (backend, console Angular, preuves Gate 6, documentation). Aucun fichier de `authority-pro` ni du legacy n'est créé ou modifié.
- **Migration additive V21** (`V21__billing_advanced.sql`) : colonne `cc_billing_invoice.cgv_version` (nullable), tables `cc_billing_credit_note` et `cc_billing_reminder`, index de lecture. La chaîne Flyway passe à **V1–V21**.
- **Hors périmètre explicite** : paiement en ligne, conversion de devise/taux de change, facturation électronique/NF525, connecteur comptable tiers, rédaction juridique des CGV (seules la version et son acceptation sont tracées).
- **Règles de domaine pures** dans `billing/domain`, testées par JUnit et sans dépendance Spring : `VatRules`, `CreditNoteRules`, `DunningRules`, `MultiCurrencyRules`, `AccountingExportCsv`.

## Décisions

### D-L27-01 — TVA et version des CGV à l'émission

- `BillingService.resolveCgvVersion` retient `cgvVersion` fourni ou `CC_BILLING_CGV_VERSION` (défaut `2026.1`), validé par `VatRules.requireCgvVersion` : 1 à 20 caractères non vides ; vide ou invalide → `400 CC.VALIDATION_FAILED`.
- La facture expose `cgvVersion`, `creditedMinor`, `balanceMinor` (net des paiements et avoirs) et `vatMention` (`TVA <taux> % : <montant> <devise>`, arrondi `HALF_UP`).
- L'audit `BILLING_INVOICE_ISSUED` conserve `cgvVersion` dans ses métadonnées ; l'échéance par défaut reste `today + CC_BILLING_DEFAULT_DUE_DAYS` (30 jours).

### D-L27-02 — Avoirs bornés au solde restant

- `POST /control/v1/operator/billing/invoices/{id}/credit-notes` exige step-up TOTP et `Idempotency-Key` (opération `BILLING_CREDIT_NOTE_ISSUE`), motif 8–500, sous-total strictement positif.
- Sous verrou de la facture : statut `ISSUED` obligatoire (`409` sur `DRAFT`, `PAID`, `VOID`), solde restant `total - paid - credited` strictement positif, total avoir (`subtotal + TVA au taux de la facture`, arrondi `HALF_UP`) ≤ solde restant. Numérotation annuelle `AV-AAAA-%06d` par séquence applicative protégée par verrou consultatif.
- Audit `OPERATOR CREDIT_NOTE_ISSUED` (cible `BILLING_CREDIT_NOTE`, métadonnées `operationId`, `invoiceId`, `invoiceNumber`, `number`, `subtotalMinor`, `taxMinor`, `totalMinor`, `currency`). Rejeu idempotent : même avoir, aucune nouvelle opération ; clé réutilisée pour une autre opération → `409`.
- Une facture créditée ou payée ne peut plus être annulée (`409 Invoice with issued credit notes cannot be voided`). Listes paginées `GET /credit-notes` (curseur `issuedAt|id`, filtres `edition`, `invoiceId`, `customerId`) et détail `GET /credit-notes/{id}`.

### D-L27-03 — Encaissements multi-devise sans conversion

- Le paiement accepte une devise optionnelle ; vide → devise de la facture, invalide → `400 Payment currency is invalid`, différente de la facture → `400 Payment currency must match invoice currency` via `MultiCurrencyRules.requireSameCurrency`.
- Le solde est net des avoirs : un dépassement répond `409 Payment exceeds invoice balance (N CUR)` ; solde nul → `PAID` ; facture déjà payée → `409 Invoice is already paid`.

### D-L27-04 — Relances manuelles et planificateur

- Relance manuelle `POST /control/v1/operator/billing/invoices/{id}/reminders` : step-up + `Idempotency-Key` (opération `BILLING_REMINDER_SEND`), éligibilité `ISSUED`, échéance strictement passée, solde net > 0 (`DunningRules.eligible`), sinon `409 Invoice is not eligible for dunning`. Niveau manuel suivant = max existant + 1, borné à 3 (`409 Maximum reminder level already reached`), `trigger_type = MANUAL`, `created_by` = opérateur. Audit `OPERATOR INVOICE_REMINDER_SENT` (cible `BILLING_INVOICE`, métadonnées `operationId`, `reminderId`, `number`, `level`, `trigger`, `overdueDays`).
- `BillingDunningScheduler` s'exécute selon `CC_BILLING_DUNNING_INTERVAL_MS` (défaut 3600000) après `CC_BILLING_DUNNING_INITIAL_DELAY_MS` (défaut 60000), désactivable par `CC_BILLING_DUNNING_ENABLED=false`, et traite au plus `CC_BILLING_DUNNING_BATCH_SIZE` (défaut 500) candidats `ISSUED`, échéance passée, solde net > 0. Pour chaque candidat verrouillé et relu, il crée les niveaux manquants dus selon `CC_BILLING_DUNNING_DAYS` (défaut `7,14,30`) sans jamais dépasser 3, avec `trigger_type = AUTOMATIC`, `created_by` nul et motif `Relance automatique niveau <n> (J+<jours>)`. Audit `SYSTEM` (`actorId` `dunning-scheduler`) `INVOICE_REMINDER_SENT` par relance. La contrainte `UNIQUE (invoice_id, level)` garantit l'absence de doublon.
- `GET /control/v1/operator/billing/invoices/{id}/reminders` retourne l'historique ordonné (`created_at asc, level asc`), `404` si la facture n'existe pas.

### D-L27-05 — Export comptable CSV déterministe et audité

- `GET /control/v1/operator/billing/accounting-export?from=&to=&currency=` (permission `read`) valide la plage (`from`/`to` obligatoires, `from ≤ to`, ≤ 366 jours) et la devise optionnelle normalisée en majuscules (`400 CC.VALIDATION_FAILED` sinon).
- Sources : factures `ISSUED|PAID` (`entryDate` = date d'émission UTC, référence = `cgv_version`), avoirs (montants négatifs, référence = motif) et paiements (`received_on` dans la plage, montants HT/TVA/taux nuls, `totalMinor` positif, référence `METHOD[:reference]`). Tri déterministe : devise, date, type (`INVOICE`, `CREDIT_NOTE`, `PAYMENT`), numéro, numéro de facture.
- CSV `AccountingExportCsv` : en-tête `entryDate,type,number,invoiceNumber,customerName,currency,subtotalMinor,taxRateBp,taxMinor,totalMinor,reference`, RFC 4180, CRLF, neutralisation des préfixes de formule. Plafond `CC_BILLING_ACCOUNTING_EXPORT_MAX_ROWS` (défaut 10000) avec troncature signalée.
- Réponse `200 text/csv; charset=UTF-8` avec `Content-Disposition: attachment; filename="billing-accounting-<from>-<to>.csv"`, `X-Report-Row-Count`, `X-Report-Truncated`, `X-Export-SHA256`, `Cache-Control: no-store`. Audit `OPERATOR ACCOUNTING_EXPORT_GENERATED` (cible `BILLING`/`accounting-export`, métadonnées `from`, `to`, `currency`, `rowCount`, `truncated`, `sha256`).

### D-L27-06 — Console, contrats et documentation

- Console **Facturation** : sections Avoirs (émission, liste, détail), Relances (manuelle + historique), Export comptable (période/devise), champs TVA/CGV sur l'émission de facture.
- OpenAPI `0.27.0-draft` : chemins `credit-notes`, `reminders`, `accounting-export` et schémas `CreditNoteRequest`, `BillingCreditNote`, `BillingCreditNotesPage`, `BillingReminder` ; `CONTRACTS-CONTROL-V1.md` §3.26 ; blueprint architecture/modèle de données/menaces (`T-47`), registre des risques (`R-28`), plan des lots (L27), Gate 6 (item 20), README, `.env.example`, runbook `docs/runbooks/BILLING.md`.
- Toutes les chaînes de versions codées en dur (`tools/gate6/*.mjs`, `MigrationQualificationTest`, docs d'état) passent à V1–V21.

## Conséquences

- La facturation du Control Center couvre TVA/CGV, avoirs, relances et export comptable avec des invariants testés côté domaine et en base, sans conversion de devise ni connecteur externe.
- R-28 est accepté et documenté : le contenu fiscal et juridique (rédaction des CGV, TVA applicable selon le pays, certification comptable, facturation électronique) reste à la charge du propriétaire.
- Les données V21 sont additives et sans impact sur les lots précédents ; le planificateur est désactivable par configuration.

## Preuves (2026-12-29, base jetable `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/billing-advanced-e2e.mjs` : **114/114** (exit 0, base `authority_cc_gate6_billing_advanced`, HTTP 8126). Couverture : migrations V1–V21 et tables/colonne ; refus anonyme ; TVA/CGV (version vide/invalide/trop longue, défaut `2026.1`, explicite `2026.2`, mention `TVA 20 % : 6.67 EUR` et `TVA 10 % : 5.00 USD`, audit `BILLING_INVOICE_ISSUED`) ; multi-devise (devise de paiement absente/`eur`/USD croisée, devises invalides, soldes nets) ; avoirs (idempotence, step-up, motif, sous-total, plafond, statuts `DRAFT`/`PAID`/`VOID`, numéros `AV-2026-000001`→`000005`, annulation refusée, audit `CREDIT_NOTE_ISSUED`) ; relances manuelles niveaux 1→3 avec rejeu, plafond et audit `INVOICE_REMINDER_SENT` ; lecture, filtres, pagination et 404 ; export comptable (en-tête exact, CRLF, troncature `maxRows=5`, SHA-256, déterminisme, ventilation USD, lignes facture/avoir/paiement, validations 400, audit `ACCOUNTING_EXPORT_GENERATED`) ; planificateur (`AUTOMATIC` niveaux 1..3, complément du niveau manuel, absence de doublon, exclusions PAID/créditée/VOID/non échue, audit `SYSTEM` `dunning-scheduler`) ; vérification hors ligne de la chaîne d'audit `AUDIT_CHAIN_OK` ; contrôles statiques console, ADR, OpenAPI `0.27.0-draft`, CONTRACTS, blueprints, risques, plan, Gate 6, runbook, README, `.env.example`, BACKUP-RESTORE et ADR-034 alignés `V1–V21`.
- Backend : `./mvnw -B test` — **255 tests, 0 échec, 0 erreur, 1 skip** (dont `VatRulesTest`, `CreditNoteRulesTest`, `DunningRulesTest`, `MultiCurrencyRulesTest`, `AccountingExportCsvTest` et `MigrationQualificationTest` étendu à `cc_billing_credit_note`/`cc_billing_reminder`) ; `./mvnw -B -DskipTests package` vert.
- Frontend : `npm run build` vert (sortie `frontend/dist/control-center`) ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.27.0-draft` validé avec PyYAML (182 chemins, 271 schémas).
- Non-régression des vingt suites Gate 6 : `e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42, `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46, `audit-anchor-e2e` 55/55, `secret-vault-e2e` 58/58, `backup-pra-e2e` 60/60 (assertions de schéma portées à 21), `external-supervision-e2e` 60/60 (ADR-034 alignée sur V1–V21), `runtime-client-protection-e2e` 40/40, `agent-mtls-pki-e2e` 43/43.
- `tools/gate6/restore-rollback-test.mjs` : **20/20**, schéma courant 21, RTO mesuré **24 563 ms** (cible 4 h), horodatage 2026-12-29T07:30:29.001Z.
- Voir aussi [`runbooks/BILLING.md`](../runbooks/BILLING.md), [`contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
