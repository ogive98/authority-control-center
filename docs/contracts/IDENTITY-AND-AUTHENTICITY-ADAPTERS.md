# Contrat d'identité et d'authenticité pour les éditions AUTHORITY (L14, CC-ADR-024)

Ce document décrit l'intégration commune à **toutes les éditions AUTHORITY** (PRO, legacy, desktop) pour :
1. l'authentification des utilisateurs abonnés via le Control Center, fournisseur **OpenID Connect / OAuth 2.0** (Authorization Code + PKCE S256) ;
2. la vérification de l'authenticité d'un document signé AUTHORITY (licence, assertion) avec **cache hors ligne signé** et période de grâce ;
3. la connexion automatique de l'application à son ouverture (**démarrage runtime**, bootstrap signé de l'installation, CC-ADR-026).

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

## 7. Démarrage automatique runtime — bootstrap signé de l'installation (L16, CC-ADR-026 ; intégration cliente L17, CC-ADR-027)

L'identité **machine** (installation) est distincte de l'identité **utilisateur** (§3). Au démarrage, l'application s'authentifie par sa clé Ed25519 d'installation et récupère un bundle signé unique liant identité, licence et modules.

### Enrôlement (une seule fois par installation)

1. L'application génère localement une paire Ed25519 ; la clé privée est stockée dans le coffre de l'OS (DPAPI/CNG ou TPM, Keychain, Secret Service, Credential Manager) et n'est **jamais** transmise ni journalisée.
2. L'opérateur ou l'espace client émet un jeton à usage unique `CCENR-…` ; l'application appelle `POST ${issuer}/control/v1/installations/enroll` avec le jeton et sa clé publique SPKI base64 (`token`, `machineFingerprint`, `publicKey`, `appVersion`, `platform`, `hostname?`). La réponse (L17) contient `installationId`, `instanceId`, `client { id, name }`, `edition` et `environment` — la liaison locale complète de l'étape 3 se construit dès l'enrôlement. La réponse ne contient jamais de clé privée ni de secret. L'empreinte `keyFingerprint` (SHA-256 hex de la clé publique SPKI) est visible côté opérateur.

### Rotation de la clé d'installation (L17)

- La clé d'installation (identité machine) est distincte de la clé de signature Ed25519 du Control Center. L'opérateur peut la remplacer via `POST ${issuer}/control/v1/operator/installations/{id}/rotate-key` (session `write`, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, corps `{ publicKey, reason }`).
- La rotation exige une installation `ACTIVE` et une clé Ed25519 SPKI valide différente de la clé courante ; opération `INSTALLATION_KEY_ROTATE` (L2), audit `INSTALLATION_KEY_ROTATED` (`keyFingerprint`, `previousKeyFingerprint`), rejeu idempotent sans doublon.
- Effet immédiat : les requêtes signées avec l'ancienne clé sont refusées (`403 CC.SIGNATURE_INVALID`) ; le client passe à la nouvelle clé pour le bootstrap suivant et réécrit son cache après vérification complète. La liaison installation/instance/client/édition/environnement est inchangée.
- La console opérateur **Instances** affiche `keyFingerprint` et expose l'action « Rotation clé ».

### Politique de protection de clé et client de référence (L25, CC-ADR-035)

