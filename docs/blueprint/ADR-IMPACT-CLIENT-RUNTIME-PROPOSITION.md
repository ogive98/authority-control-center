# PROPOSITION D'IMPACT — CLIENT RUNTIME EMBARQUÉ DANS AUTHORITY PRO ET LE LEGACY (non appliquée)

- **Date** : 2026-12-28 — lot L25, document séparé à présenter aux propriétaires des socles.
- **Statut** : **proposition documentaire, non appliquée**. Aucun fichier du dépôt `authority-pro` n'est modifié, aucun fichier du legacy n'est modifié, aucun ADR n'est créé dans ces dépôts.
- **Référence Control Center** : [CC-ADR-035](../adr/CC-ADR-035-protection-cle-client-runtime.md) et client de référence `tools/runtime-client/cc-runtime-client.mjs`.
- **Pourquoi** : L17 a livré le contrat serveur et un client de référence sans stockage de clé. L25 outille la protection OS/TPM, le cache atomique et l'UX d'enrôlement côté Control Center. L'intégration réelle dans chaque édition reste une décision et un lot propres à chaque dépôt (R-26).

## 1. Ce qui ne change pas

- Aucun accès du Control Center à la base, aux API internes ou aux données métier d'AUTHORITY PRO ou du legacy ; aucun privilège SQL, aucun `platform_scope`.
- Access reste la décision finale d'accès ; une licence ou un entitlement n'est jamais une permission.
- Aucun second moteur, aucun remplacement de Commander, du registry ou du catalogue.
- Aucun contrat public du Control Center n'est cassé : la politique et le client sont additifs.
- Aucune clé privée, aucun jeton d'enrôlement et aucun secret de signature ne sont transmis au Control Center ou journalisés.

## 2. Changements proposés (à instruire par un ADR dans chaque dépôt)

### 2.1 Protection native de la clé d'installation

- Générer localement une paire Ed25519 ; la clé privée ne quitte jamais le poste.
- Windows : coffre DPAPI/CNG de l'utilisateur, avec liaison TPM lorsque la politique OS le permet ; pas de fichier PEM, pas de variable d'environnement, pas de ligne de commande.
- macOS : Keychain natif avec contrôle d'accès ; Linux : Secret Service/libsecret ou TPM2 natif.
- Vérifier la politique `clientPolicy` renvoyée à l'enrôlement : `OS_KEYSTORE_OR_TPM`, `softwareFallbackAllowed=false`. Un coffre indisponible doit produire un refus explicite, jamais un repli en clair.
- Rotation : l'opérateur enregistre la nouvelle clé publique (`rotate-key`) ; l'édition génère la nouvelle paire dans le coffre, remplace l'ancienne et reprend le tirage. L'ancienne clé est refusée immédiatement.

### 2.2 UX d'enrôlement et de refus

- Jeton fourni par un champ masqué, un fichier protégé ou une variable d'environnement ; jamais dans l'URL, un log, un écran ou un fichier d'état.
- Répertoire d'état privé (`0700`), fichiers `0600` ; l'état contient l'identité d'installation, la clé publique et le descripteur de coffre, jamais la clé privée ni le jeton.
- Écran de succès : installation, édition, environnement, empreinte de clé, prochaine étape. Écran de refus : code stable, action (jeton expiré/réutilisé, instance inactive, clé refusée, coffre indisponible).
- Prise en charge : ne jamais demander à l'utilisateur de transmettre sa clé privée ; les codes `CC.ENROLLMENT_TOKEN_INVALID`, `CC.INSTALLATION_REVOKED`, `CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE`, `CC.SIGNATURE_INVALID` doivent être affichés sans secret.

### 2.3 Cache runtime atomique et hors ligne borné

- Conserver une seule copie vérifiée du dernier bundle accepté ; écriture temporaire + `fsync` + renommage, `0600`.
- Ne jamais stocker la clé privée, le jeton, un secret de signature ou des données métier dans le cache.
- Conserver `lastIssuedAt` pour l'anti-rejeu entre redémarrages ; refuser `BUNDLE_REPLAYED`, `BUNDLE_STALE`, `BUNDLE_SIGNATURE_INVALID`.
- Purger le cache sur `403 CC.INSTALLATION_REVOKED|CC.INSTALLATION_UNKNOWN|CC.INSTANCE_INACTIVE|CC.CUSTOMER_INACTIVE` ; une panne réseau ne purge pas.
- Après `offlineCacheUntil`, échouer fermé ; la grâce licence ne prolonge pas la fenêtre de cache.

### 2.4 Ordre de démarrage et refus

1. Charger l'état et déprotéger la clé (ou refuser si le coffre est indisponible).
2. Tirer le bundle signé, vérifier la clé via `/keys/history`, la signature, la liaison et la fraîcheur.
3. En cas d'échec réseau, évaluer le cache ; en cas de refus 403, purger et refuser.
4. Évaluer licence, `graceDays` et entitlement avant d'ouvrir les capacités métier.
5. Journaliser localement le code stable et l'empreinte, jamais la clé, le jeton ni le bundle complet.

### 2.5 Legacy

