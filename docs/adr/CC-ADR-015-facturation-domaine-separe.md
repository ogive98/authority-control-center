# CC-ADR-015 — Facturation : domaine commercial autonome, séparé du métier ERP

- **Statut** : Accepted (2026-12-19)
- **Portée** : lot L9.1 — facturation du Control Center : offres et tarifs, abonnements, factures (brouillon → émise → payée/annulée), encaissements manuels, tableau de bord (MRR/ARR, encours, taux d'encaissement, activité mensuelle) ; hors pilote AUTHORITY PRO, sans impact Gate 6
- **Traçabilité** : décisions **owner-delegated** (2026-12-19). Le propriétaire a délégué les décisions recommandées (« prends les décisions recommandées à ma place, ne te bloque pas ») ; elles sont consignées comme `design-only` — aucune acceptation ADR formelle distincte n'est revendiquée.
- **Contexte** : le registre du pack (DEC-014) pose que la facturation est un **domaine séparé du métier ERP** : le Control Center facture l'abonnement à la plateforme (offres, abonnements, factures, encaissements), jamais les données comptables des clients. Le plan par lots place L9.1 en phase 9 « Commercial / support » (hors pilote, aucun gate métier). Les modules de licences/entitlements existants portent le droit d'usage technique ; la facturation porte le flux commercial, sans couplage automatique : une facture impayée ne révoque pas une licence dans ce lot, et une licence n'est pas la condition d'une facture.

## Décisions

### D-L9-01 — Domaine séparé, base du CC, aucune donnée métier client

- Nouveau module autonome `com.authority.cc.billing` (`domain/`, `application/`, `infrastructure/persistence`, `infrastructure/http`), tables propres `cc_billing_*` (migration V7), aucune clé étrangère vers une base AUTHORITY PRO ni vers le Runtime. Seules références croisées (base admin du CC) : `cc_platform_customer(id)` pour l'abonné et `cc_edition(code)` pour la dimension édition (nul = offre/abonnement global applicable à toutes éditions).
- **Aucun connecteur de paiement, aucune donnée de carte, aucun secret de prestataire, aucune donnée comptable ERP** : les encaissements sont saisis manuellement par un opérateur (virement, espèces, chèque, autre) comme constat de trésorerie, sans rapprochement bancaire.
- Aucun module du socle AUTHORITY PRO n'est modifié ; aucune écriture hors base admin du CC ; aucun shell ni script.

### D-L9-02 — Modèle et calculs (`billing.domain` pur, testé ArchUnit)

- **Montants en unités mineures entières** (`long`, centimes) et devise ISO 4217 à 3 lettres majuscules (`^[A-Z]{3}$`) ; aucun flottant dans les calculs. Arrondis `BigDecimal` `HALF_UP` au centime.
- **Offre** (`cc_billing_plan`) : `code` normalisé minuscule `^[a-z][a-z0-9-]{1,39}$` unique, `name` ≤ 120, `edition_code` nullable (doit exister et être active à la création ; retirer l'édition ne réécrit pas l'offre), `currency`, `interval` ∈ `MONTHLY|YEARLY`, `unit_amount_minor` ≥ 0 ≤ 10¹¹, **taux de TVA unique** `tax_rate_bp` en points de base 0..3000 (0..30 %), `status` ∈ `ACTIVE|RETIRED` (retrait motivé, offre retirée non souscriptible mais abonnements existants facturables).
- **Abonnement** (`cc_billing_subscription`) : client `ACTIVE` et offre `ACTIVE` requis, `quantity` 1..1000 (défaut 1), `starts_on` (défaut date du jour UTC), `status` ∈ `ACTIVE|ENDED` ; snapshot de `edition_code` = celui de l'offre à la création. Résiliation : `ends_on = max(today, starts_on)`, abonnement `ENDED` non facturable (contrôle applicatif).
- **MRR normalisé** : `monthlyMinor = unit_amount_minor × quantity` pour `MONTHLY`, `unit_amount_minor × quantity / 12` arrondi `HALF_UP` au centime pour `YEARLY` ; **ARR** = MRR × 12 (par devise). Un abonnement `ENDED` sort du MRR/ARR.
- **Taux d'encaissement** par devise : `paid / invoiced × 100` arrondi à 0,1 (`null` affiché « — » si aucun montant facturé) ; encours = `Σ(total - payé)` ; encours en retard = `Σ(total - payé)` des factures `ISSUED` dont l'échéance est strictement antérieure à aujourd'hui (UTC) et le solde > 0.
- **Facture** (`cc_billing_invoice`) : snapshot complet (client, offre, devise, périodicité, prix unitaire, quantité, taux de TVA, période) ; `subtotal = unit × quantity`, `tax = round(subtotal × tax_rate_bp / 10000)`, `total = subtotal + tax` ; contrainte SQL `total_minor = subtotal_minor + tax_minor` et `period_end > period_start`. `overdue` est **dérivé** (`status=ISSUED`, échéance passée, solde > 0), jamais stocké.

### D-L9-03 — Cycle de vie, unicité de période et numérotation

- **Offres** : création (`BILLING_PLAN_CREATED`, risque L1), retrait (`BILLING_PLAN_RETIRED`, L2 ; 409 si déjà retirée).
- **Abonnements** : création (`BILLING_SUBSCRIPTION_CREATED`, L2), résiliation (`BILLING_SUBSCRIPTION_ENDED`, L2 ; 409 si déjà résilié).
- **Factures** : génération explicite d'un brouillon (`BILLING_INVOICE_CREATED`, L2 ; contrôle `period_start ≥ starts_on` de l'abonnement, `period_end > period_start`). **Une seule facture non annulée par abonnement et par début de période** (index unique partiel `(subscription_id, period_start) WHERE status <> 'VOID'` ; violation → 409 « Invoice already exists for this billing period »). Une facture `VOID` libère la période.
- **Numérotation** `INV-AAAA-%06d` séquentielle par année UTC, allouée sous verrou consultatif de transaction (`pg_advisory_xact_lock(hashtext('cc_billing_invoice_number'))`), unique.
- **Émission** (`BILLING_INVOICE_ISSUED`, L2) : verrou de ligne `SELECT … FOR UPDATE` ; uniquement depuis `DRAFT` (sinon 409) ; échéance explicite non passée ou défaut `today + cc.billing.default-due-days` (30 jours, surcharge `CC_BILLING_DEFAULT_DUE_DAYS`). Facture émise immuable.
- **Annulation** (`BILLING_INVOICE_VOIDED`, L2) : autorisée depuis `DRAFT` ou `ISSUED` sans aucun paiement ; refusée si `PAID` (409), déjà `VOID` (409), ou paiement enregistré (409).
- **Paiements manuels** (`cc_billing_payment`, `BILLING_PAYMENT_RECORDED`, L2) : méthode ∈ `BANK_TRANSFER|CASH|CHECK|OTHER`, montant > 0, référence ≤ 120, note ≤ 300, date de réception ≤ aujourd'hui (défaut aujourd'hui) ; facture `DRAFT` refusée (409), `VOID` refusée (409), `PAID` refusée (409), dépassement du solde refusé (409 `Payment exceeds invoice balance`). Paiements partiels cumulés ; solde nul → facture `PAID` + `paid_at`. La devise du paiement est celle de la facture.