- La politique serveur `GET ${issuer}/control/v1/operator/runtime-client/policy` (session opérateur, lecture seule, aucun audit) et le champ `clientPolicy` de la réponse d'enrôlement fixent la protection opposable : `keyProtection.requirement=OS_KEYSTORE_OR_TPM`, fournisseurs acceptés `WINDOWS_DPAPI|MACOS_KEYCHAIN|LINUX_SECRET_SERVICE|TPM2`, `softwareFallbackAllowed=false` ; cache version 1 atomique, fichiers `0600`, répertoire `0700`, aucun secret en clair ; enrôlement par jeton à usage unique, empreinte machine exigée, clé publique seule transmise, jeton par environnement ou fichier (`ENV_OR_FILE`).
- `tools/runtime-client/cc-runtime-client.mjs` implémente cette politique : `enroll`, `pull`, `status`, `fingerprint`, jeton dans `CC_ENROLLMENT_TOKEN` ou `--token-file`, clé privée protégée par DPAPI `CurrentUser` (Windows) ou Secret Service (Linux) via stdin, jamais par argv ni fichier clair ; état `client-state.json` et cache `runtime-cache.json` atomiques (`0600`/`0700`), sans jeton ni clé privée.
- macOS Keychain et TPM2 restent des adaptateurs natifs à fournir par l'édition : le client de référence échoue fermé (`KEYCHAIN_NATIVE_ADAPTER_REQUIRED`, `TPM_ADAPTER_REQUIRED`, `KEY_PROTECTION_UNAVAILABLE`, `KEY_PROTECTION_NOT_ACCEPTED`) plutôt que de dégrader vers un fichier PEM.
- L'intégration embarquée dans `authority-pro` puis le legacy fait l'objet d'une proposition d'ADR d'impact séparée **non appliquée** : [`../blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md`](../blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md). Aucune migration : la chaîne reste V1–V20.

### Certificat mTLS par installation (L26, CC-ADR-036)

Le certificat client mTLS est une **seconde** preuve d'identité machine, émise par la CA du Control Center et indépendante de la clé Ed25519 de signature.

- Émission/rotation : `POST ${issuer}/control/v1/installations/current/agent-certificate` avec les en-têtes signés de l'installation et `{ "publicKeySpki": "<base64 DER EC P-256>" }` ; réponse `201` `no-store` (`certificateId`, `serialNumber`, `certificatePem`, `fingerprintSha256`, `issuedAt`, `expiresAt`, `rotatedCertificateId`, `ca`). Toute nouvelle émission révoque l'ancien certificat `ACTIVE` avec motif `ROTATED` ; audit `AGENT_CERTIFICATE_ISSUED`.
- La **clé privée** du certificat reste locale à l'installation et protégée par le coffre OS/TPM de §7 (L25) ; seuls SPKI, PEM et empreinte SHA-256 transitent. La CA publique est servie par `GET ${issuer}/control/v1/agents/ca` (`no-store`).
- Usage : `GET ${issuer}/control/v1/agents/current/identity` sur le port mTLS uniquement (`CC_AGENT_PKI_MTLS_PORT`), présentation du certificat client ; le port HTTP classique répond `404`. Statut relu en base par empreinte à chaque requête, donc **révocation immédiate** sans CRL/OCSP ; audits `AGENT_MTLS_AUTHENTICATED`/`AGENT_CERTIFICATE_REJECTED`.
- Révocation opérateur : `POST ${issuer}/control/v1/operator/installations/{id}/agent-certificates/{certificateId}/revoke` (session `write`, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, motif 8–500) ; opération `AGENT_CERTIFICATE_REVOKE` (L2), audit `AGENT_CERTIFICATE_REVOKED`, rejeu idempotent. La révocation du certificat ne révoque pas la clé d'installation.
- Codes : `CC.AGENT_PKI_DISABLED` (503), `CC.AGENT_CERTIFICATE_REQUIRED|UNKNOWN|REVOKED|EXPIRED` (403), `CC.INSTALLATION_REVOKED`/`CC.INSTANCE_INACTIVE` (403), `CC.NOT_FOUND` (404). Runbook [`../runbooks/AGENT-MTLS.md`](../runbooks/AGENT-MTLS.md).
- L'utilisation embarquée dans `authority-pro` et le legacy relève d'un ADR d'impact séparé, non appliqué en L26.

### Requête de bootstrap

`GET ${issuer}/control/v1/installations/current/bootstrap` avec les en-têtes signés :
- `X-Installation-Id: <installationId>`
- `X-Request-Timestamp: <epoch ms>`
- `X-Request-Signature: base64(Ed25519(METHOD + "\n" + pathWithQuery + "\n" + timestampMs + "\n" + sha256hex(rawBody)))`

Pour un `GET`, le corps est vide (`sha256hex("")`). La réponse est `Cache-Control: no-store`.

