# RUNBOOK — mTLS agents et cycle de vie PKI

- **Objet** : provisionner la CA du Control Center, démarrer le connecteur mTLS agents, émettre et rotationner un certificat par installation, révoquer immédiatement un certificat et diagnostiquer les refus.
- **Outils** : `tools/pki/cc-pki-init.sh`, `tools/gate6/agent-mtls-pki-e2e.mjs` (CC-ADR-036).
- **Références** : contrats [`../contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md) §3.25, [`../contracts/control-v1.openapi.yaml`](../contracts/control-v1.openapi.yaml) `0.26.0-draft`, ADR [`../adr/CC-ADR-036-mtls-agents-pki.md`](../adr/CC-ADR-036-mtls-agents-pki.md).

## 1. Principes

- La CA est **par fichier** : `ca.key` ne quitte jamais le répertoire protégé (`0700`, clé `0600`) et n'est **jamais** écrite en base, dans un export ou dans une sauvegarde SQL.
- Le certificat est propre à une installation. Une nouvelle émission révoque l'ancien certificat (`ROTATED`) dans la même transaction.
- La révocation est **immédiate** : chaque requête mTLS relit le certificat en base par empreinte SHA-256 ; un certificat révoqué est refusé à la requête suivante, sans CRL ni OCSP.
- Les routes agents mTLS ne sont servies que sur le port mTLS configuré ; sur le port HTTP classique elles répondent `404`.

## 2. Provisionner la PKI

```bash
sudo install -d -m 0700 -o authority-cc -g authority-cc /etc/authority-cc/pki
sudo -u authority-cc tools/pki/cc-pki-init.sh --out /etc/authority-cc/pki --mtls-port 8444
```

Produit : `ca.crt`, `ca.key` (`0600`), `server.crt`, `server.key` (`0600`), `mtls-keystore.p12`, `mtls-truststore.p12`, `mtls.env` (`0600`). Le script refuse un répertoire contenant déjà une CA et n'affiche aucun mot de passe. Prérequis : `openssl` et `keytool` (JDK/JRE 21, via `JAVA_HOME` ou `PATH`) ; le truststore est importé par `keytool` car l'export PKCS12 sans clé d'OpenSSL n'est pas relu comme ancre de confiance par le KeyStore de Java.

Charger l'environnement (les chemins sont déjà absolus dans `mtls.env`) :

```bash
set -a
. /etc/authority-cc/pki/mtls.env
set +a
```

## 3. Démarrer le backend avec mTLS

Variables (`application.yml`, bloc `cc.agent-pki`) :

| Variable | Rôle | Défaut |
|---|---|---|
| `CC_AGENT_PKI_ENABLED` | active la PKI (CA + émission) | `false` |
| `CC_AGENT_PKI_CA_CERT_FILE` | certificat de la CA (PEM) | vide |
| `CC_AGENT_PKI_CA_KEY_FILE` | clé privée de la CA (PEM, `0600`) | vide |
| `CC_AGENT_PKI_CERT_VALIDITY` | durée de validité d'un certificat agent | `P90D` |
| `CC_AGENT_PKI_MTLS_PORT` | port du connecteur mTLS (`0` = désactivé) | `0` |
| `CC_AGENT_PKI_MTLS_ADDRESS` | adresse d'écoute du connecteur | `127.0.0.1` |
| `CC_AGENT_PKI_MTLS_KEYSTORE` / `_PASSWORD` | keystore PKCS12 serveur | vide |
| `CC_AGENT_PKI_MTLS_TRUSTSTORE` / `_PASSWORD` | truststore PKCS12 (CA) | vide |

Le démarrage échoue si un fichier ou un mot de passe manque alors que `CC_AGENT_PKI_ENABLED=true` ou que le port mTLS est non nul. La clé et le certificat de CA sont appariés au premier usage ; une incohérence est refusée.

Contrôles :

```bash
curl -sS -D - http://127.0.0.1:8081/control/v1/agents/ca   # 200 ou 503 si PKI désactivée, Cache-Control: no-store
curl -sS -o /dev/null -w '%{http_code}\n' https://127.0.0.1:8444/control/v1/agents/current/identity \
  --cacert /etc/authority-cc/pki/ca.crt                           # 403 CC.AGENT_CERTIFICATE_REQUIRED sans certificat client
```

## 4. Émettre ou rotationner le certificat d'une installation

L'agent s'authentifie d'abord avec sa clé Ed25519 d'installation (en-têtes `X-Installation-Id`, `X-Request-Timestamp`, `X-Request-Signature`) et envoie une clé publique EC P-256 :

```http
POST /control/v1/installations/current/agent-certificate
Content-Type: application/json

{ "publicKeySpki": "<base64 DER SubjectPublicKeyInfo EC P-256>" }
```

Réponse `201` (`no-store`) : `certificateId`, `installationId`, `instanceId`, `serialNumber`, `subjectDn`, `certificatePem`, `fingerprintSha256`, `issuedAt`, `expiresAt`, `rotatedCertificateId` (ancien certificat, `ROTATED`), `ca`.

- Une clé non EC P-256 est refusée `400 CC.VALIDATION_FAILED`.
- Une installation révoquée est refusée `403 CC.INSTALLATION_REVOKED` ; une instance inactive `403 CC.INSTANCE_INACTIVE`.
- Conserver le PEM côté agent avec la clé privée correspondante ; la clé privée du certificat reste locale et protégée par l'OS (voir `RUNTIME-CLIENT.md`).

## 5. Utiliser le certificat (agent)

Se présenter sur le port mTLS avec le certificat émis et la CA :

```bash
curl -sS https://control.example:8444/control/v1/agents/current/identity \
  --cacert ca.crt --cert agent.crt --key agent.key
```

Réponse : `installationId`, `instanceId`, `certificateId`, `serialNumber`, `fingerprintSha256`, `expiresAt`, `certificateStatus`, `installationStatus`. Chaque succès est audité `AGENT_MTLS_AUTHENTICATED`.

## 6. Révoquer un certificat (opérateur)

Console **Instances** → bouton **Certificats** → sélectionner l'installation → section « Certificats mTLS » → **Révoquer** (motif 8–500 caractères, code TOTP de step-up).

API équivalente (session opérateur, CSRF, step-up, idempotence) :

```http
POST /control/v1/operator/installations/{installationId}/agent-certificates/{certificateId}/revoke
X-CSRF-Token: <jeton de session>
X-Step-Up-Code: <code TOTP à 6 chiffres>
Idempotency-Key: <uuid>

{ "reason": "poste remplacé" }
```

Effets : certificat `REVOKED`/`OPERATOR`, opération `AGENT_CERTIFICATE_REVOKE` (L2), audit `AGENT_CERTIFICATE_REVOKED`, refus mTLS immédiat. Rejouer la même `Idempotency-Key` renvoie le même certificat sans nouvelle opération ; un certificat déjà révoqué ou une clé réutilisée pour un autre usage renvoie `409 CC.CONFLICT`.

La révocation du certificat ne révoque pas l'installation : utiliser `POST /control/v1/operator/installations/{id}/revoke` pour couper aussi la signature Ed25519.

## 7. Diagnostic des refus

| Code | Cause | Action |
|---|---|---|
| `CC.AGENT_PKI_DISABLED` (503) | PKI désactivée ou CA absente | activer `CC_AGENT_PKI_ENABLED`, fournir les fichiers |
| `CC.AGENT_CERTIFICATE_REQUIRED` (403) | aucun certificat client présenté | présenter le certificat sur le port mTLS |
| `CC.AGENT_CERTIFICATE_UNKNOWN` (403) | empreinte absente en base | réémettre un certificat |
| `CC.AGENT_CERTIFICATE_REVOKED` (403) | certificat révoqué (`ROTATED`/`OPERATOR`) | réémettre si l'installation est active |
| `CC.AGENT_CERTIFICATE_EXPIRED` (403) | certificat expiré ou pas encore valide | réémettre |
| `CC.INSTALLATION_REVOKED` (403) | installation révoquée | procédure d'incident |
| `CC.INSTANCE_INACTIVE` (403) | instance révoquée/désactivée | vérifier l'instance |
| `CC.NOT_FOUND` (404) | requête arrivée sur le port HTTP classique | utiliser le port mTLS |

Les refus sont audités `AGENT_CERTIFICATE_REJECTED` (motif et empreinte) ; les émissions et révocations sont visibles dans **Audit** avec les séries concernées. Aucun secret ni contenu de clé privée n'apparaît dans les réponses ou l'audit.

## 8. Retour arrière et rotation de la CA

- Désactiver le mTLS : `CC_AGENT_PKI_MTLS_PORT=0`, redémarrer. Les certificats restent en base, la révocation opérateur reste disponible.
- Rotation de la CA : provisionner un nouveau répertoire, démarrer avec le nouveau couple CA, réémettre les certificats (chaque émission révoque l'ancien). L'ancienne CA n'est plus acceptée par le nouveau truststore.
- La révocation de la CA elle-même et le stockage HSM restent des procédures d'exploitation du propriétaire, hors du périmètre code du Control Center.
