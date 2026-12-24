# CC-ADR-026 — Démarrage automatique runtime : bootstrap signé de l'installation (L16)

- **Statut** : Accepted (owner-delegated, 2026-12-24)
- **Contexte** : le Control Center devient le centre de contrôle unique des éditions AUTHORITY (licences, modules, catalogue, abonnements, identités). Chaque application AUTHORITY doit pouvoir se connecter automatiquement à son ouverture, authentifier sa licence et ses modules sans intervention de l'utilisateur, tout en gardant l'identité machine distincte de l'identité utilisateur (OIDC + PKCE + MFA, CC-ADR-024).
- **Décideur** : propriétaire (périmètre du lot) ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte

Les briques existantes permettent déjà à une installation enrôlée de tirer séparément sa licence (`GET /installations/current/license`), son entitlement (`GET /installations/current/entitlements`), ses commandes, son manifeste de release et son catalogue Marketplace, avec des requêtes signées Ed25519. Il manquait un point d'entrée unique de démarrage : une seule requête signée doit retourner un ensemble cohérent, vérifiable hors ligne et borné dans le temps, liant l'identité de l'installation à ses droits courants.

Le lot L16 livre ce contrat côté Control Center : endpoint, réponse, bundle signé, refus et politique de fraîcheur. L'intégration cliente dans chaque édition (agent/SDK, stockage de la clé privée protégé par l'OS, écran d'enrôlement) reste explicitement hors périmètre de ce lot.

## Décisions

### D-L16-01 — Identité machine d'abord, distincte de l'identité utilisateur

- L'enrôlement reste **à usage unique** : un jeton `CCENR-…` fourni par l'opérateur ou l'espace client, une paire Ed25519 générée localement par l'application, la clé publique transmise à `POST /control/v1/installations/enroll` ; la clé privée ne quitte jamais le poste.
- Côté édition, la clé privée doit être protégée par le coffre de l'OS (DPAPI/CNG ou TPM sous Windows, Keychain sous macOS, Secret Service/libsecret sous Linux, Credential Manager selon la plateforme). Le format de stockage et sa validation OS relèvent de l'implémentation cliente (hors périmètre L16).
- Chaque requête de démarrage est signée par l'installation : `X-Installation-Id`, `X-Request-Timestamp`, `X-Request-Signature` sur `METHOD\npathWithQuery\ntimestampMs\nsha256hex(rawBody)`, fenêtre de décalage `cc.security.agent-clock-skew` (défaut `PT5M`). Aucun secret de signature du Control Center n'est distribué aux clients ; seule la clé publique de vérification est consommée.
- L'authentification des utilisateurs reste séparée et interactive : OIDC Authorization Code + PKCE S256 avec MFA TOTP (CC-ADR-024). Le bootstrap machine ne remplace ni ne contourne la connexion utilisateur.

### D-L16-02 — `GET /control/v1/installations/current/bootstrap`

- Endpoint agent authentifié par la signature de requête (ajouté à la liste `permitAll` de `SecurityConfig`, la validation restant entièrement portée par `AgentService.authenticate`), réponse `200 application/json` avec `Cache-Control: no-store`. Installation inconnue → `403 CC.INSTALLATION_UNKNOWN` ; signature absente/invalide → `403 CC.SIGNATURE_INVALID` ; horodatage hors fenêtre → `403 CC.SIGNATURE_TIMESTAMP_SKEW` ; installation révoquée → audit `INSTALLATION_AUTH_REJECTED` (`reason=REVOKED`) et `403 CC.INSTALLATION_REVOKED`.
- **Réponse** : `{
  serverTime,
  installation: { id, instanceId, status, appVersion, platform, hostname, enrolledAt, lastSeenAt, lastHealth },
  instance: { id, customerId, tenantId, name, edition, environment, status },
  customer: { id, name },
  license: { state, document },
  entitlement: { state, assignmentId, document },
  signing: { algorithm, keyId, publicKey },
  bundle: { v, alg, keyId, payload, signature }
}`. Les records de réponse utilisent `@JsonInclude(ALWAYS)` afin que les champs nuls (`hostname`, `lastSeenAt`, `lastHealth`, `tenantId`, documents ou affectation absents) soient toujours présents et explicites dans le JSON.
- **États et documents** : `license.state` ∈ `ACTIVE|GRACE|EXPIRED|REVOKED|NONE` et document signé servi pour `ACTIVE|GRACE|EXPIRED` (jamais pour `REVOKED|NONE`) ; `entitlement.state` ∈ `ACTIVE|SCHEDULED|EXPIRED|REVOKED|NONE` et document servi uniquement pour `ACTIVE`. Une affectation révoquée n'étant plus l'affectation `ASSIGNED` courante, l'état courant devient `NONE` avec `assignmentId = null` et `document = null`.
- **Bundle signé** : enveloppe Ed25519 v1 `{v:1, alg:"ed25519", keyId, payload, signature}` (base64url sans padding) identique au format des documents licence/entitlement, signée par la clé `ACTIVE` du Control Center. Le payload contient `bundleVersion=1`, `issuer="authority-control-center"`, `installationId`, `instanceId`, `customerId`, `edition`, `environment`, `licenseState`, `entitlementState`, `issuedAt`, `refreshAfter`, `offlineCacheUntil` et, **uniquement lorsque le document correspondant est non nul**, `licenseDocumentHash` / `entitlementDocumentHash` (SHA-256 hex du JSON canonique du payload du document signé). Les hashs absents sont omis du payload (et non mis à `null`) pour que le JSON canonique signé soit identique après sérialisation `non_null` et vérification côté client.
- Aucun secret (clé privée, clé maître, mot de passe, secret TOTP, jeton) n'est présent dans la réponse.