```json
{
  "serverTime": "2026-12-24T10:00:00Z",
  "installation": { "id": "…", "instanceId": "…", "status": "ACTIVE", "appVersion": "1.0.15", "platform": "WINDOWS", "hostname": "poste-01", "enrolledAt": "…", "lastSeenAt": "…", "lastHealth": "OK" },
  "instance": { "id": "…", "customerId": "…", "tenantId": null, "name": "Production", "edition": "pro", "environment": "production", "status": "ACTIVE" },
  "customer": { "id": "…", "name": "Client" },
  "license": { "state": "ACTIVE", "document": { "v": 1, "alg": "ed25519", "keyId": "lic-…", "payload": { }, "signature": "…" } },
  "entitlement": { "state": "ACTIVE", "assignmentId": "…", "document": { "v": 1, "alg": "ed25519", "keyId": "lic-…", "payload": { }, "signature": "…" } },
  "signing": { "algorithm": "ed25519", "keyId": "lic-…", "publicKey": "<SPKI base64>" },
  "bundle": {
    "v": 1, "alg": "ed25519", "keyId": "lic-…",
    "payload": {
      "bundleVersion": 1, "issuer": "authority-control-center",
      "installationId": "…", "instanceId": "…", "customerId": "…",
      "edition": "pro", "environment": "production",
      "licenseState": "ACTIVE", "entitlementState": "ACTIVE",
      "licenseDocumentHash": "<sha256 hex>", "entitlementDocumentHash": "<sha256 hex>",
      "issuedAt": "2026-12-24T10:00:00Z", "refreshAfter": "2026-12-24T10:15:00Z", "offlineCacheUntil": "2026-12-25T10:00:00Z"
    },
    "signature": "<base64url sans padding>"
  }
}
```

`licenseDocumentHash` / `entitlementDocumentHash` sont **absents** du payload lorsque le document correspondant est `null` (états `REVOKED`/`NONE`, entitlement non `ACTIVE`). Une affectation révoquée donne `entitlement: {state:"NONE", assignmentId:null, document:null}`.

### Politique cliente obligatoire

1. **Clé de confiance** : récupérer `/control/v1/keys/history` et retrouver la clé `bundle.keyId` (statut `ACTIVE` ou `RETIRED`). Ne jamais faire confiance à `signing.publicKey` sans l'avoir corrélé à cet historique (ou à une copie de confiance) ; `signing.keyId` doit être égal à `bundle.keyId`.
2. **Signature** : vérifier Ed25519 sur le JSON canonique du `payload` (clés triées, UTF-8, sans espaces) ; contrôler `v=1`, `alg=ed25519`, `issuer=authority-control-center`, `bundleVersion=1`.
3. **Liaison** : `installationId`, `instanceId`, `customerId`, `edition` et `environment` doivent correspondre aux identifiants locaux de l'installation ; sinon refuser.
4. **Fraîcheur et anti-rejeu** : refuser si `now > offlineCacheUntil` ou si `issuedAt` est antérieur ou égal au `issuedAt` du dernier bundle accepté. Rafraîchir en ligne à partir de `refreshAfter` (défaut 15 min) et au plus tard avant `offlineCacheUntil` (défaut 24 h).
5. **Documents** : vérifier la signature de `license.document` et `entitlement.document` (clé du `keyId` du document via `/keys/history`), recalculer le SHA-256 hex du JSON canonique de leur `payload` et exiger l'égalité avec `licenseDocumentHash` / `entitlementDocumentHash` lorsqu'ils sont présents. Refuser tout document non signé ou incohérent.
6. **Cache atomique** : n'écrire le bundle et les documents vérifiés qu'après tous les contrôles (fichier temporaire + remplacement atomique). Ne jamais persister la clé privée ni un secret.
7. **Droits applicables** : utiliser `license.state` (`ACTIVE|GRACE|EXPIRED|REVOKED|NONE`) et `entitlement.state` + modules ; un état non servi ou un document absent ne donne aucun droit. En hors ligne, l'usage reste borné par `offlineCacheUntil`, l'échéance de licence et `graceDays`, et l'échéance de l'entitlement.
8. **Échec fermé** : au-delà de `offlineCacheUntil` ou sans bundle vérifié, bloquer ou restreindre l'accès métier et tenter un bootstrap en ligne. Installation révoquée (`403 CC.INSTALLATION_REVOKED`), instance inactive (`CC.INSTANCE_INACTIVE`) ou client inactif (`CC.CUSTOMER_INACTIVE`) : purge du cache et sortie propre ; toute levée exige une action opérateur (ou un nouvel enrôlement si l'installation est révoquée).

