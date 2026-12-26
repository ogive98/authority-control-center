# Runbook — Ancrage signé du journal d'audit (L21, CC-ADR-031)

## But

Sceller périodiquement la tête du journal d'audit par une ancre signée Ed25519 chaînée, conserver un témoin externe optionnel, et vérifier hors ligne que le journal exporté n'a été ni tronqué ni réécrit.

## Configuration

| Variable | Défaut | Rôle |
|---|---|---|
| `CC_AUDIT_ANCHOR_ENABLED` | `true` | Active le scellement planifié `SYSTEM` |
| `CC_AUDIT_ANCHOR_INTERVAL_MS` | `3600000` | Intervalle entre passages du planificateur |
| `CC_AUDIT_ANCHOR_INITIAL_DELAY_MS` | `60000` | Délai avant le premier passage |
| `CC_AUDIT_ANCHOR_MAX_AGE` | `PT2H` | Au-delà, l'état du statut passe `STALE` |
| `CC_AUDIT_ANCHOR_WITNESS_FILE` | vide | Fichier témoin externe (JSONL en ajout) ; vide = désactivé |

- Le planificateur ne scelle que s'il existe un événement substantiel (`action <> 'AUDIT_ANCHOR_SEALED'`) après la dernière ancre : aucun bruit à vide.
- Un échec d'écriture du témoin n'empêche jamais la création de l'ancre ; il est exposé dans `witness.lastError` (`WITNESS_WRITE_FAILED: <Exception>`).
- L'ancre est signée par la clé de signature **active** (`SigningKeyService.current()`) ; les clés retirées restent publiées sur `/control/v1/keys/history` pour vérifier les anciennes ancres.

## Contrôle courant (console)

1. Ouvrir **Audit** → carte « Ancrage signé de la chaîne ».
2. Vérifier le badge : `FRESH` (ancre récente), `STALE` (aucune ancre depuis `maxAge`), `NONE` (aucune ancre).
3. En cas de `STALE` prolongé : vérifier que le planificateur est activé et que la base est disponible ; sceller manuellement si nécessaire.
4. Vérifier `Témoin` : configuré, date de dernière écriture, et absence d'alerte `lastError`.

## Scellement manuel (ADMIN)

- Console : formulaire de la carte d'ancrage (motif ≥ 8 caractères + code TOTP à 6 chiffres).
- API : `POST /control/v1/operator/audit/anchors` avec `X-CSRF-Token`, `X-Step-Up-Code`, `Idempotency-Key` et corps `{"reason":"..."}`.
- Le rejeu du même `Idempotency-Key` renvoie l'ancre existante sans en créer une nouvelle ; une clé utilisée pour une autre opération renvoie `409 CC.CONFLICT`.
- Chaque scellement manuel est audité `OPERATOR AUDIT_ANCHOR_SEALED` ; un scellement planifié est audité `SYSTEM AUDIT_ANCHOR_SEALED` (`actorId=anchor-scheduler`).

## Export et vérification hors ligne

1. Récupérer les ancres : `GET /control/v1/operator/audit/anchors/export` (permission `audit.read`) → `audit-anchors-AAAA-MM-JJ.jsonl` ; l'export est audité `AUDIT_ANCHORS_EXPORTED`.
2. Récupérer les clés publiques : `GET /control/v1/keys/history` (public, aucune authentification).
3. Récupérer le journal : `GET /control/v1/operator/audit/export` (permission `audit.read`, plafond `CC_AUDIT_EXPORT_MAX_ROWS`) → CSV par séquence croissante.
4. Vérifier hors ligne (aucun réseau, aucun secret) :

```bash
node tools/gate6/audit-anchor-verify.mjs audit-anchors.jsonl keys-history.json audit-export.csv
```

- Sortie attendue : `ANCHORS_OK count=<ancres> headSequence=<tête> auditRows=<lignes>` (code 0).
- Sinon : `ANCHORS_BROKEN reason=<motif>` (code 1) — chaîne d'ancres rompue, `anchorHash` recalculé différent, signature invalide ou clé absente, tête décroissante, journal exporté incomplet (tête absente ou tronquée), `headHash` ou `eventCount` incohérent, ou ligne d'audit altérée.

## En cas de rupture détectée

- **Ancre altérée / signature invalide** : conserver les exports et les clés ; appliquer [`INCIDENT-RESPONSE.md`](INCIDENT-RESPONSE.md) (chaîne d'audit rompue) et investiguer l'accès base/administrateur.
- **Journal tronqué** : comparer `headSequence`/`headHash` du dernier export avec `GET /control/v1/operator/audit/anchors` ; un export tronqué par le plafond `CC_AUDIT_EXPORT_MAX_ROWS` ne couvre pas une ancre plus récente → exporter par plages ou élever le plafond de manière contrôlée.
- **Témoin en échec** : corriger le chemin/permissions du fichier `CC_AUDIT_ANCHOR_WITNESS_FILE` ; les ancres en base restent valides et peuvent être ré-exportées.

## Limite connue

Le témoin est un fichier local optionnel ; son stockage WORM, sa réplication externe, la périodicité de scellement et la vérification périodique hors ligne restent à la charge du propriétaire. La table `cc_audit_anchor` est en ajout seul pour le rôle applicatif, sans stockage WORM.
