-- ============================================================
-- Falcon Supabase Migration — 003: Post-Migration Verification
-- Target: Supabase PostgreSQL (Run via Supabase SQL Editor)
-- Purpose: Verify that Stage 1 migration succeeded in full,
--          confirming tables, indexes, triggers, RLS, and policies.
--
-- Structure:
-- 1. Part 1: Automated Assertions (Halts with RAISE EXCEPTION on failure)
-- 2. Part 2: Manual Interpretation Queries (Visual audit for operator)
-- ============================================================

-- ============================================================
-- PART 1: AUTOMATED SECURITY ASSERTIONS
-- Programmatically validates all critical requirements.
-- Halts with descriptive RAISE EXCEPTION if any requirement fails.
-- ============================================================
DO $$
DECLARE
    v_is_public BOOLEAN;
    v_rls_enabled BOOLEAN;
    v_has_privilege BOOLEAN;
    v_policy_count INT;
    v_trigger_exists BOOLEAN;
    v_index_exists BOOLEAN;
    v_broad_policies INT;
BEGIN
    -- [Check 1] Bucket Privacy: falcon-backups must be private
    SELECT public INTO v_is_public FROM storage.buckets WHERE id = 'falcon-backups';
    IF v_is_public IS NULL THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Bucket "falcon-backups" does not exist in storage.buckets.';
    ELSIF v_is_public = TRUE THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Bucket "falcon-backups" is PUBLIC. It must be private to prevent anonymous data exposure.';
    END IF;

    -- [Check 2] Storage RLS: Check for unexpected broad SELECT/ALL policies for anon or public
    SELECT count(*) INTO v_broad_policies
    FROM pg_policies
    WHERE schemaname = 'storage' 
      AND tablename = 'objects'
      AND (cmd IN ('SELECT', 'ALL'))
      AND ('anon' = ANY(roles) OR 'public' = ANY(roles));

    IF v_broad_policies > 0 THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: % broad Storage policy/policies detected granting anon/public read access to storage.objects.', v_broad_policies;
    END IF;

    -- [Check 3] Table RLS: Both tables must exist and have RLS enabled
    SELECT rowsecurity INTO v_rls_enabled FROM pg_tables WHERE schemaname = 'public' AND tablename = 'user_entitlements';
    IF v_rls_enabled IS NULL OR v_rls_enabled = FALSE THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Table public.user_entitlements missing or RLS is disabled.';
    END IF;

    SELECT rowsecurity INTO v_rls_enabled FROM pg_tables WHERE schemaname = 'public' AND tablename = 'shares';
    IF v_rls_enabled IS NULL OR v_rls_enabled = FALSE THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Table public.shares missing or RLS is disabled.';
    END IF;

    -- [Check 4] Client Write Privileges Revocation
    IF has_table_privilege('anon', 'public.user_entitlements', 'INSERT') OR
       has_table_privilege('authenticated', 'public.user_entitlements', 'INSERT') THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Client roles (anon/authenticated) retain INSERT privilege on user_entitlements.';
    END IF;

    IF has_table_privilege('anon', 'public.shares', 'INSERT') OR
       has_table_privilege('authenticated', 'public.shares', 'INSERT') THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Client roles (anon/authenticated) retain INSERT privilege on shares.';
    END IF;

    -- [Check 5] Trigger on auth.users
    SELECT EXISTS (
        SELECT 1 FROM information_schema.triggers 
        WHERE event_object_schema = 'auth' AND event_object_table = 'users' AND trigger_name = 'on_auth_user_created'
    ) INTO v_trigger_exists;
    IF NOT v_trigger_exists THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Trigger on_auth_user_created on auth.users is missing.';
    END IF;

    -- [Check 6] Partial Unique Index on public.shares
    SELECT EXISTS (
        SELECT 1 FROM pg_indexes 
        WHERE schemaname = 'public' AND tablename = 'shares' AND indexname = 'uq_shares_token_active'
    ) INTO v_index_exists;
    IF NOT v_index_exists THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Partial unique index uq_shares_token_active on public.shares is missing.';
    END IF;

    -- [Check 7] Storage Policies Exist
    SELECT count(*) INTO v_policy_count
    FROM pg_policies
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname IN (
        'Allow anon uploads to falcon-backups',
        'Users upload to own folder',
        'Users read own folder',
        'Users update own folder',
        'Users delete own folder'
    );
    IF v_policy_count < 5 THEN
        RAISE EXCEPTION 'VERIFICATION FAILED: Expected 5 Storage policies on storage.objects, found %.', v_policy_count;
    END IF;

    RAISE NOTICE 'AUTOMATED VERIFICATION PASSED: All Stage 1 programmatic security assertions satisfied cleanly.';
