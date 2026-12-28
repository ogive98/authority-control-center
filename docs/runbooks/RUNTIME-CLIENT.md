# RUNBOOK — Client runtime, enrôlement et protection de clé

- **Objet** : enrôler un poste avec le client runtime de référence, protéger la clé d'installation dans le coffre OS/TPM, tirer le bundle signé et diagnostiquer les refus.
- **Outils** : `tools/runtime-client/cc-runtime-client.mjs`, `tools/runtime-client/key-store.mjs`, `tools/runtime-client/atomic-store.mjs`, bibliothèque `tools/gate6/runtime-client.mjs` (CC-ADR-035, preuve `tools/gate6/runtime-client-protection-e2e.mjs`).
- **Référence** : politique `GET /control/v1/operator/runtime-client/policy`, ADR d'impact [`../blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md`](../blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md).

## 1. Prérequis et principe

- Node.js 24 ; aucun module natif.
- Jeton d'enrôlement `CCENR-…` émis par l'opérateur, à usage unique, avec une durée de vie bornée.
- Répertoire d'état dédié, hors du dépôt applicatif, permissions `0700`, fichiers `0600`.
- La clé privée Ed25519 reste dans le coffre OS/TPM. Le client de référence refuse toute plateforme sans coffre : aucun repli vers un fichier PEM, une variable d'environnement ou un paramètre de commande.

| Plateforme | Coffre de référence | État |
|---|---|---|
| Windows | DPAPI portée `CurrentUser` (PowerShell, stdin) | livré et prouvé L25 |
| Linux | Secret Service via `secret-tool` (stdin) | livré ; dépend du service utilisateur |
| macOS | Keychain natif | adaptateur natif requis par l'édition ; le CLI échoue fermé |
| Linux/Windows TPM2 | TPM2 natif | adaptateur natif requis par l'édition ; le CLI échoue fermé |

## 2. Enrôlement

Créer le jeton dans la console **Instances** (opérateur, step-up), puis :

```bash
export CC_ENROLLMENT_TOKEN='CCENR-…'   # ne pas l'écrire dans un fichier non protégé
node tools/runtime-client/cc-runtime-client.mjs enroll \
  --base-url https://control.example \
  --state-dir "$HOME/.authority-runtime" \
  --app-version 1.0.0
unset CC_ENROLLMENT_TOKEN
```

Variantes :

- `--token-file /chemin/protégé/jeton` si le jeton est fourni par un coffre de fichier.
- `--provider windows-dpapi` ou `--provider linux-secret-service` pour imposer un coffre.
- `--json` pour une sortie machine sans secret.

Sortie attendue :

```text
ENROLLED installation=<uuid> instance=<uuid> edition=pro environment=production protection=WINDOWS_DPAPI fingerprint=<sha256> stateDir=<chemin>
```

Le jeton n'est jamais affiché. `client-state.json` contient l'identité, la clé publique, l'empreinte, le descripteur de coffre et la liaison ; il ne contient ni clé privée ni jeton. Le blob DPAPI ne contient pas de PEM.

## 3. Tirage et statut

```bash
node tools/runtime-client/cc-runtime-client.mjs pull --state-dir "$HOME/.authority-runtime"
node tools/runtime-client/cc-runtime-client.mjs status --state-dir "$HOME/.authority-runtime"
node tools/runtime-client/cc-runtime-client.mjs fingerprint --state-dir "$HOME/.authority-runtime"
```

- `RUNTIME_PULLED … usable=true|false rights=…` : bundle vérifié et cache réécrit atomiquement.
- `RUNTIME_REFUSED code=… status=… purged=…` : refus serveur ; `CC.INSTALLATION_REVOKED`, `CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE` purgent le cache.
- `RUNTIME_STATUS cache=PRESENT|MISSING usable=… reason=…` : évaluation hors ligne sans clé privée.
- `--require-usable` fait sortir `3` si le cache n'accorde pas de droits.

Codes de sortie : `0` succès ; `2` usage ou configuration ; `3` refus runtime, coffre indisponible ou droits absents ; `1` erreur inattendue.

## 4. Diagnostic

| Symptôme | Vérifier | Action |
|---|---|---|
| `TOKEN_MISSING` | variable `CC_ENROLLMENT_TOKEN` ou `--token-file` | fournir un jeton sans le mettre dans l'historique du shell |
| `ENROLLMENT_REJECTED` (403) | jeton expiré/réutilisé, instance désactivée | émettre un nouveau jeton dans la console, vérifier l'instance |
| `KEY_PROTECTION_UNAVAILABLE` | `powershell.exe` ou `secret-tool` | installer le coffre OS ou fournir l'adaptateur natif de l'édition |
| `KEY_PROTECTION_NOT_ACCEPTED` | `clientPolicy.acceptedProviders` | utiliser un fournisseur accepté ; ne jamais forcer un repli logiciel |
| `KEY_BLOB_MISSING` | fichier `installation-key-*.dpapi` | restaurer le coffre ou ré-enrôler avec un nouveau jeton |
| `KEY_UNPROTECT_FAILED` | profil utilisateur, TPM/DPAPI, blob altéré | ré-enrôler ; ne pas copier un blob entre utilisateurs ou machines |
| `RUNTIME_REFUSED CC.SIGNATURE_INVALID` | rotation de clé par l'opérateur | ré-enrôler le poste avec la nouvelle clé ; l'ancienne est refusée |
| `RUNTIME_STATUS … NO_CACHE` | premier démarrage ou purge | lancer `pull` en ligne ; vérifier le réseau |
| `BUNDLE_STALE` / cache expiré | horloge, `offlineCacheUntil` | rétablir le réseau et tirer ; ne pas prolonger localement |

## 5. Rotation et révocation

- **Rotation** : l'opérateur appelle `POST /control/v1/operator/installations/{id}/rotate-key` avec la nouvelle clé publique. L'édition génère la nouvelle paire dans le coffre et remplace l'ancienne ; l'ancienne clé reçoit immédiatement `403 CC.SIGNATURE_INVALID`.
- **Révocation** : l'opérateur révoque l'installation. Le prochain `pull` reçoit `CC.INSTALLATION_REVOKED`, purge le cache et `status` renvoie `NO_CACHE`.
- **Perte de clé** : ré-enrôlement avec un nouveau jeton ; ne jamais restaurer un blob DPAPI d'un autre utilisateur ou d'une autre machine.

## 6. Sécurité et limites

- Le client de référence ne transmet jamais la clé privée, le jeton ou un secret de signature au Control Center ; la réponse d'enrôlement est contrôlée pour détecter toute fuite de matériel privé.
- DPAPI lie le blob à l'utilisateur Windows ; une copie vers un autre profil échoue. La liaison TPM dépend de la politique OS (DPAPI/CNG), elle n'est pas simulée par le client.
- macOS Keychain et TPM2 exigent un adaptateur natif dans l'édition ; le CLI refuse explicitement plutôt que d'utiliser `security` en ligne de commande, qui exposerait le secret dans les arguments.
- Le cache ne contient que des documents publics signés et des clés publiques ; il ne remplace pas une révocation en ligne au-delà de `offlineCacheUntil`.
- Le coffre de secrets du Control Center reste soumis à R-12 ; l'intégration embarquée dans `authority-pro` et le legacy reste à livrer par leurs dépôts (R-26).
