# Runbook — facturation avancée (L27, CC-ADR-037)

Ce runbook couvre l'exploitation de la facturation avancée du Control Center : TVA/CGV à l'émission, avoirs, relances manuelles et planifiées, multi-devise sans conversion et export comptable CSV. Il complète [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md) et [`AGENT-MTLS.md`](AGENT-MTLS.md).

## 1. Principes métier

- **TVA/CGV** : chaque facture émise fige la version des CGV (`cgv_version`, défaut `CC_BILLING_CGV_VERSION` = `2026.1`, 1 à 20 caractères non vides) ; une valeur vide ou invalide est refusée en `400 CC.VALIDATION_FAILED`. La mention TVA est calculée à la lecture (`TVA <taux> % : <montant> <devise>`, arrondi `HALF_UP`) et n'est jamais modifiable après émission. L'audit `BILLING_INVOICE_ISSUED` conserve `cgvVersion`.
- **Avoirs** : émis uniquement sur facture `ISSUED` avec un solde restant positif (`total - paiements - avoirs`). Le numéro est séquentiel par année (`AV-AAAA-%06d`), la TVA est recalculée au taux de la facture et le total ne peut dépasser le solde restant (`409 Credit note exceeds remaining invoice balance (N CUR)`). Un avoir n'est jamais modifiable ni supprimable.
- **Annulation** : une facture portant un paiement ou un avoir ne peut plus être annulée (`409 Invoice with issued credit notes cannot be voided`).
- **Encaissements** : la devise optionnelle du paiement doit être identique à celle de la facture (`400 Payment currency must match invoice currency`) ; aucun taux de change n'est appliqué. Le solde est net des avoirs ; un dépassement répond `409 Payment exceeds invoice balance (N CUR)`.
- **Relances** : éligibilité `ISSUED`, échéance strictement passée, solde net > 0. Trois niveaux maximum par facture (`UNIQUE (invoice_id, level)`). Une relance manuelle (`POST .../reminders`, step-up + `Idempotency-Key`, motif 8–500) passe au niveau suivant ; au-delà du niveau 3 : `409 Maximum reminder level already reached`. Le planificateur crée les relances automatiques manquantes d'après `CC_BILLING_DUNNING_DAYS` et les audite en `SYSTEM` (`actorId` `dunning-scheduler`).

## 2. Configuration

| Variable | Défaut | Rôle |
|---|---|---|
| `CC_BILLING_DEFAULT_DUE_DAYS` | `30` | Échéance par défaut d'une facture émise (jours) |
| `CC_BILLING_CGV_VERSION` | `2026.1` | Version des CGV acceptée par défaut à l'émission |
| `CC_BILLING_DUNNING_ENABLED` | `true` | Active le planificateur de relances automatiques |
| `CC_BILLING_DUNNING_INTERVAL_MS` | `3600000` | Délai entre deux passages du planificateur |
| `CC_BILLING_DUNNING_INITIAL_DELAY_MS` | `60000` | Délai avant le premier passage |
| `CC_BILLING_DUNNING_DAYS` | `7,14,30` | Seuils de jours de retard pour les niveaux 1, 2 et 3 |
| `CC_BILLING_DUNNING_BATCH_SIZE` | `500` | Candidats traités au maximum par passage |
| `CC_BILLING_ACCOUNTING_EXPORT_MAX_ROWS` | `10000` | Plafond de lignes de l'export comptable CSV |

Le planificateur est désactivable (`CC_BILLING_DUNNING_ENABLED=false`) sans arrêter l'API ; les relances manuelles restent disponibles.

## 3. Export comptable

`GET /control/v1/operator/billing/accounting-export?from=AAAA-MM-JJ&to=AAAA-MM-JJ&currency=EUR` (session opérateur, permission `read`) :

- `from` et `to` obligatoires, `from ≤ to`, plage maximale de 366 jours ; devise optionnelle normalisée en majuscules (`400 CC.VALIDATION_FAILED` sinon).
- Lignes factures (`ISSUED`/`PAID`, `entryDate` = date d'émission UTC), avoirs (montants négatifs) et paiements (`totalMinor` positif, référence `METHOD[:reference]`), triées par devise, date, type (`INVOICE`, `CREDIT_NOTE`, `PAYMENT`), numéro et numéro de facture.
- En-tête CSV : `entryDate,type,number,invoiceNumber,customerName,currency,subtotalMinor,taxRateBp,taxMinor,totalMinor,reference` ; RFC 4180, fins de ligne CRLF, préfixes de formule neutralisés.
- Réponse `200 text/csv; charset=UTF-8`, `Content-Disposition: attachment; filename="billing-accounting-<from>-<to>.csv"`, `X-Report-Row-Count`, `X-Report-Truncated`, `X-Export-SHA256`, `Cache-Control: no-store`.
- Chaque export est audité `OPERATOR ACCOUNTING_EXPORT_GENERATED` (cible `BILLING`/`accounting-export`, métadonnées `from`, `to`, `currency`, `rowCount`, `truncated`, `sha256`).

Le CSV est un export d'exploitation : il n'est ni une certification fiscale ni un format de facturation électronique. La conservation, la transmission au comptable et les obligations locales de TVA/CGV restent à la charge du propriétaire (R-28).

## 4. Diagnostic des codes

| Situation | Statut | Code / détail |
|---|---|---|
| Version CGV vide ou invalide | 400 | `CC.VALIDATION_FAILED` (`CGV version is required` / `CGV version must be 1 to 20 characters`) |
| Avoir sans clé d'idempotence | 400 | `CC.IDEMPOTENCY_REQUIRED` |
| Avoir ou relance sans step-up TOTP valide | 403 | `CC.STEP_UP_REQUIRED` |
| Clé réutilisée pour une autre opération | 409 | `Idempotency key already used for another operation` |
| Avoir sur facture `DRAFT`/`PAID`/`VOID` | 409 | `Credit note cannot be issued for invoice status <STATUT>` |
| Avoir supérieur au solde restant | 409 | `Credit note exceeds remaining invoice balance (N CUR)` |
| Annulation d'une facture créditée | 409 | `Invoice with issued credit notes cannot be voided` |
| Devise de paiement différente | 400 | `Payment currency must match invoice currency` |
| Devise de paiement invalide | 400 | `Payment currency is invalid` |
| Paiement supérieur au solde net | 409 | `Payment exceeds invoice balance (N CUR)` |
| Relance sur facture non éligible | 409 | `Invoice is not eligible for dunning` |
| Quatrième relance | 409 | `Maximum reminder level already reached` |
| Curseur d'avoir invalide | 400 | `Invalid cursor` |
| Avoir ou facture inconnus | 404 | `CC.NOT_FOUND` |
| Paramètres d'export invalides | 400 | `CC.VALIDATION_FAILED` (`from and to are required`, `from must not be after to`, `Export range cannot exceed 366 days`, `Invalid currency filter`) |

## 5. Retour arrière et exploitation

- Les données V21 sont additives : sauvegarder/restaurer selon [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md) et vérifier la version de schéma **V1–V21**.
- Désactiver le planificateur par `CC_BILLING_DUNNING_ENABLED=false` en cas de comportement inattendu, sans toucher aux relances déjà émises.
- Ne jamais supprimer physiquement factures, avoirs, relances ou paiements : annuler uniquement selon les règles métier et conserver l'audit.
- Preuve de référence : `tools/gate6/billing-advanced-e2e.mjs` sur base jetable `authority_cc_gate6_billing_advanced`.
