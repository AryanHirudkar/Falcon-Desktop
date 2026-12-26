-- ============================================================
-- Falcon Supabase Migration — 001: Read-Only Preflight Checks
-- Target: Supabase PostgreSQL (Run via Supabase SQL Editor)
-- Purpose: Inspect existing schema, tables, constraints, policies,
--          and data prerequisites BEFORE applying Stage 1.
--
-- Safety Guarantees:
-- 1. 100% READ-ONLY: Never writes, alters, or deletes data.
-- 2. Schema-Safe: Uses information_schema and dynamic SQL so it
--    runs cleanly on FRESH, PARTIALLY MIGRATED, or EXISTING databases
--    without failing on "relation does not exist" or "column does not exist".
-- 3. Strict Precondition Enforcement: Actively halts via RAISE EXCEPTION
--    if any blocking condition, incompatible data, or broad policy is found.
-- ============================================================

-- ------------------------------------------------------------
-- 1. Environment & Extension Prerequisites
-- ------------------------------------------------------------
SELECT 
    version() AS postgresql_version,
    current_database() AS database_name,
    current_user AS executing_user;

SELECT 
    extname AS installed_extension,
    extversion AS extension_version
FROM pg_extension
WHERE extname IN ('pgcrypto', 'uuid-ossp', 'pg_net');

-- ------------------------------------------------------------
-- 2. Inventory Existing Tables in 'public' Schema
-- ------------------------------------------------------------
SELECT 
    table_schema,
    table_name,
    table_type
FROM information_schema.tables
WHERE table_schema = 'public' 
  AND table_name IN ('user_entitlements', 'shares', 'backups', 'users');

-- ------------------------------------------------------------
-- 3. Inspect auth.users Account Types (Email vs Non-Email)
--    Falcon is strictly email-authenticated.
-- ------------------------------------------------------------
SELECT 
    count(*) AS total_auth_users,
    count(CASE WHEN email IS NOT NULL AND email <> '' THEN 1 END) AS email_users,
    count(CASE WHEN email IS NULL OR email = '' THEN 1 END) AS non_email_users,
    count(CASE WHEN confirmed_at IS NOT NULL OR email_confirmed_at IS NOT NULL THEN 1 END) AS confirmed_users,
    count(CASE WHEN confirmed_at IS NULL AND email_confirmed_at IS NULL THEN 1 END) AS unconfirmed_users
FROM auth.users;

-- ------------------------------------------------------------
-- 4. Inventory Existing Columns on Candidate Tables
--    (Safe on fresh or existing databases)
-- ------------------------------------------------------------
SELECT 
    table_name,
    column_name,
    data_type,
    is_nullable,
    column_default
FROM information_schema.columns
WHERE table_schema = 'public' 
  AND table_name IN ('user_entitlements', 'shares')
ORDER BY table_name, ordinal_position;

-- ------------------------------------------------------------
-- 5. Inventory Existing Constraints and Indexes
-- ------------------------------------------------------------
SELECT 
    tc.table_name,
    tc.constraint_name,
    tc.constraint_type,
    kcu.column_name
FROM information_schema.table_constraints tc
LEFT JOIN information_schema.key_column_usage kcu
    ON tc.constraint_name = kcu.constraint_name
WHERE tc.table_schema = 'public' 
  AND tc.table_name IN ('user_entitlements', 'shares')
ORDER BY tc.table_name, tc.constraint_type;

SELECT 
    tablename,
    indexname,
    indexdef
FROM pg_indexes
WHERE schemaname = 'public' 
  AND tablename IN ('user_entitlements', 'shares');

-- ------------------------------------------------------------
-- 6. Storage Bucket & Policies: Full Inspection
-- ------------------------------------------------------------
-- Inspect bucket 'falcon-backups'
SELECT 
    id AS bucket_id,
    name AS bucket_name,
    public AS is_public,
    file_size_limit,
    allowed_mime_types
FROM storage.buckets
WHERE id = 'falcon-backups';

-- List ALL policies on storage.objects with complete definitions
SELECT 
    policyname,
    permissive,
    roles,
    cmd,
    qual AS using_expression,
    with_check AS with_check_expression
