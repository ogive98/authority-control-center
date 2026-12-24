# MODÈLE DE MENACE — Control Center AUTHORITY PRO

- **Date** : 2026-12-17 — Phase 1 (Blueprint), proposition Gate 1
- **Périmètre** : Control Center (console opérateur, API `/control/v1`, agent/instance) ; hors périmètre : Runtime AUTHORITY PRO (socle), legacy AUTHORITY.
- **Méthode** : actifs → zones de confiance → menaces (STRIDE adapté) → mesures → risques résiduels. À revoir à chaque lot et avant Gate 6.

## 1. Actifs

| Actif | Pourquoi il compte |
|---|---|
| Clé privée de signature des licences/entitlements | Forger des droits = compromission commerciale |
| Identité opérateur (mot de passe, secret TOTP, clés de secours, session) | Prendre le contrôle du Control Plane |
| Données d'administration (clients, instances, licences, entitlements, opérations) | Cible de modification/fuite |
| Journal d'audit | Traçabilité, preuve ; cible d'altération |
| Jetons d'enrôlement et identités d'installation (clés/certificats) | Enrôler une instance factice ou usurper une instance |
| Secrets techniques (connexion DB, clés de chiffrement MFA, clés API) | Accès complet |
| Disponibilité du contrôle (heartbeat, pulls) | Continuité de service des instances |

## 2. Zones de confiance et hypothèses

```mermaid
flowchart TB
  Z1["Zone 1 — Navigateur opérateur<br/>(non fiable)"] -->|HTTPS| Z2["Zone 2 — Edge CC<br/>Caddy TLS"]
  Z4["Zone 4 — Instance AUTHORITY PRO<br/>(semi-fiable, agent sortant)"] -->|HTTPS/mTLS + signature| Z2
  Z2 --> Z3["Zone 3 — CC API + PostgreSQL admin<br/>(fiable, réseau privé)"]
  Z5["Zone 5 — Runtime AUTHORITY PRO / données métier<br/>(hors accès CC)"] -. "ADR d'impact séparé" .- Z3
  Z6["Zone 6 — Dépôt de secrets<br/>(coffre/ESM, futur)"] --- Z3
```

Hypothèses : le poste opérateur n'est pas de confiance ; l'instance cliente peut être compromise ; le CC n'a aucun accès réseau direct aux bases AUTHORITY PRO ; les dépôts/sources CI sont protégés ; pas de secret dans les documents du dépôt.

## 3. Menaces et mesures