- Le legacy doit disposer de son propre adaptateur et de sa propre installation : pas de clé partagée avec AUTHORITY PRO, pas de base ou d'API Control Center en accès direct.
- Si le legacy ne peut pas utiliser un coffre natif, il doit rester en dehors du démarrage automatique plutôt que dégrader la protection.
- Toute compatibilité de format ou de message doit être décidée dans un ADR legacy séparé, avec ses propres preuves.

### 2.6 Consommation des commandes allowlistées signées et télémétrie (proposée par L28, CC-ADR-038)

- Tirer périodiquement les commandes signées via `GET /control/v1/installations/current/commands` (requête signée par la clé d'installation protégée) et vérifier avant toute action : enveloppe `{v, alg, keyId, payload, signature}`, clé connue via `/control/v1/keys/history`, signature Ed25519 sur JSON canonique, liaison à l'installation et à l'instance (`commandId`, `agentId`, `targetInstanceId`, `commandType`, `schemaVersion`, clé d'idempotence), allowlist `HEALTH_CHECK|SYNC_NOW|COLLECT_TELEMETRY`, expiration. Toute commande non conforme doit être ignorée sans exécution ni rapport.
- N'exécuter que les trois actions allowlistées, **sans shell, sans script ni téléchargement de code** : évaluation locale de santé, rafraîchissement signé du bundle, envoi d'un instantané de télémétrie fermé (`appVersion`, `health`, `collectedAt`, `components`, `metrics`). Le résultat est borné (résumé ≤ 500 caractères, données bornées) et posté sur `POST /control/v1/installations/current/commands/{id}/result`.
- Tenir un registre local atomique et sans secret (`commands-ledger.json`) : résultat par `commandId`, clé d'idempotence, horodatage de rapport ; ne jamais réexécuter une commande déjà exécutée, rejouer le résultat mémorisé en cas d'accusé perdu (`replayed=true`).
- Envoyer la télémétrie sur `POST /control/v1/installations/telemetry` avec une version applicative réelle de l'édition, en distinguant `OK` et `DEGRADED` ; purger le cache sur révocation et refuser toute commande/télémétrie ensuite.
- Émettre les codes stables (`COMMAND_FORMAT_INVALID`, `COMMAND_KEY_UNKNOWN`, `COMMAND_SIGNATURE_INVALID`, `COMMAND_BINDING_MISMATCH`, `COMMAND_UNKNOWN_TYPE`, `COMMAND_EXPIRED`, `COMMANDS_REFUSED`, `TELEMETRY_REFUSED`) dans le journal local sans secret.

## 3. Contrats et tests attendus côté éditions

| Contrat / changement | Nature | Test attendu |
|---|---|---|
| Stockage natif de la clé (DPAPI/CNG, Keychain, Secret Service/TPM2) | nouveau composant | test d'aller-retour, refus si coffre absent, aucun PEM sur disque |
| Enrôlement avec jeton hors ligne de commande | UX + client | jeton absent des logs/état, rejeu refusé, refus explicite |
| État et cache atomiques `0600`/`0700` | stockage | écriture interrompue sans fichier partiel, permissions vérifiées |
| Vérification du bundle et anti-rejeu | client | codes `BUNDLE_*`, `LICENSE_*`, `ENTITLEMENT_*` de L17 |
| Purge sur révocation | client | cache supprimé, `NO_CACHE` ensuite |
| Ordre de démarrage | intégration | aucune capacité métier avant bundle et droits valides |
| Rotation de clé | opérateur + client | ancienne clé `403 CC.SIGNATURE_INVALID`, nouvelle clé acceptée |
| Consommation des commandes allowlistées signées | client | refus avant exécution sur clé inconnue, signature altérée, liaison rompue, type hors allowlist, expiration ; exécution locale sans shell ; registre idempotent ; aucun `POST` pour une commande forgée |
| Télémétrie fermée et vue opérateur | client + serveur | instantané borné (`appVersion`, `health`, `components`, `metrics`), audit `TELEMETRY_RECEIVED`, fraîcheur opérateur |

## 4. Questions pour les propriétaires des socles

1. Quel coffre natif est retenu par édition (DPAPI/CNG, Keychain, Secret Service, TPM2) et quelle preuve de liaison TPM est exigée ?
2. L'enrôlement est-il un écran de premier démarrage, un assistant séparé ou une opération d'administration ? Qui détient le jeton ?
3. Quel ordre de démarrage est compatible avec les portes ADR-0032 et l'Access décisif ?
4. Le legacy partage-t-il le même modèle d'installation ou conserve-t-il un adaptateur distinct ?
5. Quelle politique de rotation et de révocation locale est attendue (période, écran, support) ?

## 5. Ce qui est explicitement non appliqué ici

Aucun fichier de `authority-pro` ou du legacy n'est modifié ; aucune migration ; aucun endpoint ; aucun écran ; aucun ADR dans ces dépôts. Ce document est une entrée de discussion pour leurs propriétaires, alignée sur le client de référence et les politiques L25 (CC-ADR-035) et L28 (CC-ADR-038 — consommation des commandes allowlistées signées et télémétrie) du Control Center.
