# RUNBOOKS D'EXPLOITATION — Control Center

Procédures d'exploitation établies au lot L10 (Gate 6, [CC-ADR-016](../adr/CC-ADR-016-durcissement-gate-6.md)). Elles s'appuient uniquement sur des fonctions livrées et testées ; les limites connues sont indiquées dans chaque runbook.

| Runbook | Usage |
|---|---|
| [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md) | sauvegarde quotidienne chiffrée automatisée (wrapper, timer systemd, verrou, rétention, manifestes), vérification, restauration et PRA |
| [`INCIDENT-RESPONSE.md`](INCIDENT-RESPONSE.md) | compromission d'installation, de licence ou d'opérateur ; chaîne d'audit rompue |
| [`RELEASE-ROLLBACK.md`](RELEASE-ROLLBACK.md) | mise en production d'une version, retour arrière |
| [`KEY-ROTATION.md`](KEY-ROTATION.md) | rotation de la clé maîtresse de signature et des autres clés |
| [`AUDIT-ANCHORING.md`](AUDIT-ANCHORING.md) | ancrage signé du journal d'audit et vérification hors ligne |
| [`SECRET-VAULT.md`](SECRET-VAULT.md) | coffre de secrets à références opaques, statut et rotation en ligne |
| [`EXTERNAL-SUPERVISION.md`](EXTERNAL-SUPERVISION.md) | sonde de santé externe, timer systemd, alertes `DOWN`/`STALE`/`MISSING` et chien de garde |
| [`RUNTIME-CLIENT.md`](RUNTIME-CLIENT.md) | enrôlement outillé, protection OS/TPM de la clé d'installation, tirage du bundle signé, diagnostic des refus et codes stables |
| [`AGENT-MTLS.md`](AGENT-MTLS.md) | CA fichier, connecteur mTLS agents, émission/rotation de certificat, révocation immédiate et diagnostic des refus |


Conventions communes :

- Toutes les commandes d'exploitation se font depuis la racine du projet sur le serveur, pile arrêtée ou démarrée selon le runbook (`docker compose`).
- Aucun mot de passe ni phrase secrète ne s'écrit en argument de ligne de commande : les procédures utilisent une saisie masquée (`read -rs`) rangée dans une variable d'environnement.
- Les bases et conteneurs de test sont jetables ; aucune procédure de test ne s'exécute sur la production.
- Les cibles de service à respecter sont dans [`../hardening/SLO-SLI.md`](../hardening/SLO-SLI.md).
| [BILLING.md](BILLING.md) | Facturation avancée : TVA/CGV, avoirs, relances, multi-devise, export comptable (L27, CC-ADR-037) |
