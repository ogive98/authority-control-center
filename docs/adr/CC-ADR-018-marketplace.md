# CC-ADR-018 — Marketplace : éditeurs, fiches, versions certifiées signées et droits par client

- **Statut** : Accepted (2026-12-22)
- **Portée** : lot L9.2 — Marketplace du Control Center : éditeurs (`OFFICIAL|PARTNER`), fiches (`MODULE|EXTENSION|CONNECTOR|TEMPLATE|COMPONENT`), versions semver avec revue de sécurité et certification, publication d'un manifeste signé Ed25519, catalogue opérateur, droits (`grants`) par client/instance/offre, catalogue agent filtré par édition et compatibilité applicative.
- **Traçabilité** : suite de [CC-ADR-015](CC-ADR-015-facturation-domaine-separe.md) (L9.1) et [CC-ADR-017](CC-ADR-017-identite-revocation-rotation.md). Le propriétaire a demandé le 2026-12-21 d'enchaîner les quatre suites — acceptation Gate 6, lot identité R-21, L9.2 Marketplace, L9.3 Support — sans intervention de sa part ; les choix de conception ci-dessous sont **owner-delegated** (consignés comme `design-only`, datés 2026-12-22, aucune acceptation ADR distincte revendiquée).
- **Contexte** : le catalogue de la plateforme unique (CC-ADR-010) couvre déjà licences, entitlements, commandes, releases et facturation. Il manquait un moyen gouverné de distribuer des modules/extensions/connecteurs aux instances : fiche produit, cycle de vie de version (revue de sécurité, certification, publication signée, retrait), catalogue filtré par édition, et autorisation explicite par client. Le lot livre une migration additive `V10__marketplace.sql` (les migrations V1–V9 restent inchangées) et des ajouts de contrat `/control/v1` (v0.9.0-draft).

## Décisions

### D-L9.2-01 — Migration V10 additive

- `cc_marketplace_publisher` : `id`, `code` unique `^[a-z][a-z0-9-]{1,39}$`, `name` 1..120, `kind` ∈ `OFFICIAL|PARTNER`, `contact_email` optionnel, `status` ∈ `ACTIVE|SUSPENDED`, `created_at`, `created_by`, `suspended_at`, `suspended_reason`, index liste `(created_at DESC, id DESC)`.
- `cc_marketplace_listing` : `id`, `publisher_id`, `code` unique, `name`, `category` ∈ `MODULE|EXTENSION|CONNECTOR|TEMPLATE|COMPONENT`, `summary` ≤ 500, `edition_code` optionnel (ref `cc_edition(code)`), `status` ∈ `DRAFT|PUBLISHED|WITHDRAWN`, `created_at/by`, `published_at`, `withdrawn_at/reason`, index liste et catalogue.
- `cc_marketplace_version` : `id`, `listing_id`, `version` semver, `min_app_version`, `max_app_version` optionnel, `artifact_name`, `artifact_sha256` (64 hex minuscules), `artifact_size_bytes` optionnel (0…10¹²), `release_notes` optionnel ≤ 2000, `security_review_status` ∈ `PENDING|PASSED|FAILED` + note/date/auteur, `certification_status` ∈ `PENDING|CERTIFIED|REJECTED` + note/date/auteur, `status` ∈ `DRAFT|PUBLISHED|WITHDRAWN`, `document` JSONB, `document_hash`, `key_id` (ref `cc_signing_key`), dates de création/publication/retrait ; unicité `(listing_id, version)` ; contrainte : une version `PUBLISHED` porte `document`, `document_hash` et `key_id` non nuls.
- `cc_marketplace_grant` : `id`, `listing_id`, `customer_id` (ref `cc_platform_customer`), `instance_id` optionnel (ref `cc_managed_instance`), `plan_id` optionnel (ref `cc_billing_plan`), `status` ∈ `ACTIVE|REVOKED`, `granted_at/by`, `expires_at` optionnel, `revoked_at/reason`.
- Aucune donnée métier ERP ; aucun stockage binaire d'artéfact (seuls nom, empreinte SHA-256 et taille sont gouvernés, comme pour les release manifests).

### D-L9.2-02 — Éditeurs et fiches

- **Éditeur** : code normalisé minuscule, nom, type `OFFICIAL|PARTNER`, e-mail de contact optionnel validé, statut `ACTIVE|SUSPENDED`.
  - `POST /operator/marketplace/publishers` (L1, `MARKETPLACE_PUBLISHER_CREATE`, audit `MARKETPLACE_PUBLISHER_CREATED`) ; code déjà pris → `409 CC.CONFLICT`.
  - `POST /operator/marketplace/publishers/{id}/suspend` et `/activate` (L2, `MARKETPLACE_PUBLISHER_SUSPEND|ACTIVATE`, audits `MARKETPLACE_PUBLISHER_SUSPENDED|ACTIVATED`) ; statut identique → `409`.
  - Un éditeur `SUSPENDED` bloque la création de fiche, l'ajout de version et la publication ; ses fiches restent visibles en gestion mais disparaissent du catalogue et du catalogue agent.
