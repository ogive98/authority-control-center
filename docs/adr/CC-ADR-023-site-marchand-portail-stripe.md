# CC-ADR-023 — Site marchand public, paiement Stripe et espace client (L13)

- **Statut** : Accepted (owner-delegated, 2026-12-23)
- **Contexte** : programme propriétaire « rendre le Control Center backend du site d'inscription/achat et de la marketplace » ; options retenues : **CC + Stripe** (site public, Stripe Checkout, webhooks signés, virement manuel en repli, clés fournies par variables d'environnement).
- **Décideur** : propriétaire (choix d'architecture et périmètre) ; conception et preuves owner-delegated sur bases jetables.

## Contexte

Jusqu'au lot L12, le Control Center exposait des API opérateur et agent, mais aucune vitrine publique ni espace client autonome : une souscription passait par un opérateur (client, instance, licence, abonnement, facture créés séparément). Le propriétaire veut qu'une inscription ou un achat sur le site public passe **directement par le Control Center**, qui crée l'abonnement, la facture, l'instance, la licence et l'enrôlement, avec paiement carte via Stripe et repli virement.

## Décisions

### D-L13-01 — Compte client et session portail dédiés

- Migration **V14 additive** (`V14__portal_commerce.sql`) : `cc_portal_account` (e-mail unique normalisé, mot de passe BCrypt, `customer_id` lié au client plateforme), `cc_portal_session` (hash SHA-256 du jeton et du jeton CSRF, expiration, révocation), `cc_portal_checkout` (commande, montants HT/TVA/TTC, fournisseur `STRIPE|MANUAL`, statut `PENDING|COMPLETED|CANCELLED|FAILED`, liens abonnement/facture/instance/licence), `cc_portal_payment_event` (idempotence des webhooks : unique `(provider, event_id)`), extension de `cc_billing_payment.method` à `CARD`.
- Authentification distincte de l'opérateur : cookie `cc_portal_session` HttpOnly / SameSite=Lax / Secure configurable (`CC_COOKIE_SECURE`), TTL `cc.portal.session-ttl` (défaut 24 h), jeton et CSRF **jamais stockés en clair**. Le CSRF est tourné à chaque `GET /control/v1/account/me` et exigé sur les mutations du compte client.
- Inscription/connexion publiques soumises au throttling par IP (`/public/auth/login`, `/public/auth/register`). Compte désactivé → `403 CC.ACCOUNT_DISABLED`.

### D-L13-02 — Catalogue public et espace client

- `GET /control/v1/public/catalog` (public) agrège les offres `ACTIVE` de la facturation, les éditions actives et le catalogue marketplace filtré (édition, catégorie, éditeur, curseur, limite 50) — aucune donnée client, aucun prix interne hors offre publiée.
- Espace client `/control/v1/account/**` : profil + CSRF (`/me`), commandes, abonnements, factures (liste et détail avec paiements), instances avec état de licence, génération de jeton d'enrôlement pour une instance **du compte** (valeur brute affichée une seule fois, hash en base, audit).
- Console Angular : routes paresseuses publiques `/tarifs`, `/inscription`, `/connexion` et espace protégé `/portail` (gardes `portalGuard`/`portalGuestGuard`), Doctrine visuelle 65/35 et thème clair existants, signaux et `OnPush`. La page `/portail` gère le retour Stripe (`?checkout=success|cancel`).

### D-L13-03 — Commande et paiement Stripe Checkout hébergé

- `POST /control/v1/account/checkouts` crée une commande : offre active uniquement, édition compatible, calcul serveur HT/TVA/TTC (TVA de l'offre), période `periodStart`/`periodEnd` (`MONTHLY`/`YEARLY`).
- Mode de paiement `cc.portal.payment-mode` (`auto|stripe|manual`, défaut `auto`) : Stripe si `CC_STRIPE_SECRET_KEY` fournie et mode `auto`/`stripe`, sinon virement manuel. Stripe est appelé en HTTP sortant direct (`{CC_STRIPE_API_BASE}/v1/checkout/sessions`), **sans SDK** ; seuls l'identifiant de session, l'URL hébergée et les métadonnées techniques sont conservés. **Aucune donnée de carte ne transite ni n'est stockée dans le Control Center.**
- `POST /control/v1/public/webhooks/stripe` : vérification HMAC-SHA256 `Stripe-Signature` (`t=…,v1=…`, tolérance `CC_STRIPE_WEBHOOK_TOLERANCE` PT5M), rejet des signatures absentes/invalides/expirées (`400`), `503 CC.PAYMENT_PROVIDER_DISABLED` si le secret webhook est vide. Événements `checkout.session.completed`, `checkout.session.expired`, `checkout.session.async_payment_failed` ; autres types **ignorés** (`IGNORED`) et enregistrés. Idempotence par `(provider, event_id)` : rejeu → `DUPLICATE` sans second provisionnement.
- Contrôles anti-fraude : l'identifiant de session et la référence de commande doivent correspondre, le montant et la devise payés doivent égaler le total TTC de la commande ; sinon la commande passe `FAILED`, l'événement est `REJECTED` et auditté. Une commande annulée/expirée ne peut plus être complétée par webhook (`409` côté annulation, événement rejeté côté webhook).

### D-L13-04 — Provisionnement automatique et virement manuel

- `PortalProvisioningService` : à la confirmation (webhook Stripe ou confirmation opérateur), une seule transaction/opération idempotente crée l'abonnement `ACTIVE`, la facture `PAID` et le paiement (`CARD` avec référence `STRIPE:<sessionId>` ou `BANK_TRANSFER` avec la référence saisie), l'instance (`PENDING`), la licence `ACTIVE` et audite `PORTAL_CHECKOUT_COMPLETED` (opération, compte, client, montant, liens). Le jeton d'enrôlement n'est jamais créé automatiquement : le client le génère depuis son espace.
- Repli virement : si Stripe n'est pas configuré, la commande reste `PENDING` avec fournisseur `MANUAL`. Le client peut l'annuler ; l'opérateur la supervise (`GET /control/v1/operator/portal/checkouts`, filtre statut) et la confirme (`…/{id}/confirm`, CSRF + step-up + idempotence + référence/motif) ou l'annule (`…/{id}/cancel`). Confirmation rejouée idempotente ; commande d'un autre compte → `404` côté client.
- Configuration : `CC_PORTAL_PUBLIC_URL` (URL publique du site, cible de retour Stripe), `CC_PORTAL_PAYMENT_MODE`, `CC_PORTAL_LICENSE_GRACE_DAYS`, `CC_STRIPE_SECRET_KEY`, `CC_STRIPE_WEBHOOK_SECRET`, `CC_STRIPE_API_BASE`, `CC_STRIPE_WEBHOOK_TOLERANCE`, `CC_PORTAL_SESSION_TTL`. Aucun secret dans le dépôt ni dans les réponses.

### D-L13-05 — Périmètre et responsabilités propriétaire

- Le Control Center devient le backend du site public et de l'espace client pour la vente d'abonnements et l'accès au catalogue marketplace ; la vitrine reste servie par le frontend Angular existant.
- Restent **à la charge du propriétaire** (hors code) : création du compte Stripe et fourniture des clés via l'environnement de production, déclaration de l'endpoint webhook, domaine/DNS/TLS et `CC_PORTAL_PUBLIC_URL`, mentions légales/CGV/TVA et facturation conforme, certification de signature de code desktop, décision de mise en production.

## Conséquences

- Un visiteur peut s'inscrire, commander avec carte (Stripe) ou virement, et obtenir automatiquement abonnement, facture, instance et licence ; l'opérateur garde la supervision et la confirmation des virements.
- Les données de carte restent chez Stripe ; le Control Center ne conserve que des identifiants de session et références opaques.
- En cas d'indisponibilité Stripe, la commande échoue explicitement (`503 CC.PAYMENT_PROVIDER_DISABLED` / `CC.PAYMENT_PROVIDER_ERROR`) ; le mode `manual` reste un repli exploitable.
- La migration V14 est additive ; retour arrière par restauration de sauvegarde préalable.
- Hors périmètre L13 (lots ultérieurs) : CC fournisseur d'identité OIDC/OAuth2 pour toutes les éditions et authenticité logicielle (L14), métriques Prometheus et support distant consenti (L15).

## Preuves (2026-12-23, bases jetables)

- `tools/gate6/portal-e2e.mjs` : **56/56** — V14, catalogue public, inscription (mot de passe faible 400, doublon 409), `/me` rotation CSRF et ancien CSRF refusé, connexion, commande Stripe 201 (HT/TVA/TTC 4900/980/5880), requête sortante Stripe vérifiée, annulation Stripe refusée 409, webhooks mauvaise/ancienne signature 400, `IGNORED`, `PROCESSED`, rejeu `DUPLICATE`, abonnement `ACTIVE`, facture `PAID` et paiement `CARD` `STRIPE:cs_test_1`, instance `PENDING` + licence `ACTIVE`, jeton `CCENR-`, montant falsifié → commande `FAILED` et événement `REJECTED`, webhook 503 sans secret, virement manuel, annulation client, confirmation opérateur sans step-up 403 puis succès idempotent `BANK_TRANSFER` `VIR-GATE6-001`, annulation opérateur, compte désactivé 403, audits et inventaires finaux.
- Non-régression : `tools/gate6/e2e.mjs` 42/42 ; `MigrationQualificationTest` qualifié sur base jetable ; tests unitaires backend (`PortalRulesTest`, `StripeSignatureTest`, `ArchitectureTest`) verts ; `npm run build` vert (chunks paresseux `portal-page`, pages publiques).
