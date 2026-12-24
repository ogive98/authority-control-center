# Contrat d'identité et d'authenticité pour les éditions AUTHORITY (L14, CC-ADR-024)

Ce document décrit l'intégration commune à **toutes les éditions AUTHORITY** (PRO, legacy, desktop) pour :
1. l'authentification des utilisateurs abonnés via le Control Center, fournisseur **OpenID Connect / OAuth 2.0** (Authorization Code + PKCE S256) ;
2. la vérification de l'authenticité d'un document signé AUTHORITY (licence, assertion) avec **cache hors ligne signé** et période de grâce.

Aucun secret de signature n'est distribué aux clients : seule la clé publique (JWKS) est consommée.

## 1. Points d'accès publics

Base : `${CC_OIDC_ISSUER}` (par défaut `CC_PORTAL_PUBLIC_URL`, ex. `https://control.authority.example`).

| Endpoint | Méthode | Rôle |
|---|---|---|
| `${issuer}/control/v1/oidc/.well-known/openid-configuration` | GET | Découverte OIDC (endpoints, algorithmes, scopes, claims) |
| `${issuer}/control/v1/oidc/jwks` | GET | Clés publiques Ed25519 (OKP, `crv=Ed25519`, `kid`, `alg=EdDSA`) |
| `${issuer}/control/v1/oidc/authorize` | GET | Autorisation (redirige vers `/connexion?redirect=…` si session portail absente) |
| `${issuer}/control/v1/oidc/token` | POST | Échange code → jetons, rotation refresh (form-urlencoded, `no-store`) |
| `${issuer}/control/v1/oidc/userinfo` | GET | Profil (Bearer access token) |
| `${issuer}/control/v1/oidc/revoke` | POST | Révocation d'un refresh token (et de sa famille) |
| `${issuer}/control/v1/public/authenticity/verify` | POST | Vérification d'une enveloppe signée + émission d'une assertion de cache hors ligne |

Le document de découverte est la source de vérité ; ne jamais coder les URLs en dur côté client au-delà du JWKS/découverte.

## 2. Enregistrement des clients OIDC

Chaque édition/produit dispose d'un client dédié créé par un opérateur `ADMIN` (CSRF + `X-Step-Up-Code` + `Idempotency-Key` + motif) :

`POST ${issuer}/control/v1/operator/oidc/clients`

```json
{
  "name": "AUTHORITY PRO Desktop",
  "clientType": "PUBLIC",
  "editionCode": "pro",
  "redirectUris": ["http://127.0.0.1:4280/auth/callback"],
  "postLogoutRedirectUris": ["http://127.0.0.1:4280/"],
  "scopes": ["openid", "profile", "email", "offline_access"],
  "reason": "Client OIDC desktop PRO"
}
```

- `CONFIDENTIAL` : backend capable de garder un secret (le secret est renvoyé **une seule fois** à la création, seul son hash est stocké).
- `PUBLIC` : desktop/SPA sans stockage sûr, PKCE obligatoire, aucun secret.
- `redirectUris` : HTTPS uniquement, ou HTTP sur `localhost`/`127.0.0.1`/`[::1]` ; 1 à 10 entrées, sans fragment ni wildcard.
- L'édition (`pro`, `legacy`, …) est optionnelle et se retrouve dans le claim `authority_edition`.

Autres opérations opérateur : `GET /control/v1/operator/oidc/clients`, `POST /{id}/disable`, `POST /{id}/enable`.

## 3. Flux d'authentification (Authorization Code + PKCE S256)

1. Le client génère `code_verifier` (43–128 caractères `[A-Za-z0-9-._~]`) et `code_challenge = BASE64URL(SHA256(code_verifier))`, un `state` et un `nonce`.
2. Rediriger le navigateur vers :
   `GET ${issuer}/control/v1/oidc/authorize?response_type=code&client_id=…&redirect_uri=…&scope=openid%20profile%20email&state=…&nonce=…&code_challenge=…&code_challenge_method=S256`