### D-L9-04 — Contrat opérateur (`0.7.0-draft`, 13 endpoints, ajouts uniquement)

- Base `/control/v1/operator/billing`, session opérateur ; lectures sous `OperatorGuard.requireRead` (permission `read`) ; mutations sous `requireWrite` + CSRF + `X-Step-Up-Code` (TOTP) + `Idempotency-Key` (rejeu avant contrôle step-up ; clé réutilisée pour un autre type d'opération → 409 ; clé absente/invalide → 400 `CC.IDEMPOTENCY_REQUIRED`) + motif 8..500. Chaque mutation crée une `operation` (L1/L2) et un `audit_record` corrélé.
- Lectures : `GET /overview?edition=`, `GET /plans`, `GET /subscriptions`, `GET /invoices`, `GET /invoices/{id}`. Mutations : `POST /plans`, `POST /plans/{id}/retire`, `POST /subscriptions`, `POST /subscriptions/{id}/end`, `POST /invoices`, `POST /invoices/{id}/issue`, `POST /invoices/{id}/void`, `POST /invoices/{id}/payments`.
- **Filtre d'édition** : une offre/abonnement/facture `edition_code` nul (global) s'applique à toutes les éditions et reste inclus dans un filtre d'édition (`edition_code = ? OR edition_code IS NULL`) ; la vue consolidée n'applique aucun filtre. Le rattachement d'édition des factures suit le snapshot de l'abonnement.
- **Pagination curseur** composite `instant|uuid` (tri `createdAt`/`recordedAt` décroissant puis `id` décroissant), `limit` 1..100 (défaut 50), curseur invalide → 400. Statuts de filtre inconnus → 400 ; paramètre UUID mal typé → 400 `CC.VALIDATION_FAILED`.
- **Overview** : `{ generatedAt, edition?, revenue[{ currency, mrrMinor, arrMinor, activeSubscriptions, monthlySubscriptions, yearlySubscriptions }], plans{ total, active, retired }, subscriptions{ total, active, ended }, invoices{ total, byStatus (DRAFT/ISSUED/PAID/VOID complétés à zéro), overdue, balances[{ currency, invoicedMinor, paidMinor, outstandingMinor, overdueMinor, collectionRatePercent? }] }, payments{ last30d[{ currency, count, totalMinor }], recent[≤ 10] }, monthly[6 mois UTC, facturé TTC par mois d'émission ISSUED/PAID, encaissé par date de réception] }`. `balances` et `monthly` sont par devise, jamais additionnés entre devises.
- **Supervision** : `SupervisionStore` rattache les opérations `BILLING_PLAN`, `BILLING_SUBSCRIPTION`, `BILLING_INVOICE` à l'édition de leur cible (jointure), sans nouvelle table ; ces opérations apparaissent dans l'historique et les alertes/indicateurs existants.

### D-L9-05 — Console « Facturation » et tests

- Onglet « Facturation » (`/facturation`, entre Releases et Audit) : bandeau de périmètre (édition + mention DEC-014 « domaine autonome, séparé du métier ERP ; aucun connecteur de paiement »), 3 cartes KPI encadrées (Revenu récurrent MRR/ARR par devise, jauge mensuel/annuel ; Factures avec jauge de taux d'encaissement à seuils 90 %/70 % et encours/retard ; Encaissements 30 jours et derniers paiements), activité mensuelle 6 mois en barres facturé/encaissé avec sélecteur de devise, formulaires et tableaux offres, abonnements, factures (filtres statut/retard), panneau détail facture avec historique des paiements et actions contextuelles (émettre, encaisser, annuler). Clés d'idempotence générées par formulaire, conservées en cas d'échec et libérées au succès ; gardes anti-courses par séquence ; rechargement complet après mutation.
- Tests : unitaires domaine (`BillingMathTest`, `cc_billing_*` ajoutés au test de qualification des migrations), ArchUnit (`billing.domain` pur), E2E API sur pile PostgreSQL jetable (authentification/CSRF/step-up/idempotence/rejeu, refus 400/403/404/409, numérotation, unicité de période, paiements partiels/total/dépassement, annulation, pagination, filtres d'édition, overview MRR/arrondis/balances/mensuel, attribution d'édition en supervision) et E2E navigateur (rendu, création offre/abonnement/facture, émission, paiement, annulation, filtres, capture réelle).

### D-L9-06 — Différés (hors périmètre de L9.1, non revendiqués)

- Renouvellement automatique et relances impayés (scheduler), paiements en ligne et connecteurs PSP, données de carte, prélèvement SEPA, rapprochement bancaire.
- TVA multi-juridictions / exonérations / autoliquidation (un seul taux par offre ici) ; avoirs, remboursements et notes de crédit.
- Export comptable, reconnaissance du revenu (IFRS 15), multi-devises comptables et taux de change.
- Notifications externes (e-mail/webhooks), portail client, catalogue public, listes de prix/remises/coupons.
- L9.2 Marketplace et L9.3 Support restent des lots distincts non commencés.
- Lien automatique licence/entitlement ↔ facture (activation/suspension) : décision métier ultérieure, non implémenté.

## Conséquences

- Migration **V7** (`cc_billing_plan`, `cc_billing_subscription`, `cc_billing_invoice`, `cc_billing_payment` + index dont l'unicité partielle de période). `application.yml` gagne `cc.billing.default-due-days` (`CC_BILLING_DEFAULT_DUE_DAYS`, défaut 30).
- OpenAPI passe en `0.7.0-draft` (13 chemins `/operator/billing/**`, schémas `Billing*`). `ApiExceptionHandler` mappe les paramètres mal typés (`MethodArgumentTypeMismatchException`) en 400 `CC.VALIDATION_FAILED`.
- Le socle AUTHORITY PRO, l'agent et le Runtime ne sont pas modifiés ; aucune donnée métier client, aucun secret de paiement.

## Références

- CC-ADR-004 (licence/entitlement séparés), CC-ADR-007 (opérations), CC-ADR-008 (contrats/audit), CC-ADR-010 (éditions), CC-ADR-014 (supervision).
- `docs/contracts/CONTRACTS-CONTROL-V1.md` §2 et §3.6, `docs/contracts/control-v1.openapi.yaml` 0.7.0-draft.
- `docs/blueprint/DATA-MODEL-CC.md` §2.6 quater, `docs/INTEGRATION-GAP-ANALYSIS.md` DEC-014.
