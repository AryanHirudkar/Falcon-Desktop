-- ============================================================
-- Falcon Supabase Migration — 004: Stage 1 Behavioral Rollback
-- Target: Supabase PostgreSQL (Run via Supabase SQL Editor)
--
-- ============================================================
-- ARCHITECTURAL NOTICE:
-- This script performs a BEHAVIORAL ROLLBACK (Feature Disable).
-- It does NOT claim to restore the database to an identical prior state.
-- ============================================================
--
-- PREREQUISITE CHECKLIST (MUST BE COMPLETED BEFORE RUNNING STAGE 1):
-- Before running 002_stage1_schema_and_policies.sql, the operator MUST:
-- [ ] Execute 001_preflight_checks.sql in full.
-- [ ] Save the query output of Section 6 (Existing Policies on storage.objects)
--     to a secure local text file. If custom policies existed prior to Stage 1,
--     their exact definitions will be needed to manually re-apply them.
-- [ ] Ensure an active database backup exists via Supabase Dashboard or pg_dump.
--
-- WHAT THIS ROLLBACK SCRIPT DOES:
-- 1. Drops the automated entitlement trigger 'on_auth_user_created' on auth.users.
-- 2. Drops the trigger function 'public.handle_new_user()'.
-- 3. Drops all RLS policies on public.user_entitlements and public.shares,
--    locking both tables into a deny-all state for client roles.
-- 4. Removes Stage 1 authenticated Storage policies on storage.objects.
-- 5. Revokes all permissions granted on public.user_entitlements and public.shares.
-- 6. PRESERVES the 'Allow anon uploads to falcon-backups' policy on storage.objects
--    so desktop client background uploads continue functioning without interruption.
-- 7. PRESERVES the tables public.user_entitlements and public.shares, including
--    their columns, constraints, partial indexes, and all existing data.
--    ZERO records are deleted.
--
-- WHAT THIS ROLLBACK SCRIPT DOES NOT DO:
-- - It does NOT drop tables or restore dropped objects.
-- - It does NOT recreate pre-existing custom policies if any were removed.
-- ============================================================

BEGIN;

-- ------------------------------------------------------------
-- 1. Remove Trigger & Function from auth.users
-- ------------------------------------------------------------
DROP TRIGGER IF EXISTS on_auth_user_created ON auth.users;
DROP FUNCTION IF EXISTS public.handle_new_user();

-- ------------------------------------------------------------
-- 2. Remove Stage 1 RLS Policies on Tables
--    (Tables remain with RLS enabled; absence of policies denies all client access)
-- ------------------------------------------------------------
DROP POLICY IF EXISTS "Users read own entitlement" ON public.user_entitlements;
DROP POLICY IF EXISTS "Owners read own shares" ON public.shares;
DROP POLICY IF EXISTS "Recipients read their shares" ON public.shares;

-- ------------------------------------------------------------
-- 3. Remove Stage 1 Authenticated Storage Policies
--    CRITICAL: Preserves 'Allow anon uploads to falcon-backups' intact!
-- ------------------------------------------------------------
DROP POLICY IF EXISTS "Users upload to own folder" ON storage.objects;
DROP POLICY IF EXISTS "Users read own folder" ON storage.objects;
DROP POLICY IF EXISTS "Users update own folder" ON storage.objects;
DROP POLICY IF EXISTS "Users delete own folder" ON storage.objects;

-- ------------------------------------------------------------
-- 4. Revoke Client Table Permissions
-- ------------------------------------------------------------
REVOKE ALL ON public.user_entitlements FROM authenticated, anon;
REVOKE ALL ON public.shares FROM authenticated, anon;

COMMIT;