3. L'utilisateur s'authentifie sur le portail client (mot de passe + code MFA TOTP s'il est activé). Le Control Center redirige vers `redirect_uri?code=…&state=…`.
4. Le client vérifie `state` puis appelle `POST ${issuer}/control/v1/oidc/token` avec `grant_type=authorization_code`, `code`, `redirect_uri`, `code_verifier` et son authentification client (`Authorization: Basic base64(client_id:client_secret)` pour un client confidentiel ; `client_id` seul pour un client public).
5. Le client valide l'ID token (signature EdDSA via JWKS, `iss`, `aud=client_id`, `exp`, `nonce`) et l'access token (`aud=CC_OIDC_AUDIENCE`, `client_id`, `scope`, `authority_edition`).
6. Arrêt : appeler `POST ${issuer}/control/v1/oidc/revoke` avec le refresh token (et l'authentification client) puis supprimer les jetons locaux.

### Réponses et erreurs

- Réponse token : `{access_token, token_type:"Bearer", expires_in, id_token, refresh_token?, scope}` avec `Cache-Control: no-store`.
- `refresh_token` n'est émis que si le scope contient `offline_access`.
- Erreurs OAuth : `{error, error_description?}` (`invalid_client` 401, `invalid_grant` 400, `invalid_request` 400, `invalid_token` 401). Erreurs d'autorisation renvoyées sur `redirect_uri` (`invalid_request`, `invalid_scope`, `unsupported_response_type`) ; client/redirect inconnus → `400 CC.OIDC_INVALID_REQUEST` ; client désactivé → `400 CC.OIDC_CLIENT_DISABLED`.
- Rotation refresh : chaque `refresh_token` est à usage unique ; le rejeu d'un ancien refresh renvoie `invalid_grant` **et révoque toute la famille** (reconnexion requise).

### Claims

- ID token : `iss`, `sub` (compte portail), `aud` (client), `azp`, `iat`, `exp`, `auth_time`, `nonce`, `name`, `preferred_username` (e-mail), `email`, `email_verified`, `authority_edition` (si client rattaché à une édition).
- Access token (ressource Control Center) : `iss`, `sub`, `aud`, `client_id`, `scope`, `iat`, `exp`, `jti`, `auth_time`, `authority_edition`.
- `GET /userinfo` renvoie les mêmes claims de profil filtrés par les scopes accordés.

## 4. Vérification d'authenticité et cache hors ligne

`POST ${issuer}/control/v1/public/authenticity/verify`

```json
{ "envelope": { "v": 1, "alg": "ed25519", "keyId": "lic-…", "payload": { "…": "…" }, "signature": "…" } }
```

Réponse :

```json
{
  "valid": true,
  "signatureValid": true,
  "state": "VALID",
  "keyId": "lic-…",
  "keyStatus": "ACTIVE",
  "payloadHash": "<sha256 hex du payload canonique>",
  "graceDays": 7,
  "verifiedAt": "2026-12-24T10:00:00Z",
  "offlineCacheUntil": "2026-12-25T10:00:00Z",
  "error": null,
  "assertion": { "v": 1, "alg": "ed25519", "keyId": "lic-…", "payload": { "assertionVersion": 1, "issuer": "authority-control-center", "subjectHash": "…", "state": "VALID", "keyId": "lic-…", "verifiedAt": "…", "offlineCacheUntil": "…" }, "signature": "…" }
}
```

États : `VALID`, `GRACE`, `EXPIRED`, `REVOKED`, `INVALID_SIGNATURE`, `UNKNOWN_KEY`, `INVALID_DOCUMENT`.
`valid` est vrai uniquement si la signature est valide **et** l'état vaut `VALID` ou `GRACE`. L'état de licence en base (révocation) prime sur l'échéance du payload. Les enveloppes mal formées renvoient `400 CC.VALIDATION_FAILED`.

### Politique client (toutes éditions)

1. En ligne : envoyer l'enveloppe à `/public/authenticity/verify`, vérifier aussi la signature de l'`assertion` avec la clé publique du `keyId` (JWKS ou `/control/v1/keys/license`), puis stocker localement l'assertion, `payloadHash`, l'édition autorisée et `offlineCacheUntil`.
2. Hors ligne : si `now ≤ offlineCacheUntil`, utiliser l'état de l'assertion ; sinon tenter une re-vérification (ou appliquer la période de grâce `graceDays` selon la politique métier).
3. Refuser l'accès métier si `state` ∈ `REVOKED|EXPIRED|INVALID_SIGNATURE|UNKNOWN_KEY|INVALID_DOCUMENT` ou si l'édition exigée ne correspond pas.
4. Ne jamais faire confiance à un payload non signé ; toujours recalculer le hash sur le JSON canonique (clés triées, sans espaces) et comparer `subjectHash`.

## 5. Déclinaison par édition

| Édition / produit | Type de client | Stockage jetons | Intégration recommandée |
|---|---|---|---|
| AUTHORITY PRO (desktop) | `PUBLIC` (PKCE) ou `CONFIDENTIAL` si backend local | coffre OS / mémoire ; refresh chiffré si persistance | Découverte → authorize navigateur système → callback loopback → token/userinfo → contrôle `authority_edition=pro` ; cache assertion licence par instance |
| AUTHORITY PRO (backend/service) | `CONFIDENTIAL` | serveur uniquement, jamais exposé au client | Échange serveur-à-serveur, userinfo, revocation ; contrôle `authority_edition` |
| AUTHORITY legacy | `PUBLIC` ou `CONFIDENTIAL` selon capacité | mémoire/session applicative | Même flux Authorization Code + PKCE ; édition `legacy` dans le claim ; vérification d'authenticité identique (JWKS et assertion) |
| AUTHORITY desktop | `PUBLIC` + PKCE | coffre OS | Callback loopback `http://127.0.0.1:<port>/callback` enregistré à l'avance ; contrôle `authority_edition` ; cache hors ligne signé borné par `offlineCacheUntil` |

## 6. Configuration et exploitation

- Variables : `CC_OIDC_ISSUER` (URL publique du CC), `CC_OIDC_AUDIENCE` (défaut `authority-control-center`), `CC_AUTHENTICITY_OFFLINE_CACHE_TTL` (défaut `PT24H`), `cc.oidc.auth-code-ttl`/`access-token-ttl`/`id-token-ttl`/`refresh-token-ttl`.
- Les clés de signature sont celles du Control Center (rotation CC-ADR-017) ; le JWKS et `/keys/history` conservent les clés retirées pour vérifier les anciens documents.
- Journalisation : les échecs d'authentification OIDC ne renvoient jamais de secret ; les audits `OIDC_*`, `PORTAL_MFA_*`, `PORTAL_SESSION_*` sont corrélés.
- Prérequis production (propriétaire) : domaine/TLS, `CC_OIDC_ISSUER`/`CC_PORTAL_PUBLIC_URL` publics, création des clients réels par édition, décision R-12 sur le coffre de secrets avant multi-opérateurs.