END $$;


-- ============================================================
-- PART 2: MANUAL INTERPRETATION QUERIES
-- Operator must inspect the output of these queries to verify
-- business rules that require human audit.
-- ============================================================

-- ------------------------------------------------------------
-- Audit Item M1: Storage Bucket Configuration
-- Expected: public = false
-- ------------------------------------------------------------
SELECT 
    id AS bucket_id,
    name,
    public AS is_public,
    file_size_limit,
    allowed_mime_types
FROM storage.buckets
WHERE id = 'falcon-backups';

-- ------------------------------------------------------------
-- Audit Item M2: All Policies on storage.objects
-- Expected: Exactly 5 Stage 1 policies.
-- Verify that NO permissive policy has qual = 'true' for anon or public.
-- ------------------------------------------------------------
SELECT 
    policyname,
    roles,
    cmd,
    qual AS using_expression,
    with_check AS with_check_expression
FROM pg_policies
WHERE schemaname = 'storage' 
  AND tablename = 'objects'
ORDER BY cmd, policyname;

-- ------------------------------------------------------------
-- Audit Item M3: Table Level Privileges Summary
-- Expected:
-- user_entitlements: anon=false/false, auth=true/false
-- shares: anon=false/false, auth=true/false
-- ------------------------------------------------------------
SELECT 
    'user_entitlements' AS table_name,
    has_table_privilege('anon', 'public.user_entitlements', 'SELECT') AS anon_can_select,
    has_table_privilege('anon', 'public.user_entitlements', 'INSERT') AS anon_can_insert,
    has_table_privilege('authenticated', 'public.user_entitlements', 'SELECT') AS auth_can_select,
    has_table_privilege('authenticated', 'public.user_entitlements', 'INSERT') AS auth_can_insert
UNION ALL
SELECT 
    'shares' AS table_name,
    has_table_privilege('anon', 'public.shares', 'SELECT') AS anon_can_select,
    has_table_privilege('anon', 'public.shares', 'INSERT') AS anon_can_insert,
    has_table_privilege('authenticated', 'public.shares', 'SELECT') AS auth_can_select,
    has_table_privilege('authenticated', 'public.shares', 'INSERT') AS auth_can_insert;

-- ------------------------------------------------------------
-- Audit Item M4: Table Columns, Types, and Nullability
-- Expected:
-- user_entitlements: supabase_user_id (uuid, NOT NULL), email (text, NOT NULL), is_premium (bool, NOT NULL)
-- shares: share_token (text, NOT NULL), owner_supabase_id (uuid, NOT NULL), visibility (text, NOT NULL), status (text, NOT NULL)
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
-- Audit Item M5: Constraints and Foreign Keys
-- Expected:
-- fk_user_entitlements_auth_user (FOREIGN KEY to auth.users)
-- fk_shares_owner_auth_user (FOREIGN KEY to auth.users)
-- fk_shares_recipient_auth_user (FOREIGN KEY to auth.users)
-- ck_shares_visibility (CHECK visibility IN ('PUBLIC', 'PRIVATE'))
-- ck_shares_status (CHECK status IN ('ACTIVE', 'REVOKED'))
-- ------------------------------------------------------------
SELECT 
    tc.table_name,
    tc.constraint_name,
    tc.constraint_type,
    cc.check_clause
FROM information_schema.table_constraints tc
LEFT JOIN information_schema.check_constraints cc
    ON tc.constraint_name = cc.constraint_name
WHERE tc.table_schema = 'public' 
  AND tc.table_name IN ('user_entitlements', 'shares')
ORDER BY tc.table_name, tc.constraint_type;

-- ------------------------------------------------------------
-- Audit Item M6: Entitlements Sample Audit
-- Expected: All rows have is_premium = FALSE (unless pre-existing Premium row),
-- and email is non-empty.
-- ------------------------------------------------------------
SELECT 
    id,
    supabase_user_id,
    email,
    is_premium,
    created_at
FROM public.user_entitlements
LIMIT 20;