### D-L16-03 — Politique de fraîcheur, cache hors ligne et vérification cliente

- **Durées serveur** : `refreshAfter = now + cc.runtime.bootstrap-refresh-after` (défaut `PT15M`), `offlineCacheUntil = now + cc.runtime.bootstrap-offline-ttl` (défaut `PT24H`), avec `refreshAfter = min(refreshAfter, offlineCacheUntil)`. Variables : `CC_RUNTIME_BOOTSTRAP_REFRESH_AFTER`, `CC_RUNTIME_BOOTSTRAP_OFFLINE_TTL` (`.env.example`).
- **Vérification cliente obligatoire avant usage** :
  1. authentifier la clé publique par `keyId` auprès de `/control/v1/keys/history` (ou d'une copie de confiance) — la clé `signing` de la réponse n'est qu'un raccourci indicatif qui doit correspondre à cette clé de confiance ;
  2. vérifier la signature Ed25519 sur le JSON canonique du `payload` (clés triées, UTF-8, sans espaces) et contrôler `v=1`, `alg=ed25519`, `issuer=authority-control-center`, `bundleVersion=1` ;
  3. vérifier la liaison `installationId`, `instanceId`, `customerId`, `edition`, `environment` aux valeurs locales attendues ;
  4. vérifier la fraîcheur : `now ≤ offlineCacheUntil`, rejet d'un `issuedAt` antérieur ou égal au dernier bundle accepté (anti-rejeu), renouvellement conseillé dès `refreshAfter` ;
  5. vérifier la signature de chaque document licence/entitlement (clé `keyId` du document via l'historique) et comparer son hash canonique à `licenseDocumentHash` / `entitlementDocumentHash` ;
  6. n'utiliser un bundle hors ligne que jusqu'à `offlineCacheUntil` et dans les limites propres du document (échéance de licence et période de grâce `graceDays`, échéance de l'entitlement) ; au-delà, **échec fermé** : re-tenter en ligne, puis restreindre ou bloquer l'accès métier selon la politique d'édition.
- **Cache local** : écriture atomique (fichier temporaire + remplacement) uniquement après vérification complète, avec conservation du dernier bundle accepté (clé, hash, `issuedAt`, `offlineCacheUntil`, identité liée). Aucune clé privée ni secret dans le cache.
- **Révocation ou inactivité** : une installation révoquée, une instance ou un client inactif, ou des droits révoqués ne peuvent plus obtenir de bundle valide ; le client doit refuser l'accès en ligne et purger/ignorer le cache au plus tard à son échéance. Toute levée passe par une action opérateur (réactivation, nouveau droit, nouvel enrôlement si l'installation est révoquée).

### D-L16-04 — Contrôles d'activité, refus persistés, audit et absence de migration

- Le service vérifie l'instance (`ACTIVE`) puis le client (`ACTIVE`) avant de signer :
  - instance absente ou non `ACTIVE` → `403 CC.INSTANCE_INACTIVE` ;
  - client absent ou non `ACTIVE` → `403 CC.CUSTOMER_INACTIVE`.
- Chaque refus est journalisé via `AuditService.appendAlways` (transaction `REQUIRES_NEW`, conservée malgré le `ApiException` et `noRollbackFor = ApiException.class`) : `RUNTIME_BOOTSTRAP_REFUSED`, cible `INSTALLATION`, métadonnée `reason = INSTANCE_INACTIVE|CUSTOMER_INACTIVE`.
- Chaque succès audite `RUNTIME_BOOTSTRAP_PULLED` avec `licenseState`, `entitlementState`, `edition`, `keyId`, `offlineCacheUntil`.
- **Aucune migration V17** : le bundle est calculé à la lecture depuis les tables existantes (`cc_managed_instance`, `cc_platform_customer`, `cc_license`, `cc_entitlement_assignment`, `cc_signing_key`) et l'audit utilise `cc_audit_event`. La chaîne Flyway reste V1–V16 et aucun schéma ni contrainte n'est modifié.

### D-L16-05 — Responsabilités et hors périmètre

- **Control Center (livré L16)** : endpoint, signature, réponse, refus, audit, configuration, contrat OpenAPI (`0.16.0-draft`) et contrat d'adaptation client (`IDENTITY-AND-AUTHENTICITY-ADAPTERS.md` §7).
- **Éditions AUTHORITY (hors L16)** : génération et protection OS de la paire Ed25519, appel signé au démarrage et périodique, vérification, cache atomique, mode hors ligne et messages d'erreur ; déclinaison par édition à documenter dans chaque dépôt.
- **Propriétaire / exploitation** : domaine et TLS, sauvegarde des clés de signature, hébergement, politique de conservation des audits, coffre de secrets (R-12), mTLS complet éventuel (CC-ADR-006) restant un chantier séparé.

## Conséquences

- Une application AUTHORITY dispose d'un point d'entrée unique et signé pour son démarrage automatique : identité d'installation, identité d'instance/client, licence, modules et fenêtre de validité hors ligne sont liés cryptographiquement et vérifiables sans secret de signature.
- Les refus (instance/client inactif, installation révoquée) sont explicites, tracés et ne fuient aucun secret ; la révocation opérateur reste immédiatement effective en ligne.
- Le coût de rotation des clés est maîtrisé : les anciens bundles restent vérifiables via l'historique public `/keys/history`, et un nouveau bundle est signé par la clé active suivante.
- L'absence de migration V17 évite tout risque de retour arrière de schéma ; la fonctionnalité est purement additive côté API et documentation.
- Risque résiduel : la protection de la clé privée et la rigueur de la vérification/cache côté client conditionnent la sécurité réelle du démarrage ; tant que les éditions n'ont pas implémenté le client, le bootstrap n'est prouvé que sur le Control Center (voir R-26).

## Preuves (2026-12-24, base jetable `authority_cc_gate6_bootstrap`)

- `tools/gate6/bootstrap-e2e.mjs` : **38/38** — migrations V1–V16 sans V17 ; enrôlement et activation de l'instance ; bootstrap initial sans droit (`NONE`, documents et champs nuls explicites, hashs omis du payload, signature Ed25519 vérifiée avec la clé publiée, Cache-Control `no-store`, audit `RUNTIME_BOOTSTRAP_PULLED`) ; refus d'authentification (`CC.SIGNATURE_INVALID`, `CC.SIGNATURE_TIMESTAMP_SKEW`, `CC.INSTALLATION_UNKNOWN`) ; licence et entitlement `ACTIVE` liés par signature et hash SHA-256 canonique ; plafonnement `refreshAfter` par `offlineCacheUntil` (1 h) ; rotation de clé (nouveau bundle signé par la clé active, ancien bundle vérifiable via la clé `RETIRED` de `/keys/history`) ; licence révoquée (`REVOKED`, document nul, hash omis) ; entitlement révoqué (`NONE`, affectation/document nuls, hash omis) ; instance puis client désactivés (`CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE`, refus `RUNTIME_BOOTSTRAP_REFUSED` persistés, réactivation) ; installation révoquée (`CC.INSTALLATION_REVOKED`, audit `INSTALLATION_AUTH_REJECTED`) ; chaîne d'audit valide (`--verify-audit`).
- Unitaire : `RuntimeBootstrapDocumentsTest` (payload lié, hashs omis si documents absents, enveloppe Ed25519 vérifiée, payload manquant rejeté).
- Backend : `./mvnw -B test` — **178 tests**, 0 échec, 1 skip (dont `RuntimeBootstrapDocumentsTest`, architecture et dérive de contrat).
- Non-régression Gate 6 et backend : voir [`GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
