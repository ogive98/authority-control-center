# CC-ADR-036 — mTLS agents et cycle de vie PKI (R-08, L26)

- **Statut** : Accepted (owner-delegated, 2026-12-28)
- **Contexte** : CC-ADR-006 a posé l'agent sortant signé et une phase passive, en laissant ouvert R-08 : émission, rotation, révocation et révocation immédiate des certificats par installation. L26 ferme ce risque dans le Control Center : CA dédiée, certificat par installation, endpoints agents mTLS, console opérateur et preuves de révocation.
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur base jetable.

## Contexte et choix de périmètre

- La tranche est livrée **dans le Control Center** (backend, console Angular, outil PKI, preuves Gate 6, documentation). Aucun fichier de `authority-pro` ni du legacy n'est créé ou modifié : l'intégration cliente du certificat fera l'objet d'un ADR d'impact séparé si le propriétaire l'ouvre.
- **Migration additive V20** : table `cc_agent_certificate` (identifiant, installation, série, sujet, SPKI publique, PEM, empreinte SHA-256, statut `ACTIVE|REVOKED|EXPIRED`, dates d'émission/expiration, révocation et motif), index par installation et index partiel unique d'un seul `ACTIVE` par installation. La chaîne Flyway reste **V1–V20**.
- **La clé privée de la CA ne quitte jamais un répertoire protégé** : elle est provisionnée par fichier (`tools/pki/cc-pki-init.sh`, permissions `0600`, répertoire `0700`) et n'est **jamais stockée en base**, ni dans une sauvegarde SQL, ni exposée par une API. Seuls certificats et clés publiques transitent.
- **Aucun repli** : si la PKI est désactivée ou mal configurée, les routes répondent en échec fermé (`503 CC.AGENT_PKI_DISABLED`) ; le connecteur mTLS n'est pas monté et le port classique ne sert jamais de substitut.

## Décisions

### D-L26-01 — CA du Control Center provisionnée par fichier

- `tools/pki/cc-pki-init.sh` génère une CA EC P-256 auto-signée (`basicConstraints=critical,CA:TRUE,pathlen:0`, `keyUsage=keyCertSign,cRLSign`), un certificat serveur mTLS (`serverAuth`, SAN `localhost`/`127.0.0.1`), un keystore et un truststore PKCS12 et un fichier `mtls.env` (`0600`) contenant chemins et mots de passe. Le truststore est importé par `keytool` (mot de passe par environnement) : avec OpenSSL 4.1, l'export PKCS12 sans clé n'est pas vu comme ancre par le KeyStore de Java (`trustAnchors` vide, démarrage refusé). Refus si une CA existe déjà ; aucun mot de passe n'est affiché ni passé en argument.
- `AgentPkiService` charge la CA au premier usage : contenu PEM, `basicConstraints`, validité courante et **appariement clé/certificat** par signature d'une sonde de 32 octets. Toute incohérence échoue au démarrage de l'usage (`IllegalStateException`), jamais silencieusement.
- Le certificat de la CA est public et servi par `GET /control/v1/agents/ca` (`no-store`) : PEM, empreinte SHA-256, sujet, `notBefore`, `notAfter`.

### D-L26-02 — Émission d'un certificat par installation et rotation

- `POST /control/v1/installations/current/agent-certificate` (route agent authentifiée par la signature Ed25519 existante, `201 Created`, `Cache-Control: no-store`) reçoit `{ "publicKeySpki": "<base64 DER EC P-256>" }`.
- Contrôles : installation `ACTIVE`, instance non `REVOKED|DISABLED`, SPKI EC P-256 valide (courbe `secp256r1` exigée), sinon `400 CC.VALIDATION_FAILED` ou `403`.
- Certificat signé par la CA : sujet `O=Authority Control Center,OU=Agent,CN=<installationId>`, série 96 bits, `notBefore` = maintenant − 5 min, `notAfter` = maintenant + `CC_AGENT_PKI_CERT_VALIDITY` (défaut `P90D`), `BasicConstraints(false)`, `KeyUsage(digitalSignature)`, `ExtendedKeyUsage(clientAuth)`, SKI, AKI, SAN URI `urn:authority:installation:<installationId>`.
- **Rotation** : toute nouvelle émission pour une installation marque le certificat `ACTIVE` précédent `REVOKED` avec motif `ROTATED` dans la même transaction ; la réponse expose `rotatedCertificateId`. L'ancien certificat est refusé dès la requête suivante.
- Audit `AGENT AGENT_CERTIFICATE_ISSUED` (certificat, série, empreinte, expiration, certificat remplacé).

### D-L26-03 — mTLS agents et identité vérifiée à chaque requête

- `AgentMtlsConnectorConfig` ajoute un connecteur Tomcat dédié (port `CC_AGENT_PKI_MTLS_PORT`, adresse `CC_AGENT_PKI_MTLS_ADDRESS`), `certificateVerification=require`, keystore et truststore PKCS12 fournis par le script, TLS 1.3/1.2. Les fichiers et mots de passe sont contrôlés au démarrage ; port `0` = connecteur absent.
- `GET /control/v1/agents/current/identity` n'accepte que les requêtes arrivées sur le port mTLS (`getLocalPort()` comparé au port configuré) ; sur le port HTTP classique, la route répond `404 CC.NOT_FOUND`. Le certificat client provient de `jakarta.servlet.request.X509Certificate`.
- Vérifications par requête : validité temporelle, empreinte SHA-256 retrouvée en base, statut `ACTIVE` (révocation relue à chaque requête, donc **révocation immédiate**), expiration, installation `ACTIVE`, instance non inactive. Échecs : `CC.AGENT_CERTIFICATE_REQUIRED|UNKNOWN|REVOKED|EXPIRED`, `CC.INSTALLATION_REVOKED|UNKNOWN`, `CC.INSTANCE_INACTIVE`.
- Audits : `AGENT AGENT_MTLS_AUTHENTICATED` (certificat, série, empreinte) et `AGENT AGENT_CERTIFICATE_REJECTED` (motif, empreinte) en écriture forcée pour conserver la trace des refus.

### D-L26-04 — Révocation opérateur immédiate et idempotente

- `GET /control/v1/operator/installations/{id}/agent-certificates` (permission `read`, lecture seule, sans audit) liste les certificats avec statut et motif de révocation ; la console **Instances** expose la section « Certificats mTLS ».
- `POST /control/v1/operator/installations/{id}/agent-certificates/{certificateId}/revoke` : `OperatorGuard.requireWrite`, CSRF de session, `X-Step-Up-Code`, `Idempotency-Key`, motif 8–500 caractères. Enregistre l'opération `AGENT_CERTIFICATE_REVOKE` (niveau `L2`, simple contrôle), passe le certificat `REVOKED`/`OPERATOR` et audite `OPERATOR AGENT_CERTIFICATE_REVOKED` (opération, installation, série). Rejeu avec la même clé : même certificat, aucune nouvelle opération ; clé réutilisée pour un autre type ou certificat déjà révoqué : `409 CC.CONFLICT` ; certificat hors installation : `404`.
- La révocation d'un certificat ne révoque ni l'installation ni sa clé Ed25519 : l'agent peut redemander un certificat avec la même clé d'installation, ou l'opérateur peut révoquer l'installation séparément.

### D-L26-05 — Configuration et exploitation

- `cc.agent-pki` : `enabled` (`CC_AGENT_PKI_ENABLED`), `ca-certificate`/`ca-private-key` (`CC_AGENT_PKI_CA_CERT_FILE`/`CC_AGENT_PKI_CA_KEY_FILE`), `certificate-validity` (`CC_AGENT_PKI_CERT_VALIDITY`, défaut `P90D`), `mtls-port` (`CC_AGENT_PKI_MTLS_PORT`, `0` = désactivé), `mtls-address`, `mtls-keystore`/`mtls-keystore-password`, `mtls-truststore`/`mtls-truststore-password`.
- Aucun secret n'est journalisé : empreintes et séries seulement ; le script n'affiche jamais les mots de passe, qui restent dans `mtls.env` (`0600`).
- Runbook `docs/runbooks/AGENT-MTLS.md` : génération, démarrage, émission, rotation, révocation, diagnostic des codes et retour arrière par révocation.

### D-L26-06 — Contrats, console et documentation

- OpenAPI passe en `0.26.0-draft` : `GET /agents/ca`, `GET /agents/current/identity`, `POST /installations/current/agent-certificate`, `GET|POST /operator/installations/{id}/agent-certificates[…]`, schémas `AgentCa`, `AgentCertificate`, `AgentCertificateRequest`, `AgentCertificateRevocationRequest`, `AgentIdentity`.
- `CONTRACTS-CONTROL-V1.md` §3.25, blueprint architecture/modèle de données/menaces (`T-46`), registre des risques (`R-08` clos), plan des lots (L26), Gate 6 (item 19), README, `.env.example`, runbook.
- Migration V20 additive ; toutes les chaînes de versions codées en dur (`tools/gate6/*.mjs`, `MigrationQualificationTest`, docs d'état) passent à V20.

## Conséquences

- R-08 est clos côté Control Center : émission, rotation et révocation immédiate sont modélisées, outillées, auditées et prouvées, sans clé privée de CA en base.
- La révocation est instantanée par construction (relecture en base à chaque requête mTLS), pas par CRL/OCSP : un certificat révoqué est refusé dès la requête suivante. La contrepartie est une lecture indexée par empreinte par requête, bornée et mesurée.
- Restent à la charge des éditions : l'utilisation du certificat par l'agent embarqué, l'intégration dans `authority-pro` et le legacy, la protection OS de la clé privée du certificat et les preuves dans leurs dépôts ; la révocation de la CA elle-même, la distribution multi-instance et le stockage HSM de la CA restent des décisions d'exploitation du propriétaire.

## Preuves (2026-12-28, base jetable `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/agent-mtls-pki-e2e.mjs` : base `authority_cc_gate6_agent_pki`, HTTP 8125, mTLS 8444 ; PKI générée par `tools/pki/cc-pki-init.sh` dans un répertoire temporaire ; migrations V1–V20 ; CA publique `no-store` ; émission, propriétés X.509, rotation (`ROTATED`), refus d'une clé non P-256, rotation de clé d'installation ; mTLS réel via `https.request` avec `ca`/certificat/`servername` ; révocation opérateur (step-up, idempotence, rejeu) puis refus immédiat ; révocation d'installation ; refus du port HTTP classique ; audits `AGENT_CERTIFICATE_ISSUED`/`AGENT_CERTIFICATE_REVOKED`/`AGENT_MTLS_AUTHENTICATED`/`AGENT_CERTIFICATE_REJECTED` ; console, ADR, runbook, CONTRACTS et OpenAPI vérifiés.
- La suite passe **43/43** (base `authority_cc_gate6_agent_pki`, HTTP 8125, mTLS 8444). Piège corrigé dans `tools/pki/cc-pki-init.sh` : l'export PKCS12 sans clé d'OpenSSL 4.1 n'est pas relu comme ancre de confiance par le KeyStore de Java (`trustAnchors parameter must be non-empty`) ; le truststore est désormais importé par `keytool -importcert -storepass:env` (prérequis `keytool` documenté dans le runbook).
- Backend : `./mvnw -B test` — **240 tests, 0 échec, 1 skip** (`MigrationQualificationTest` inclut `cc_agent_certificate`) ; `./mvnw -B -DskipTests package` produit un jar contenant les 7 classes `AgentPki`. BouncyCastle (`bcpkix`/`bcprov`/`bcutil`) est épinglé à **1.87** via la propriété `bouncycastle.version` : le premier passage CI a échoué sur le scan Trivy bloquant du jar (4 vulnérabilités corrigeables dans `bcprov-jdk18on` 1.81.1 : CVE-2026-8763 CRITICAL, CVE-2026-12860, CVE-2026-13506, CVE-2026-5598 HIGH) ; après montée de version, la suite dédiée reste 43/43 et les 240 tests backend sont verts.
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.26.0-draft` validé avec PyYAML.
- Non-régression des dix-neuf suites Gate 6 : `e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42 (premier passage 40/42 sur fenêtre d'expiration temporisée PT8S/PT4S, rejeu immédiat 42/42), `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46, `audit-anchor-e2e` 55/55, `secret-vault-e2e` 58/58 (assertion « aucune migration V21 » mise à jour, L26 portant V20), `backup-pra-e2e` 60/60, `external-supervision-e2e` 60/60 (ADR-034 alignée sur V1–V20), `runtime-client-protection-e2e` 40/40.
- `restore-rollback-test.mjs` : **20/20**, version de schéma courante portée à 20, RTO mesuré **24 353 ms** (cible 4 h), horodatage 2026-12-29T05:16:56.226Z.
- Voir aussi [`runbooks/AGENT-MTLS.md`](../runbooks/AGENT-MTLS.md), [`contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
