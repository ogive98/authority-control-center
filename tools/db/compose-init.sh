#!/bin/bash
# Pile locale Docker uniquement (docker-compose.yml) : mots de passe de développement pour les rôles
# créés par 10-roles.sql et propriété de la base transférée au rôle migrateur.
# Ces valeurs par défaut sont refusées par le garde-fou de production (CC_ENV=production).
set -e

psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" <<-EOSQL
    ALTER ROLE cc_app PASSWORD '${CC_APP_DB_PASSWORD:-cc-app-dev}';
    ALTER ROLE cc_migrator PASSWORD '${CC_MIGRATOR_PASSWORD:-cc-migrator-dev}';
    ALTER DATABASE authority_cc OWNER TO cc_migrator;
EOSQL