- **Fiche** : `POST /operator/marketplace/listings` (L1, `MARKETPLACE_LISTING_CREATE`, audit `MARKETPLACE_LISTING_CREATED`) — éditeur non suspendu, code unique, catégorie ∈ 5 valeurs, résumé 1..500, édition optionnelle validée ; code déjà pris → `409`. `POST /operator/marketplace/listings/{id}/withdraw` (L2, `MARKETPLACE_LISTING_WITHDRAW`, audit `MARKETPLACE_LISTING_WITHDRAWN`) — `DRAFT|PUBLISHED → WITHDRAWN`, retrait définitif ; retirer une fiche déjà retirée → `409`. Une fiche passe `PUBLISHED` à la première publication de version.

### D-L9.2-03 — Cycle de vie d'une version et contrôle des artefacts

- `POST /operator/marketplace/listings/{id}/versions` (L1, `MARKETPLACE_VERSION_CREATE`, audit `MARKETPLACE_VERSION_CREATED`) : refusé si fiche retirée ou éditeur suspendu (`409`) ; `version` semver `x.y.z[-préversion]` ; `minAppVersion` semver ; `maxAppVersion` optionnel ≥ `minAppVersion` ; `artifactName` `^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$` ; `artifactSha256` 64 hex normalisés minuscules ; `artifactSizeBytes` optionnel 0…10¹² ; `releaseNotes` ≤ 2000 ; `(listing, version)` déjà présent → `409`.
- **Revue de sécurité** : `POST /operator/marketplace/versions/{id}/security-review` (L1, `MARKETPLACE_SECURITY_REVIEW`, audit `MARKETPLACE_SECURITY_REVIEWED`) — `result` ∈ `PASSED|FAILED`, `note` 8..500 ; uniquement sur version `DRAFT` sans décision ; une décision enregistrée n'est **jamais rejouable** (`409`), y compris via une nouvelle clé d'idempotence.
- **Certification** : `POST /operator/marketplace/versions/{id}/certification` (L2, `MARKETPLACE_CERTIFY`, audit `MARKETPLACE_VERSION_CERTIFIED`) — `decision` ∈ `CERTIFIED|REJECTED`, `note` 8..500 ; `CERTIFIED` exige une revue `PASSED` (`409` sinon) ; décision unique et définitive.
- **Publication** : `POST /operator/marketplace/versions/{id}/publish` (L2, `MARKETPLACE_VERSION_PUBLISH`, audit `MARKETPLACE_VERSION_PUBLISHED`) — exige `DRAFT`, revue `PASSED`, certification `CERTIFIED`, fiche non retirée, éditeur actif (`409` sinon). Signature Ed25519 (enveloppe v1, clé active `lic-…`) du manifeste `marketplace-version` (D-L9.2-04) ; la fiche passe `PUBLISHED` si elle était `DRAFT`. Les décisions et l'état sont persistés dans la même transaction.
- **Retrait de version** : `POST /operator/marketplace/versions/{id}/withdraw` (L2, `MARKETPLACE_VERSION_WITHDRAW`, audit `MARKETPLACE_VERSION_WITHDRAWN`) — `PUBLISHED → WITHDRAWN`, définitif ; le catalogue et l'agent retombent sur la dernière version publiée antérieure, ou n'en servent plus aucune.

### D-L9.2-04 — Manifeste signé `marketplace-version`

```json
{
  "v": 1,
  "alg": "ed25519",
  "keyId": "<id de clé>",
  "payload": {
    "kind": "marketplace-version",
    "listingCode": "crm-connector",
    "listingName": "CRM Connector",
    "category": "CONNECTOR",
    "publisherCode": "authority",
    "publisherKind": "OFFICIAL",
    "version": "1.0.0",
    "minAppVersion": "1.0.0",
    "maxAppVersion": "1.4.0",
    "artifactName": "crm-connector-1.0.0.zip",
    "artifactSha256": "<64 hex minuscules>",
    "artifactSizeBytes": 2048,
    "releaseNotes": "…",
    "editionCode": "pro",
    "publishedAt": "2026-…Z"
  },
  "signature": "<base64url sans padding>"
}
```

