# AUTHORITY PRO Remote Agent

## 1. Rôle

Composant léger déployé dans un environnement géré lorsque le Control Center ne peut pas communiquer directement avec les services locaux. Il établit une connexion sortante sécurisée et sert de relais limité pour la télémétrie et les commandes approuvées.

## 2. Non-objectifs

- Ne pas fournir un shell distant général.
- Ne pas exposer une base métier.
- Ne pas devenir un VPN implicite.
- Ne pas contourner les protections locales.
- Ne pas accepter des scripts arbitraires.
- Ne pas décider seul des droits commerciaux ou métier.

## 3. Fonctions

Phase passive :
- enrôlement ;
- heartbeat ;
- identité et version ;
- santé des composants ;
- métriques autorisées ;
- remontée d'événements ;
- statut de synchronisation.

Phase active, après validation sécurité :
- réception de commandes allowlistées ;
- vérification signature, cible, expiration et nonce ;
- contrôle local des préconditions ;
- exécution de l'action intégrée ;
- remontée du résultat ;
- journalisation.

## 4. Connexion

- Connexion sortante HTTPS/mTLS.
- Polling long, SSE ou gRPC streaming selon contraintes réseau et ADR.
- Pas d'ouverture de port entrant obligatoire côté client.
- Backoff exponentiel avec jitter.
- Heartbeat avec intervalle configurable.
- Détection de dérive d'horloge et certificats expirés.

## 5. Enveloppe de commande

Champs conceptuels :
- `command_id`
- `operation_id`
- `agent_id`
- `target_instance_id`
- `command_type`
- `schema_version`
- `issued_at`
- `expires_at`
- `nonce`
- `idempotency_key`
- `parameters`
- `policy_context`
- `signature`

Le secret de signature ne doit jamais être partagé entre tous les agents.

## 6. Cycle de vie

- Création d'une identité d'enrôlement.
- Approbation de l'installation.
- Émission d'un certificat individuel.
- Heartbeat et télémétrie.
- Rotation.
- Révocation.
- Désinstallation.
- Inventaire des agents orphelins.

## 7. Mode hors ligne

- Pas d'exécution de commande expirée.
- Pas d'accumulation illimitée.
- File locale bornée.
- Synchronisation avec déduplication.
- Résultats horodatés.
- Le Control Center affiche clairement données obsolètes et dernière synchronisation.
- Les opérations critiques ne sont pas exécutées sans les conditions de sécurité requises.

## 8. Sécurité

- mTLS.
- Commandes signées.
- Anti-rejeu.
- Allowlist.
- Validation stricte des schémas.
- Droits OS minimaux.
- Sandbox/isolement si nécessaire.
- Mise à jour signée.
- SBOM.
- Journaux protégés.
- Rate limiting.
- Révocation immédiate.

## 9. Déploiement et exploitation

- Package signé.
- Versions supportées.
- Mise à jour progressive.
- Health check local.
- Limites de ressources.
- Logs rotatifs.
- Procédure de diagnostic.
- Compatibilité explicite avec versions Runtime.
- Canal de préproduction avant généralisation.