| ID | Menace (catégorie) | Vecteur | Mesures prévues (contrat / lot) | Risque résiduel |
|---|---|---|---|---|
| T-01 | Vol de session opérateur (Spoofing) | XSS, fixation, vol de cookie | Cookie HttpOnly/Secure/SameSite, TTL court, rotation, CSP stricte, révocation de session, plafond de sessions, audit des logins | faible |
| T-02 | Cassage/credential stuffing/phishing (Spoofing) | Mots de passe faibles, réutilisation | argon2id, MFA TOTP obligatoire, throttle login/MFA, clés de secours hachées à usage unique, pas de compte par défaut | moyen |
| T-03 | Détournement de session MFA (Spoofing) | Défi MFA rejoué | Jeton de défi signé, courte durée, à usage unique, liaison opérateur | faible |
| T-04 | Accès horizontal/IDOR/BOLA (Elevation) | Modifier un `instanceId`/`licenseId` | Autorisation serveur par permission + portée, identifiants non devinables, tests négatifs systématiques sur chaque route | faible |
| T-05 | Escalade via rôles/politiques (Elevation) | Erreur d'autorisation, règle ABAC trop large | Catalogue de permissions fixe, deny par défaut, revue des routes, tests d'architecture et d'accès, ABAC inactif au pilote | faible-moyen |
| T-06 | Rejeu de jeton d'enrôlement (Spoofing) | Jeton intercepté/fuité | Jeton à usage unique (hash SHA-256 en base), durée limitée, consommation atomique, révocation possible, un seul affichage | faible |
| T-07 | Enrôlement d'une instance factice (Spoofing) | Jeton volé + clé attaquante | Jeton lié à un client/instance, mTLS/certificat émis à l'enrôlement, révocation immédiate, journalisation | moyen |
| T-08 | Usurpation d'une instance / rejeu de requête (Spoofing/Tampering) | Rejeu d'un heartbeat/pull | Signature de requête (méthode, chemin, horodatage, hash du corps), fenêtre de décalage horloge, mTLS, anti-rejeu des écritures | faible |
| T-09 | Falsification de licence (Tampering) | Forger/modifier un document | Signature asymétrique Ed25519 + `keyId`, canonicalisation stricte, clé privée hors dépôt, vérification côté instance avec clé publique du contrat | faible |
| T-10 | Fuite de la clé de signature (Information disclosure) | Logs, export, dépôt, build | Clé en env/coffre jamais dans le dépôt/logs/exports ; rotation `keyId` ; gitleaks CI ; moindre privilège ; Actuator exposé en `health,info` uniquement et `heapdump.access: none` (CC-ADR-020) | moyen |
| T-11 | Fuite de secrets via erreurs/logs/exports (Information disclosure) | Stack traces, champs sensibles | Erreurs RFC 9457 sans détail sensible ; redaction ; jamais de token/secret en réponse/log ; revue Gate 6 | faible |
| T-12 | Altération de l'audit (Tampering) | Accès DB, suppression de ligne | Append-only, chaînage de hash, ancrages périodiques, rétention gardée ; accès DB restreint | moyen |
| T-13 | Injection SQL (Tampering) | Filtres/recherche/ordre | Requêtes paramétrées, pas de SQL dynamique non contrôlé, validation stricte, tests | faible |
| T-14 | XSS / CSRF / clickjacking (Tampering/Spoofing) | Contenus, requêtes croisées | CSP `default-src 'none'`, CSRF token, en-têtes de sécurité, échappement Angular, validation serveur | faible |
| T-15 | SSRF / accès réseau non maîtrisé (Information disclosure) | Champs URL/host saisis | Au pilote : aucun appel sortant du CC vers une URL fournie ; allowlist si ajouté plus tard | faible |
| T-16 | Déni de service / bourrage (Denial of service) | Rafale login, enroll, heartbeat | Rate limiting par route (login, MFA, récupération, enrôlement, heartbeat), backoff, quotas | moyen |
| T-17 | Décalage d'horloge exploité (Tampering) | Fenêtre de validité | Tolérance bornée + détection, horodatage serveur faisant foi pour les décisions | faible |
| T-18 | Abus opérateur / action L3 sans double contrôle (Repudiation/Elevation) | Opérateur unique, erreur | Step-up TOTP + raison obligatoire, audit corrélé, résidu accepté au pilote (R-05) ; **L11 livré le 2026-12-23 (CC-ADR-021)** : double contrôle automatique dès un 2e ADMIN actif (demandeur et approbateur distincts, approbation TOTP, exécution par le demandeur, hash canonique de charge), matrice `audit.read` effective, plafond de 5 sessions ; résidu mono-opérateur `SINGLE_OPERATOR` tracé | **moyen mitigé** (résidu mono-opérateur tracé ; R-12 avant ouverture multi-opérateurs) |
| T-19 | Accès indu aux données clients (Information disclosure) | Tentative d'ouverture SQL/API admin | Interdiction ADR-0003/0019–0021, aucun lien DB, contrats `/control/v1` seulement, revue Gate 1/6 | faible |
| T-20 | Compromission d'une instance → commandes abusées (phase 6+) | Agent compromis | Gate 5 obligatoire : allowlist, enveloppe signée, nonce, expiration, idempotence, aucun shell ; hors pilote | élevé si activé trop tôt → bloqué par Gate 5 |
| T-21 | Chaîne d'approvisionnement (Tampering) | Dépendances, CI, artefacts | Versions épinglées (Spring Boot 4.1.4, Angular 22.3.4, PostgreSQL 16.16, Node.js 24.24 pour le build, images Docker durcies au build), Dependabot hebdomadaire groupé, gitleaks/Trivy `fs`/Trivy images/SBOM CycloneDX en CI, revue de dépendances, pas de secret en CI (CC-ADR-020, `PATCH-POLICY.md`) | faible (CI distante verte le 2026-12-22, run `51070967676` ; veille Dependabot/Trivy continue) |
| T-22 | Sauvegardes compromises ou non restaurables (Information disclosure/Denial) | Backup non chiffré, restauration non testée | Sauvegarde chiffrée, accès restreint, test de restauration Gate 6 | moyen |
| T-23 | Secrets en clair dans la configuration (Information disclosure) | `.env` mal protégé | Gitignore, jamais affiché, coffre/références opaques avant prod, rotation | faible |
| T-24 | Confusion de périmètre legacy (Elevation) | Réutilisation de formats/routes legacy | CC-ADR-009 : aucune route/format/secret legacy ; revue Gate 1 | faible |
| T-25 | Vol de la clé privée de signature par la base ou une sauvegarde (Information disclosure) | Lecture de `cc_signing_key`, copie d'une sauvegarde en clair | Clé privée chiffrée en base (AES-256-GCM, clé maîtresse hors base), sauvegardes chiffrées, vérification de la chaîne d'audit (CC-ADR-016) ; rotation de la paire Ed25519 par l'administrateur avec historique public des clés (CC-ADR-017) | faible |
| T-26 | Réécriture de l'audit par le compte applicatif (Tampering) | Injection SQL, compte propriétaire ou superutilisateur | Rôle applicatif sans droit de modification sur l'audit, garde-fou de démarrage en production, vérification hors ligne de la chaîne (CC-ADR-016) | faible pour le compte applicatif ; un superutilisateur peut altérer, de façon détectable |
| T-27 | Usurpation d'adresse IP derrière proxy (Spoofing) | En-tête `X-Forwarded-For` forgé, limitation contournée | Interprétation des en-têtes transférés uniquement derrière le proxy, limitation par IP avant hachage (CC-ADR-016) | faible |
| T-28 | Distribution d'une extension Marketplace non maîtrisée ou non autorisée (Tampering/Elevation) | Fiche ou version publiée sans contrôle, artefact substitué, droit accordé à tort | Revue de sécurité et certification obligatoires et définitives avant publication ; manifeste signé Ed25519 avec empreinte SHA-256 de l'artefact ; aucun binaire hébergé ni exécuté par le CC ; catalogue agent limité aux droits `ACTIVE` non expirés et à l'édition, pull audité (`MARKETPLACE_PULLED`) ; mutations opérateur en step-up + motif + idempotence + audit (CC-ADR-018) | faible |
| T-29 | Accès diagnostique abusif aux données d'une instance via le support (Information disclosure/Elevation) | Consentement permanent ou implicite, lecture de données ERP, accès non tracé | Consentement explicite par ticket et instance, fenêtre ≤ 7 jours, révocable, un seul actif par couple ; lecture seule des données **déjà reçues** (télémétrie, registry), jamais des bases métier ; expiration et révocation dérivées à la lecture ; chaque lecture auditée (`SUPPORT_DIAGNOSTIC_VIEWED`) ; consentement accordé/révoqué en step-up + motif + idempotence + audit ; aucune session distante ni commande (CC-ADR-019) | faible |
| T-30 | Fuite d'information par la mesure SLO ou les manifestes d'exploitation (Information disclosure) | Lecture des séries/alertes ou des fichiers de statut par un tiers | `GET /operator/slo/overview` derrière session opérateur (`read`), aucune donnée métier ni secret (endpoints, compteurs, durées, noms de fichiers) ; manifestes `CC_SLO_STATUS_DIR` JSON non secrets, lecture seule bornée (200 fichiers, 64 Ko), chemins non exposés ; ETag limité à `editions` et `me` (pas de cache des réponses dynamiques) | faible |