- Mêmes clés Ed25519 que licence/entitlement/commande/release (`keyId` `lic-…`, clé publique `GET /control/v1/keys/license`, `/keys/release` ou `/keys/history`) ; signature sur `canonical_json(payload)` ; `documentHash` = SHA-256 du payload canonique.
- **Clés optionnelles nulles omises** (`maxAppVersion`, `artifactSizeBytes`, `releaseNotes`, `editionCode`) : la forme canonique signée est strictement identique au document JSONB persisté et resservi, ce qui permet de recalculer `documentHash` et de vérifier la signature sur le document reçu.
- Aucune URL de téléchargement ni binaire n'est inclus : l'artefact est référencé par nom, empreinte SHA-256 et taille ; le CC n'héberge pas et ne pousse pas de paquet.

### D-L9.2-05 — Catalogue opérateur et catalogue agent

- `GET /operator/marketplace/catalog` (lecture) : fiches `PUBLISHED` d'éditeurs `ACTIVE`, version publiée la plus récente (`publishedAt` décroissant) par fiche ; filtres `edition` (fiches de l'édition **ou** globales `edition_code` nul), `category`, `publisherId` ; curseur composite `instant|uuid`, `limit` 1..100 (défaut 50).
- `GET /control/v1/installations/current/marketplace` (signature d'agent requise, route GET publique avec authentification agent comme les autres pulls) : renvoie `{ edition, generatedAt, items[] }` — fiches publiées d'éditeurs actifs, applicables à l'édition de l'instance, couvertes par un **droit `ACTIVE` non expiré** du client (ou spécifique à l'instance), compatibles avec `appVersion` (semver) si fourni, filtrées par `category` si fournie ; par fiche, la version publiée la plus récente **compatible** (une version incompatible est ignorée au profit d'une antérieure compatible). `appVersion` ou `category` invalide → `400`. Audit `MARKETPLACE_PULLED` (édition, nombre d'éléments) ; chaque élément porte le document signé complet.
- Aucun droit ou droit révoqué/expiré → catalogue vide (`items: []`), jamais d'erreur.

### D-L9.2-06 — Droits (`grants`)

- `POST /operator/marketplace/grants` (L2, `MARKETPLACE_GRANT_CREATE`, audit `MARKETPLACE_GRANT_CREATED`, référence `marketplace-grant:<uuid>`) : fiche `PUBLISHED` requise (`409` sinon) ; client existant ; instance optionnelle devant appartenir au client (`400`) ; offre de facturation optionnelle devant exister (`400`) ; `expiresAt` optionnel ISO-8601 strictement futur (`400`) ; un seul droit `ACTIVE` par `(fiche, client, instance)` — instance nulle couvre le client entier, instance renseignée cible cette instance (`409 CC.CONFLICT` sinon).
- `POST /operator/marketplace/grants/{id}/revoke` (L2, `MARKETPLACE_GRANT_REVOKE`, audit `MARKETPLACE_GRANT_REVOKED`) : `ACTIVE → REVOKED` ; droit déjà révoqué → `409`.
- Un droit expiré (`expiresAt ≤ now`) n'ouvre plus le catalogue agent mais n'est pas muté en base : l'expiration est dérivée à la lecture. L'existence d'un droit `ACTIVE` au même `(fiche, client, instance)` — même expiré — fait refuser une nouvelle demande en `409 CC.CONFLICT` (instance nulle = portée client, distincte d'une instance renseignée) : il faut d'abord révoquer l'ancien droit.

### D-L9.2-07 — Modèle d'opération, idempotence et audit

- Les 12 mutations suivent le modèle d'opération administrative : CSRF → `Idempotency-Key` (`400 CC.IDEMPOTENCY_REQUIRED`) → rejeu **avant** step-up (même résultat `200`) → step-up TOTP (`403 CC.STEP_UP_REQUIRED`) → motif/note 8..500 → opération `L1` ou `L2` → audit corrélé. Clé réutilisée pour une autre opération → `409 CC.CONFLICT`.
- Opérations : `MARKETPLACE_PUBLISHER_CREATE` (L1), `MARKETPLACE_PUBLISHER_SUSPEND|ACTIVATE` (L2), `MARKETPLACE_LISTING_CREATE` (L1), `MARKETPLACE_LISTING_WITHDRAW` (L2), `MARKETPLACE_VERSION_CREATE` (L1), `MARKETPLACE_SECURITY_REVIEW` (L1), `MARKETPLACE_CERTIFY` (L2), `MARKETPLACE_VERSION_PUBLISH` (L2), `MARKETPLACE_VERSION_WITHDRAW` (L2), `MARKETPLACE_GRANT_CREATE|REVOKE` (L2). Références d'idempotence : `marketplace-publisher:<uuid>`, `marketplace-listing:<uuid>`, `marketplace-version:<uuid>`, `marketplace-grant:<uuid>`.
- Audits : `MARKETPLACE_PUBLISHER_CREATED|SUSPENDED|ACTIVATED`, `MARKETPLACE_LISTING_CREATED|WITHDRAWN`, `MARKETPLACE_VERSION_CREATED|SECURITY_REVIEWED|CERTIFIED|PUBLISHED|WITHDRAWN`, `MARKETPLACE_GRANT_CREATED|REVOKED`, `MARKETPLACE_PULLED` (aucun secret ; métadonnées : identifiant d'opération, code de fiche, version, `keyId`, `documentHash`).
- Aucun champ inconnu accepté, validations fermées (`result`, `decision`, `category`, `kind` en énumérations strictes).

### D-L9.2-08 — Console Angular

- Page `/marketplace` (navigation principale) : création/liste d'éditeurs (suspension/réactivation), création/liste de fiches avec filtres, versions d'une fiche sélectionnée (ajout, revue de sécurité, certification, publication, retrait), droits (création, révocation, filtre client), catalogue opérateur en lecture. Chaque action sensible demande motif + code TOTP, utilise `Idempotency-Key`, rafraîchit les listes et affiche les erreurs RFC 9457.

### D-L9.2-09 — Limites conservées

- Pas de téléversement ni d'hébergement de binaires, pas de vérification antivirus, pas de signature par les éditeurs tiers : l'empreinte SHA-256 est déclarée et signée par le CC après revue et certification internes. Pas de facturation automatique liée à un droit (le lien `planId` est déclaratif).
- Le contrôle d'application des modules côté Runtime AUTHORITY PRO reste hors périmètre (même frontière que les entitlements, CC-ADR-004).

## Preuves (base jetable uniquement)

- Suite `tools/gate6/marketplace-e2e.mjs` : **66 contrôles sur 66** sur base dédiée `authority_cc_gate6_marketplace` (conteneur `cc-gate6-pg`, port 5441, jamais la production) — migrations V1–V10, éditeurs (idempotence, step-up, doublon, suspension, blocage, réactivation), fiches (validation, curseur), versions (validation, certification précoce, publication précoce, revue `FAILED`, certification refusée, revue non rejouable, `PASSED`, `CERTIFIED`, publication, rejeu, republication refusée, clé d'idempotence détournée, **vérification Ed25519 du manifeste avec la clé publique de `/keys/history`**), catalogue opérateur par édition, droits (offre inconnue, agent sans droit, création, doublon, expiration passée refusée, pull agent avec manifeste, `appVersion` incompatible, filtre catégorie, `appVersion` invalide), requête agent non signée refusée, révocation du droit puis catalogue vide, retraits (version → repli sur la version antérieure ; fiche → disparition), audit et opérations.
- Backend : `./mvnw test` (125 tests, 0 échec ; dont `MarketplaceCodesTest` et `ArchitectureTest` étendu au domaine `marketplace`) ; `./mvnw package` OK. Frontend : `npm run build` OK. Documentation : `node tools/check-docs.mjs` OK.
- Suites existantes rejouées sur migrations V1–V10 : `tools/gate6/e2e.mjs` **42/42**, `tools/gate6/identity-e2e.mjs` **88/88**.
- **La CI GitHub Actions n'est pas revendiquée** (facturation du compte, jobs bloqués avant démarrage) : preuves locales uniquement.

## Conséquences

- Le catalogue Marketplace est disponible en gestion opérateur et en pull agent, sans paquet exécutable ni installation distante (cohérent avec CC-ADR-013).
- Les suites `tools/gate6/e2e.mjs` et `identity-e2e.mjs` attendent désormais les migrations V1–V10.
- La dette restante du périmètre L9 est le lot L9.3 Support (CC-ADR-019, V11).

## Références

- [`docs/contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md), [`docs/contracts/control-v1.openapi.yaml`](../contracts/control-v1.openapi.yaml)
- [`docs/blueprint/DATA-MODEL-CC.md`](../blueprint/DATA-MODEL-CC.md), [`docs/blueprint/THREAT-MODEL.md`](../blueprint/THREAT-MODEL.md)
- [`docs/RISK-REGISTER.md`](../RISK-REGISTER.md), [`docs/PLAN-LOTS.md`](../PLAN-LOTS.md)
- [`docs/adr/CC-ADR-013-registry-gouvernance-manifestes-release.md`](CC-ADR-013-registry-gouvernance-manifestes-release.md), [`docs/adr/CC-ADR-015-facturation-domaine-separe.md`](CC-ADR-015-facturation-domaine-separe.md)
