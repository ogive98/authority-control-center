# CC-ADR-006 — Agent d'instance et canal distant (mTLS, enveloppe signée, phase passive d'abord)

- Statut : Accepted (Gate 1 validé le 2026-12-17)
- Date : 2026-12-17
- Décideurs : propriétaire + sécurité
- Domaines concernés : agent, connectivité, sécurité, mise à jour

## Contexte
Le pack décrit un Remote Agent : connexion sortante, mTLS, phase passive (enrôlement, heartbeat, identité, version, santé, métriques) puis phase active (commandes allowlistées signées, anti-rejeu, expiration, aucun shell arbitraire). L'audit ne trouve aucun agent dans AUTHORITY PRO. Périmètre : AUTHORITY PRO uniquement (CC-ADR-009), instance cible = instance/plateforme AUTHORITY PRO (Java/Angular/PostgreSQL), sans contrainte desktop legacy.

## Décision
1. **Sens et transport** : l'agent initie toujours la connexion sortante HTTPS vers le CC. Identité par installation : certificat mTLS émis à l'enrôlement par une CA du CC (rotation et révocation modélisées), en complément d'une enveloppe de requête signée.
2. **Runtime de l'agent** : Java 21 (même toolchain que le socle AUTHORITY PRO et le CC), sans dépendance lourde ; frontière de contrat testée agent ↔ API. (Option alternative à évaluer en Gate 1 : agent embarqué comme module/point d'entrée séparé du Runtime.)
3. **Enrôlement** : jeton à usage unique généré par l'opérateur, à durée limitée ; l'installation présente sa clé publique.
4. **Phase passive uniquement** au pilote : enrôlement, heartbeat (version, santé, horloge), pull licence et entitlements. Toute commande active est interdite avant Gate 5.
5. **Phase active (Gate 5)** : enveloppe de commande signée (`command_id`, `operation_id`, `agent_id`, `target_instance_id`, `command_type`, `schema_version`, `issued_at`, `expires_at`, `nonce`, `idempotency_key`, `parameters`, `policy_context`, signature), allowlist, anti-rejeu, préconditions, jamais de shell ni de script arbitraire.
6. **Mises à jour** : hors pilote ; manifeste signé requis avant toute mise à jour distante.

## Options considérées
1. **mTLS + signature d'enveloppe, sortant, passif d'abord** — proposée.
2. Signature applicative seule sans mTLS — insuffisante au regard du pack.
3. Polling long / SSE / gRPC — transport à préciser en phase 6 ; polling avec backoff + jitter retenu par défaut.

## Conséquences
- Positives : conforme au pack, identité forte par installation, pas d'ouverture de port côté client.
- Négatives : PKI à opérer (émission/rotation/révocation), complexité accrue.
- Risques : R-08 (PKI), R-09 (commandes actives), R-10 (mises à jour), R-17 (double toolchain).
- Coûts opérationnels : CA, stockage des certificats, surveillance des expirations.

## Sécurité et données
Secret de signature unique par agent, jamais partagé ; droits OS minimaux ; mode hors-ligne borné sans exécution de commande expirée ; révocation immédiate de l'installation.

## Compatibilité et migration
Aucune dépendance à la verticale TS gelée (CC-ADR-002) ni au legacy (CC-ADR-009). L'agent est un nouveau composant ; son intégration au Runtime AUTHORITY PRO fera l'objet d'un ADR d'impact séparé côté authority-pro, non appliqué ici.

## Validation
Tests : enrôlement, jeton rejoué refusé, heartbeat signé, révocation → 403, expiration, mTLS invalide refusé, test hors-ligne/reconnexion, non-rejeu des commandes.