| T-31 | Fraude ou rejeu de webhook de paiement (Spoofing/Tampering) | Faux événement Stripe, rejeu, montant falsifié | Signature HMAC-SHA256 `Stripe-Signature` avec tolérance bornée, secret hors dépôt (`503` si absent), idempotence `(provider, event_id)`, contrôle session/référence et montant/devise, commande `FAILED` + événement `REJECTED` + audit en cas d'écart, aucune donnée carte dans le CC (CC-ADR-023) | faible |
| T-32 | Détournement de session ou de commande client (Spoofing/Elevation) | Vol de cookie portail, CSRF, IDOR sur commandes/factures/instances, génération de jeton pour une instance d'autrui | Cookie `cc_portal_session` HttpOnly/SameSite/Secure, jeton et CSRF hachés en base, CSRF tourné sur `/me` et exigé sur les mutations, scope systématique par compte (`404` hors compte), jeton d'enrôlement à usage unique affiché une seule fois, throttling des routes publiques d'authentification, audit corrélé | faible |
| T-33 | Détournement du flux OIDC ou vol/rotation de jetons (Spoofing/Tampering) | Interception du code, client public sans PKCE, rejeu de code ou de refresh, secret de client exposé, redirect non enregistré | Authorization Code + PKCE S256 obligatoire, codes hachés à usage unique (consommation atomique), validation stricte `redirect_uris` (HTTPS ou loopback, sans wildcard), secret de client confidentiel haché et affiché une seule fois, refresh opaques rotatifs à usage unique avec révocation de famille et audit `OIDC_REFRESH_REUSE_DETECTED`, jetons signés EdDSA vérifiables via JWKS, throttling par IP sur `/oidc/token` et `/public/auth/mfa/verify`, registre opérateur en step-up + motif + idempotence + audit (CC-ADR-024) | faible |
| T-34 | Falsification d'un document signé ou de son cache hors ligne (Tampering/Spoofing) | Modification du payload de licence, clé inconnue, cache local altéré ou périmé, licence révoquée utilisée hors ligne | Signature Ed25519 vérifiée sur JSON canonique et hash SHA-256 du payload, recherche de clé dans l'historique actif/retiré, état métier de licence relu en base (révocation prioritaire), assertion signée par le CC avec `offlineCacheUntil` borné (`CC_AUTHENTICITY_OFFLINE_CACHE_TTL`, défaut 24 h) et période de grâce explicite, aucun secret de signature chez les clients, refus des états `REVOKED|EXPIRED|INVALID_SIGNATURE|UNKNOWN_KEY|INVALID_DOCUMENT` (CC-ADR-024) | faible |

