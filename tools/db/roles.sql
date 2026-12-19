-- Rôles à privilèges minimaux du Control Center (CC-ADR-016).
-- À exécuter avec psql, en tant que superutilisateur, en se connectant à la base du Control Center :
--   psql -h <hote> -U postgres -d authority_cc -v ON_ERROR_STOP=1 -f tools/db/roles.sql
--   psql -h <hote> -U postgres -d authority_cc -v ON_ERROR_STOP=1 \
--     -c "alter database authority_cc owner to cc_migrator"
-- Puis fixer les mots de passe hors de l'historique shell :  psql ... -c "\password cc_app"  puis cc_migrator.
-- Idempotent. À exécuter sur toute base nouvelle (première installation, base restaurée) :
-- les privilèges par défaut sont propres à chaque base.
--
-- cc_migrator : propriétaire des objets, exécute les migrations Flyway (CC_FLYWAY_USER).
-- cc_app      : rôle de l'application (CC_DB_USER), lecture et écriture, mais ni modification
--               ni suppression possible sur l'audit cc_audit_event.

do $$
begin
    if not exists (select 1 from pg_roles where rolname = 'cc_migrator') then
        create role cc_migrator login nosuperuser nocreaterole nocreatedb noreplication;
    end if;
    if not exists (select 1 from pg_roles where rolname = 'cc_app') then
        create role cc_app login nosuperuser nocreaterole nocreatedb noreplication;
    end if;
end
$$;

-- tables créées ensuite par cc_migrator (migrations Flyway) : droits accordés automatiquement
alter default privileges for role cc_migrator in schema public
    grant select, insert, update, delete on tables to cc_app;

-- tables déjà existantes
grant select, insert, update, delete on all tables in schema public to cc_app;

-- l'audit est en ajout seul pour l'application ; la table n'existe pas avant la première migration
-- (d'où le bloc conditionnel) et V8 applique le même retrait une fois la table créée
do $$
begin
    if to_regclass('public.cc_audit_event') is not null then
        revoke update, delete, truncate on table cc_audit_event from cc_app;
    end if;
end
$$;