### Client de référence et codes d'erreur (L17)

- `tools/gate6/runtime-client.mjs` est l'implémentation exécutable de cette politique (bibliothèque sans dépendance, modèle pour les éditions). Elle ne stocke aucune clé privée ni secret dans son cache (`cacheVersion=1`, écriture fichier temporaire + remplacement atomique, `trustedKeys` publiques, `lastIssuedAt` persistant pour l'anti-rejeu entre redémarrages).
- Refus de vérification du bundle : `BUNDLE_MISSING`, `BUNDLE_FORMAT_INVALID`, `BUNDLE_KEY_UNKNOWN`, `BUNDLE_SIGNING_KEY_MISMATCH`, `BUNDLE_SIGNATURE_INVALID`, `BUNDLE_BINDING_MISMATCH`, `BUNDLE_TIMESTAMP_INVALID`, `BUNDLE_STALE`, `BUNDLE_REPLAYED`, `BUNDLE_DOCUMENT_INCONSISTENT`. Documents : `LICENSE_KEY_UNKNOWN`/`LICENSE_SIGNATURE_INVALID`/`LICENSE_HASH_MISMATCH`/`LICENSE_BINDING_MISMATCH` et équivalents `ENTITLEMENT_*`. Réseau/ancre : `NETWORK_ERROR` (cache conservé), `KEY_HISTORY_UNAVAILABLE` (échec fermé).
- Évaluation hors ligne : `CACHE_EXPIRED` (au-delà de `offlineCacheUntil`), `LICENSE_REQUIRED`, `LICENSE_REVOKED`, `LICENSE_EXPIRED` (au-delà de `graceDays`), `ENTITLEMENT_INACTIVE`, `ENTITLEMENT_NOT_EFFECTIVE`, `ENTITLEMENT_EXPIRED` ; licence dans la grâce → `licenseState=GRACE` avec accès maintenu dans la fenêtre hors ligne. Un client n'accordant aucun droit hors ligne avant licence/entitlement `ACTIVE` est conforme à cette politique de référence.
- Purge du cache : tout refus `403 CC.INSTALLATION_REVOKED`, `CC.INSTALLATION_UNKNOWN`, `CC.INSTANCE_INACTIVE` ou `CC.CUSTOMER_INACTIVE` purge le cache local ; l'évaluation hors ligne renvoie alors `NO_CACHE`.

### Configuration et exploitation

- Variables CC : `CC_RUNTIME_BOOTSTRAP_REFRESH_AFTER` (défaut `PT15M`), `CC_RUNTIME_BOOTSTRAP_OFFLINE_TTL` (défaut `PT24H`) ; `refreshAfter` est toujours plafonné par `offlineCacheUntil`.
- Audits : `RUNTIME_BOOTSTRAP_PULLED` (succès, métadonnées `licenseState`, `entitlementState`, `edition`, `keyId`, `offlineCacheUntil`) et `RUNTIME_BOOTSTRAP_REFUSED` (raison `INSTANCE_INACTIVE|CUSTOMER_INACTIVE`) ; les refus d'authentification de l'installation restent tracés par les contrôles agent existants (`INSTALLATION_AUTH_REJECTED`) ; rotation de clé : `INSTALLATION_KEY_ROTATED` + opération `INSTALLATION_KEY_ROTATE`.
- Rotation de clé de signature : un bundle émis avant rotation reste vérifiable avec l'ancienne clé `RETIRED` de `/keys/history` ; les nouveaux bundles utilisent la clé `ACTIVE`.
- Prérequis production (propriétaire) : domaine/TLS, sauvegarde des clés de signature, politique de conservation des audits ; l'intégration embarquée dans chaque édition (coffre OS/TPM de la clé privée, UX d'enrôlement et de refus) reste à livrer par dépôt. Le client de référence L25 outille cette intégration côté Control Center et son ADR d'impact (non appliqué) cadre le travail d'`authority-pro` et du legacy.