## 4. Contrôles transverses (synthèse)

- **Authentification** : opérateur mot de passe + TOTP ; agent mTLS + signature de requête ; jeton d'enrôlement à usage unique ; client portail mot de passe + TOTP optionnel et fédération OIDC (Authorization Code + PKCE S256, jetons EdDSA, refresh rotatifs).
- **Autorisation** : permissions par route (`read/create/update/approve/execute/revoke/export`), portée client/instance, deny par défaut ; test négatif obligatoire par lot.
- **Validation** : DTO stricts, refus des champs inconnus, tailles bornées, pagination curseur.
- **Journalisation** : audit append-only corrélé + logs applicatifs sans secrets.
- **Chiffrement** : TLS en transit (HTTPS/mTLS), MFA secrets chiffrés au repos, clés privées hors base ; sauvegardes chiffrées.
- **Réponse à incident** : révocation immédiate d'installation/session/licence, rotation de clé (`keyId`), runbook Gate 6.

## 5. Revue de sécurité du Gate 6 (2026-12-19)

La revue est consignée dans [`../hardening/SECURITY-REVIEW.md`](../hardening/SECURITY-REVIEW.md) (12 constats : 10 corrigés après le lot identité L10.1, 2 acceptés). Les mesures de la revue sont reprises dans les lignes T-01 à T-27 : CSP et en-têtes de sécurité (T-01, T-14), limitation par IP (T-02, T-16), clé privée chiffrée et sauvegardes chiffrées (T-10, T-22, T-25), privilèges minimaux et garde-fou (T-12, T-26), adresse IP réelle (T-27). La révocation et la rotation d'identité opérateur et de la paire de signature sont livrées par le lot L10.1 ([CC-ADR-017](../adr/CC-ADR-017-identite-revocation-rotation.md)) : administration des opérateurs, mot de passe obligatoire, rotation Ed25519 et de `CC_MFA_ENCRYPTION_KEY`. La remédiation du 2026-12-22 ([CC-ADR-020](../adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md), [`../hardening/REMEDIATION-2026-12-22.md`](../hardening/REMEDIATION-2026-12-22.md)) ferme les écarts de version (E1–E11) : Spring Boot 4.1.4 et Actuator réduit (`heapdump.access: none`), Angular 22.3.4, PostgreSQL 16.16 épinglé, Node.js 24.24 pour le build, images Docker durcies (`eclipse-temurin:21.0.13.1_2-jre`, `nginx:1.31.11-alpine`), Dependabot et job CI `images` (Trivy). La CI distante GitHub Actions est verte le 2026-12-22 (run `51070967676`, 6/6 jobs : documentation, frontend, security, backend, migrations, images). Reste ouvert : le coffre à secrets (R-12).

## 6. Hors périmètre / différé

Impersonation, multi-opérateurs, commandes distantes actives, IA — traités dans les phases dédiées (le Marketplace L9.2 est livré par CC-ADR-018, cf. T-28, et le Support L9.3 par CC-ADR-019, cf. T-29, avec diagnostic en lecture seule sous consentement temporaire et aucune session distante ; le fournisseur d'identité OIDC/OAuth2, la MFA et l'authenticité logicielle sont livrés par CC-ADR-024, cf. T-33/T-34, pour toutes les éditions). Toute activation de commande active exige la validation complète du Gate 5. La mesure continue des SLO (CC-ADR-022) n'ajoute aucune surface d'écriture nouvelle.
