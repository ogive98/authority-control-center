# CC-ADR-024 — Fournisseur d'identité OIDC/OAuth2, MFA/sessions portail et authenticité logicielle (L14)

- **Statut** : Accepted (owner-delegated, 2026-12-24)
- **Contexte** : programme propriétaire « l'authentification des utilisateurs et l'authenticité des logiciels AUTHORITY doivent passer par le Control Center », option retenue **CC fournisseur d'identité (OIDC/OAuth2, MFA, gestion de sessions ; licence/abonnement/appareil/intégrité vérifiés via CC avec cache hors ligne signé et période de grâce)** pour **toutes les éditions (PRO + legacy + desktop)**.
- **Décideur** : propriétaire (choix d'architecture et périmètre) ; conception et preuves owner-delegated sur bases jetables.

## Contexte

Le lot L13 a livré le site marchand, les comptes clients (`cc_portal_account`, sessions `cc_portal_session`) et le provisionnement automatique des licences signées. Les éditions AUTHORITY n'ont pas encore de point d'identité commun : chaque produit devrait déléguer la connexion des utilisateurs abonnés et la vérification d'authenticité (licence valide, non révoquée, cache hors ligne) au Control Center, sans embarquer de secret de signature.

## Décisions

### D-L14-01 — Fournisseur OIDC/OAuth2 standard (Authorization Code + PKCE S256)

- Migration **V15 additive** (`V15__oidc_identity_and_authenticity.sql`) : `cc_portal_account` étendu (`mfa_totp_secret_enc`, `mfa_enabled`, `mfa_enabled_at`) ; `cc_oidc_client` (client_id unique, hash SHA-256 du secret pour `CONFIDENTIAL`, type `PUBLIC|CONFIDENTIAL`, édition optionnelle, `redirect_uris`/`post_logout_redirect_uris`/`scopes` JSONB, statut `ACTIVE|DISABLED`, traçabilité) ; `cc_oidc_auth_code` (hash SHA-256, client, compte, redirect_uri, scope, PKCE `S256` obligatoire, nonce, `auth_time`, expiration, consommation atomique) ; `cc_oidc_refresh_token` (hash unique, famille, rotation, `replaced_by`, révocation par famille).
- Endpoints publics sous `/control/v1/oidc` :
  - `GET /.well-known/openid-configuration` (issuer, endpoints, `EdDSA`, `S256`, scopes, claims) ;
  - `GET /jwks` (clés publiques OKP/Ed25519 dérivées de la clé de signature active et de son historique) ;
  - `GET /authorize` (redirect `302` ; sans session portail → redirection vers `/connexion?redirect=…` ; erreurs de scope/PKCE/nonce renvoyées sur `redirect_uri` ; client ou redirect inconnus → `400 CC.OIDC_INVALID_REQUEST` ; client désactivé → `400 CC.OIDC_CLIENT_DISABLED`) ;
  - `POST /token` (form-urlencoded, en-têtes `Cache-Control: no-store`, `Pragma: no-cache` ; grants `authorization_code` et `refresh_token` ; authentification client `client_secret_basic`, `client_secret_post` ou `none` pour les clients publics, secret interdit aux clients publics) ;
  - `GET /userinfo` (Bearer, claims `sub`, `name`, `preferred_username`, `email`, `email_verified`, `authority_edition` selon scopes) ;
  - `POST /revoke` (révocation d'un refresh token et de sa famille, réponse `200` idempotente).
- Jetons : **JWT EdDSA** signés avec la clé de signature du Control Center (`kid` exposé dans JWKS ; ID token `aud=client_id`, access token `aud=cc.oidc.audience` par défaut `authority-control-center`) ; durée de vie par défaut code `5 min`, access `15 min`, ID `1 h`, refresh `30 j` (configuration `cc.oidc.*`). **Refresh tokens opaques rotatifs** à chaque usage ; le rejeu d'un refresh déjà tourné révoque toute la famille et audite `OIDC_REFRESH_REUSE_DETECTED` (la révocation est validée malgré l'erreur `invalid_grant`).
- Scopes supportés : `openid` (obligatoire), `profile`, `email`, `offline_access` (seul ce dernier émet un refresh token).

### D-L14-02 — Registre opérateur des clients OIDC (une entrée par édition/produit)

- API opérateur `/control/v1/operator/oidc/clients` : `GET` (permission `read`), `POST` création, `POST /{id}/disable`, `POST /{id}/enable` (réservés `ADMIN`, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, motif 8–500).
- Validation : type `PUBLIC|CONFIDENTIAL` ; `redirect_uris` 1–10 HTTPS ou loopback HTTP uniquement (pas de fragment, userinfo ni wildcard) ; scopes parmi les scopes supportés ; édition active si fournie ; `client_id` normalisé `cc-<slug>-<8 hex>`.
- Le secret d'un client confidentiel n'est **affiché qu'une fois** à la création (retour idempotent sans secret) ; seul son hash SHA-256 est stocké. Audits `OIDC_CLIENT_CREATED|DISABLED|ENABLED`, opérations `OIDC_CLIENT_CREATE|DISABLE|ENABLE`.

### D-L14-03 — MFA TOTP et gestion des sessions de l'espace client

- Connexion portail : si la MFA est activée, `POST /public/auth/login` renvoie `200 {mfaRequired:true, mfaToken, expiresInSeconds}` **sans cookie** ; `POST /public/auth/mfa/verify` (code 6 chiffres + jeton de défi HMAC, TTL 5 min) ouvre la session (`200` + cookie + CSRF). Mauvais code → `401 CC.MFA_CODE_INVALID` ; défi invalide/expiré → `401 CC.MFA_CHALLENGE_INVALID`.
- API compte (`/control/v1/account`, cookie portail + CSRF sur mutations) : `POST /mfa/setup` (secret base32 + URI `otpauth://`, secret chiffré AES-GCM `MfaCrypto`, audit `PORTAL_MFA_SETUP_STARTED`), `POST /mfa/enable` (code TOTP valide, audit `PORTAL_MFA_ENABLED`), `POST /mfa/disable` (mot de passe + code TOTP, audit `PORTAL_MFA_DISABLED` ou refus `403 CC.MFA_DISABLE_REFUSED`), `GET /sessions`, `POST /sessions/{id}/revoke` (révoque la session ciblée du compte ; si c'est la session courante le cookie est effacé), `POST /sessions/revoke-others` (`{revoked}`). Audits `PORTAL_SESSION_REVOKED`, `PORTAL_OTHER_SESSIONS_REVOKED`.
- `GET /account/me` expose `mfaEnabled`. Le front `/connexion` gère la seconde étape MFA ; `/portail` ajoute la section « Sécurité du compte » (activation/désactivation MFA, liste et révocation des sessions actives).
- Throttling par IP ajouté sur `/public/auth/mfa/verify` et `/oidc/token`.

### D-L14-04 — Vérification d'authenticité et cache hors ligne signé

- `POST /control/v1/public/authenticity/verify` (public) reçoit une enveloppe signée v1 `{v, alg:"ed25519", keyId, payload, signature}` (licence ou autre document signé).
- `AuthenticityVerifier` (domaine pur) : validation structurelle, recherche de clé dans l'historique (active ou retirée), vérification Ed25519 sur JSON canonique, hash SHA-256 du payload, états `VALID|GRACE|EXPIRED|REVOKED|INVALID_SIGNATURE|UNKNOWN_KEY|INVALID_DOCUMENT`. L'état métier de licence est relu en base par `licenseId` (`LicenseState.derive`) : une licence révoquée prime sur la signature ; à défaut l'échéance et la période de grâce du payload sont évaluées.
- Réponse : `{valid, signatureValid, state, keyId, keyStatus, payloadHash, graceDays, verifiedAt, offlineCacheUntil, error?, assertion}`. `valid` exige une signature valide **et** un état `VALID` ou `GRACE`. `offlineCacheUntil = verifiedAt + cc.authenticity.offline-cache-ttl` (défaut `PT24H`, `CC_AUTHENTICITY_OFFLINE_CACHE_TTL`).
- **Assertion signée** émise avec la clé de signature courante (`assertionVersion`, `issuer`, `subjectHash`, `state`, `keyId`, `verifiedAt`, `offlineCacheUntil`) : le client peut la conserver et vérifier hors ligne avec la clé publique, puis réévaluer l'expiration/cache selon sa politique (période de grâce `graceDays`). Les documents mal formés → `400 CC.VALIDATION_FAILED` (l'assertion n'est alors pas émise).

### D-L14-05 — Contrat commun d'adaptation pour toutes les éditions

- Le détail d'intégration (découverte, flux PKCE, jetons, JWKS, userinfo, révocation, vérification d'authenticité et cache) est documenté dans [`docs/contracts/IDENTITY-AND-AUTHENTICITY-ADAPTERS.md`](../contracts/IDENTITY-AND-AUTHENTICITY-ADAPTERS.md) pour AUTHORITY PRO, legacy et desktop. Chaque édition/produit reçoit un client OIDC dédié (confidentiel pour un backend capable de garder un secret, public + PKCE pour desktop/SPA) ; le champ `authority_edition` des jetons permet aux produits de contrôler l'édition autorisée.
- Aucun secret de signature ni clé privée dans les clients ; seule la clé publique (JWKS) est consommée. Les produits peuvent mettre en cache les réponses de vérification pendant `offlineCacheUntil` et doivent refuser `REVOKED|EXPIRED|INVALID_SIGNATURE|UNKNOWN_KEY|INVALID_DOCUMENT`.

### D-L14-06 — Périmètre et responsabilités propriétaire

- Configuration : `CC_OIDC_ISSUER` (URL publique du CC, défaut `CC_PORTAL_PUBLIC_URL`), `CC_OIDC_AUDIENCE`, `CC_AUTHENTICITY_OFFLINE_CACHE_TTL`, TTL `cc.oidc.*`.
- Restent à la charge du propriétaire : domaine/DNS/TLS et valeurs publiques `CC_OIDC_ISSUER`/`CC_PORTAL_PUBLIC_URL`, enregistrement des clients OIDC réels par édition/produit via l'API opérateur, choix de période de grâce/cache, et mise en production. Le stockage des secrets de production reste soumis à la décision R-12 (coffre de secrets avant multi-opérateurs).

## Conséquences

- Les éditions AUTHORITY peuvent déléguer connexion, MFA, session et vérification d'authenticité au Control Center sans partager de secret de signature ; les tokens sont vérifiables hors ligne via JWKS.
- Le rejeu de code ou de refresh est détecté et révoque la famille de jetons ; les sessions portail sont révocables et la MFA est disponible pour tous les comptes clients.
- La migration V15 est additive ; retour arrière par restauration de sauvegarde préalable.
- Suites hors périmètre : métriques Prometheus/business, canaux d'alerte, console de support distante par abonnement sous consentement audité (L15).

## Preuves (2026-12-24, bases jetables)

- `tools/gate6/oidc-e2e.mjs` : **67/67** — migrations V15 ; registre opérateur (step-up, redirect invalide, création confidentiel/public, secret révélé une fois, rejeu idempotent, désactivation/réactivation, conflits) ; inscription portail, setup/activation MFA TOTP (code hors fenêtre refusé), connexion à défi `mfaRequired`, mauvais code 401, code valide, sessions multiples et `revoke-others`, session révoquée 401 ; découverte OIDC et JWKS alignée sur la clé de signature ; autorisation (redirection connexion, redirect inconnu 400, `invalid_scope`, PKCE absente), échange de code avec mauvais verifier/secret, jetons EdDSA vérifiés côté Node (signature + claims), rejeu de code, userinfo Bearer, rotation refresh et révocation de famille sur rejeu, client public PKCE sans secret, révocation, client désactivé ; licences émises/révoquées, vérification `VALID` avec assertion signée vérifiée, payload altéré `INVALID_SIGNATURE`, clé inconnue `UNKNOWN_KEY`, enveloppes invalides 400, licence révoquée `REVOKED`, audits et secret TOTP chiffré.
- Non-régression : `tools/gate6/portal-e2e.mjs` **56/56**, `tools/gate6/identity-e2e.mjs` **88/88**, `tools/gate6/e2e.mjs` **42/42**, tests unitaires backend (`./mvnw -B test` : 174 tests, 1 skip) dont `OidcRulesTest`, `AuthenticityVerifierTest`, `ArchitectureTest`, `npm run build` et `node tools/check-docs.mjs` verts.
