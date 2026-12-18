# ÉVALUATION DEC-013 — AI Gateway dans le Control Center (lot L8.2)

- **Date** : 2026-12-18
- **Statut** : proposition **owner-delegated design-only** (décision recommandée consignée sans acceptation formelle distincte)
- **Portée** : évaluation DEC-013 « AI Gateway à évaluer » ; **documentation seule, aucun code, aucune dépendance, aucun secret fournisseur**
- **Références** : `docs/PLAN-LOTS.md` phase 8, `docs/pack-control-center/CAHIER-DES-CHARGES.md` §09, `docs/INTEGRATION-GAP-ANALYSIS.md` DEC-013, `docs/blueprint/ARCHITECTURE-CC.md`, ADR-0033 du socle `authority-pro` (AI Gateway, `DOCUMENTED_ONLY`, provider non choisi).

## 1. Question posée

Le pack prévoit un « AI Gateway comme couche d'abstraction, si approuvée » et exige que « l'IA peut interpréter et proposer ; le moteur de politiques décide et le backend exécute ». Faut-il construire un AI Gateway **dans le Control Center** au lot L8 ?

## 2. Contraintes structurantes

1. **Frontière des moteurs** : l'AI Gateway est un moteur du **Runtime** AUTHORITY PRO (ADR-0033) ; l'architecture CC interdit de réimplémenter les moteurs du Runtime et le CC les gouverne par contrat.
2. **Périmètre pilote** : aucune capacité IA n'est nécessaire au pilote Fattorie Covelli (identité opérateur, clients/instances, licences, entitlements, télémétrie/commandes allowlistées, registry/releases, supervision). Le cahier des charges place l'IA en phase 8, hors pilote.
3. **Données** : un gateway IA dans le CC impliquerait le traitement de données d'exploitation (voire de télémétrie) par un fournisseur tiers, des secrets fournisseurs, une politique de rétention et une conformité à documenter — aucun de ces éléments n'est cadré ni approuvé.
4. **Socle inchangé** : le CC ne modifie pas `authority-pro` ; aucun fournisseur de modèle n'est retenu (ADR-0033 `DOCUMENTED_ONLY`, provider non choisi).

## 3. Options

| Option | Description | Avantages | Inconvénients | Verdict |
|---|---|---|---|---|
| **A — AI Gateway dans le CC** | Endpoints proxy vers un fournisseur LLM, clés et quotas gérés par le CC | Centralisation apparente | Duplique un moteur du Runtime (ADR-0033), introduit fournisseur/secrets/données tierces hors cadrage, aucun besoin pilote | **Écartée** |
| **B — Gouvernance par contrat (différée)** | Le CC ne porte aucun moteur IA ; plus tard, il pourrait gouverner des **politiques** (activation par édition/tenant, quotas, plafonds budgétaires) et **observer** l'usage déclaré par l'agent, sur le modèle registry/télémétrie | Respecte la frontière, réutilise les mécanismes existants (documents signés, déclarations fermées, audit) | Nécessite un besoin prouvé et une spécification dédiée | **Retenue comme cible conditionnelle** |
| **C — Aucune action CC** | Statu quo strict | Zéro coût | Laisse DEC-013 ouverte indéfiniment | Insuffisante seule ; complétée par B |

## 4. Recommandation

**Ne pas construire d'AI Gateway dans le Control Center.** Clore DEC-013 comme **non retenue dans le CC** : le moteur IA relève du Runtime (ADR-0033, `DOCUMENTED_ONLY`), le CC se limite à la supervision des connexions et opérations (CC-ADR-014) et, à ce stade, à aucune capacité IA.

Si un besoin réel est ultérieurement prouvé, la seule voie compatible avec l'architecture est **B** : gouvernance et observabilité **par contrat** (déclarations fermées de l'agent, politiques d'activation/quotas, audit), sans proxy de requêtes, sans clé fournisseur ni donnée client dans le CC, et sans décision d'exécution par l'IA (le moteur de politiques décide, le backend exécute).

**Conditions de réouverture** : (1) un cas d'usage pilote ou client validé nécessitant une capacité IA administrée ; (2) une spécification du contrat agent→CC (déclaration d'usage, politiques) et une revue de threat model ; (3) une décision explicite sur le fournisseur côté Runtime (ADR-0033) ; (4) un ADR CC dédié accepté.

## 5. Conséquences

- Aucun code, aucune dépendance, aucun endpoint, aucune migration, aucun secret fournisseur.
- `docs/INTEGRATION-GAP-ANALYSIS.md` : DEC-013 passe de « Différé (hors pilote) » à « Non retenue dans le CC (évaluation L8.2) — moteur Runtime ADR-0033, gouvernance par contrat différée ».
- La navigation et les contrats `/control/v1` restent sans capacité IA.