FROM pg_policies
WHERE schemaname = 'storage' 
  AND tablename = 'objects'
ORDER BY cmd, policyname;

-- ------------------------------------------------------------
-- 7. ACTIVE PREFLIGHT VALIDATION & HALTING ASSERTIONS
-- Validates prerequisites dynamically without assuming table/column existence.
-- Halts with RAISE EXCEPTION if any blocker is discovered.
-- ------------------------------------------------------------
DO $$
DECLARE
    v_bucket_exists BOOLEAN := FALSE;
    v_bucket_is_public BOOLEAN := FALSE;
    v_broad_storage_policies INT := 0;
    v_policy_record RECORD;
    v_has_entitlements BOOLEAN := FALSE;
    v_has_shares BOOLEAN := FALSE;
    v_count INT := 0;
    v_col_type TEXT;
BEGIN
    -- [Assertion 1] Bucket 'falcon-backups' must exist
    SELECT EXISTS (SELECT 1 FROM storage.buckets WHERE id = 'falcon-backups') INTO v_bucket_exists;
    IF NOT v_bucket_exists THEN
        RAISE EXCEPTION 'PREFLIGHT BLOCKER: Storage bucket "falcon-backups" does not exist in storage.buckets. Create the private bucket before running Stage 1.';
    END IF;

    -- [Assertion 2] Bucket 'falcon-backups' must be private
    SELECT public INTO v_bucket_is_public FROM storage.buckets WHERE id = 'falcon-backups';
    IF v_bucket_is_public THEN
        RAISE EXCEPTION 'PREFLIGHT BLOCKER: Storage bucket "falcon-backups" is marked PUBLIC (public=true). It must be private to prevent anonymous data exposure.';
    END IF;

    -- [Assertion 3] Storage.objects RLS must be enabled
    IF NOT EXISTS (
        SELECT 1 FROM pg_tables WHERE schemaname = 'storage' AND tablename = 'objects' AND rowsecurity = true
    ) THEN
        RAISE EXCEPTION 'PREFLIGHT BLOCKER: Row Level Security is NOT enabled on storage.objects.';
    END IF;

    -- [Assertion 4] Broad Storage SELECT/ALL policies granting anon or public access must BLOCK
    FOR v_policy_record IN
        SELECT policyname, cmd, roles, qual
        FROM pg_policies
        WHERE schemaname = 'storage' 
          AND tablename = 'objects'
          AND (cmd IN ('SELECT', 'ALL'))
          AND ('anon' = ANY(roles) OR 'public' = ANY(roles))
    LOOP
        RAISE EXCEPTION 'PREFLIGHT BLOCKER: Broad Storage policy "%" grants % access to %. USING expression: "%". This policy combined with new policies would expose private backup objects.',
            v_policy_record.policyname, v_policy_record.cmd, v_policy_record.roles, v_policy_record.qual;
    END LOOP;

    -- [Assertion 5] Check existing public.user_entitlements if table exists
    SELECT EXISTS (
        SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'user_entitlements'
    ) INTO v_has_entitlements;

    IF v_has_entitlements THEN
        -- Check required column types
        SELECT data_type INTO v_col_type 
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'supabase_user_id';
        
        IF v_col_type IS NOT NULL AND v_col_type <> 'uuid' THEN
            RAISE EXCEPTION 'PREFLIGHT BLOCKER: Column supabase_user_id in user_entitlements has type %, expected uuid.', v_col_type;
        END IF;

        -- Check for NULL supabase_user_id (dynamic query)
        EXECUTE 'SELECT count(*) FROM public.user_entitlements WHERE supabase_user_id IS NULL' INTO v_count;
        IF v_count > 0 THEN
            RAISE EXCEPTION 'PREFLIGHT BLOCKER: % record(s) in user_entitlements have NULL supabase_user_id.', v_count;
        END IF;

        -- Check for orphaned supabase_user_id
        EXECUTE 'SELECT count(*) FROM public.user_entitlements WHERE supabase_user_id NOT IN (SELECT id FROM auth.users)' INTO v_count;
        IF v_count > 0 THEN
            RAISE EXCEPTION 'PREFLIGHT BLOCKER: % record(s) in user_entitlements reference non-existent auth.users.', v_count;
        END IF;

        -- Check for duplicate supabase_user_id
        EXECUTE 'SELECT count(*) FROM (SELECT supabase_user_id FROM public.user_entitlements GROUP BY supabase_user_id HAVING count(*) > 1) d' INTO v_count;
        IF v_count > 0 THEN
            RAISE EXCEPTION 'PREFLIGHT BLOCKER: % duplicate supabase_user_id values exist in user_entitlements.', v_count;
        END IF;
    ELSE
        RAISE NOTICE 'Preflight Note: Table public.user_entitlements does not exist (Fresh install path).';
    END IF;

    -- [Assertion 6] Check existing public.shares if table exists
    SELECT EXISTS (
        SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'shares'
    ) INTO v_has_shares;

    IF v_has_shares THEN
        -- Check owner column type if present
        SELECT data_type INTO v_col_type 
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'owner_supabase_id';
        
        IF v_col_type IS NOT NULL AND v_col_type <> 'uuid' THEN
            RAISE EXCEPTION 'PREFLIGHT BLOCKER: Column owner_supabase_id in shares has type %, expected uuid.', v_col_type;
        END IF;

        -- Check for NULL required fields (if columns exist)
        IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'share_token') THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE share_token IS NULL OR trim(share_token) = ''''' INTO v_count;
            IF v_count > 0 THEN
                RAISE EXCEPTION 'PREFLIGHT BLOCKER: % record(s) in shares have NULL or blank share_token.', v_count;
            END IF;
        END IF;

        IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'visibility') THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE visibility IS NULL OR visibility NOT IN (''PUBLIC'', ''PRIVATE'')' INTO v_count;
            IF v_count > 0 THEN
                RAISE EXCEPTION 'PREFLIGHT BLOCKER: % record(s) in shares have ambiguous/invalid visibility (must be PUBLIC or PRIVATE).', v_count;
            END IF;

            -- Check for PRIVATE shares lacking recipient
            IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'recipient_supabase_id') THEN
                EXECUTE 'SELECT count(*) FROM public.shares WHERE visibility = ''PRIVATE'' AND recipient_supabase_id IS NULL' INTO v_count;
                IF v_count > 0 THEN
                    RAISE EXCEPTION 'PREFLIGHT BLOCKER: % PRIVATE share(s) found with NULL recipient_supabase_id.', v_count;
                END IF;

                EXECUTE 'SELECT count(*) FROM public.shares WHERE recipient_supabase_id IS NOT NULL AND recipient_supabase_id NOT IN (SELECT id FROM auth.users)' INTO v_count;
                IF v_count > 0 THEN
                    RAISE EXCEPTION 'PREFLIGHT BLOCKER: % share(s) found with recipient_supabase_id referencing non-existent auth.users.', v_count;
                END IF;
            END IF;
        END IF;

        IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'status') THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE status IS NULL OR status NOT IN (''ACTIVE'', ''REVOKED'')' INTO v_count;
            IF v_count > 0 THEN
                RAISE EXCEPTION 'PREFLIGHT BLOCKER: % record(s) in shares have ambiguous/invalid status (must be ACTIVE or REVOKED).', v_count;
            END IF;
        END IF;

        -- Check duplicate active tokens
        IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'share_token')
           AND EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'status') THEN
            EXECUTE 'SELECT count(*) FROM (SELECT share_token FROM public.shares WHERE status = ''ACTIVE'' GROUP BY share_token HAVING count(*) > 1) d' INTO v_count;
            IF v_count > 0 THEN
                RAISE EXCEPTION 'PREFLIGHT BLOCKER: % duplicate share_token values found among ACTIVE shares.', v_count;
            END IF;
        END IF;
    ELSE
        RAISE NOTICE 'Preflight Note: Table public.shares does not exist (Fresh install path).';
    END IF;

    RAISE NOTICE 'PREFLIGHT SUCCESS: All Stage 1 safety assertions and prerequisites passed cleanly.';
END $$;
