-- ============================================================================
-- Falcon Supabase Migration — 010: Share Download Grants & Storage Hardening (v2.0)
-- Target: Supabase PostgreSQL (Executed via Supabase SQL Editor by Administrator)
-- Target Project: falcon-production (pcvarwvjtiwxrjeupxgn)
-- Purpose: Implements ephemeral download grant lifecycle for secure shared-file
--          downloads AND atomically hardens storage.objects SELECT policies.
--
-- Specification Sources:
--   Pass 23: Definitive Implementation Specification (Section 2 & 3)
--   Pass 32: Final Download Verification Contract (Section 2)
--   Phase 5A.4: Final Download Grant Correction Specification
--
-- Dependencies:
--   002_stage1_schema_and_policies.sql  — public.user_entitlements
--   005_cross_device_sharing.sql        — public.shares, public.backup_ownership
--   008_cross_device_folder_sharing.sql — public.share_folder_items, target_type
--
-- Safety Guarantees:
--   1. Transactional: Wrapped in BEGIN ... COMMIT.
--   2. Non-Destructive DDL: CREATE TABLE IF NOT EXISTS; zero DROP TABLE CASCADE.
--   3. Precondition Verification: Validates all dependent tables, columns,
--      constraints, and indexes. Validates existing share_download_grants if
--      already present; fails safely on incompatible schema without data loss.
--   4. Atomic Policy Replacement: Replaces falcon_authenticated_storage_read
--      with falcon_storage_select_hardened in the same transaction.
--   5. Owner Access Preservation: Preserves all 4 Migration 008 owner checks
--      with OR; owner access is completely independent of download grants.
--   6. Grant-Enforced Recipient Access: Eliminates direct-share storage reads;
--      all recipient downloads strictly require has_valid_download_grant().
--   7. Concurrency Serialization: Transaction-scoped advisory lock serializes
--      parallel requests for the same (user, remote_path).
--   8. SECURITY DEFINER functions with SET search_path = '' throughout.
--   9. All function privileges explicitly restricted from PUBLIC and anon.
-- ============================================================================

BEGIN;

-- ============================================================================
-- 1. PRECONDITION & EXHAUSTIVE SCHEMA VERIFICATION
-- Halts migration safely if required tables, columns, constraints, or
-- indexes are missing or incompatible. Validates existing schema without
-- deleting, truncating, or silently altering existing records.
-- ============================================================================

DO $$
DECLARE
    v_col_type TEXT;
    v_is_nullable TEXT;
    v_is_identity TEXT;
    v_identity_gen TEXT;
    v_count INT;
BEGIN
    -- ----------------------------------------------------------------
    -- A. Verify public.shares prerequisites (from 002/005)
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'public' AND table_name = 'shares'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table public.shares does not exist. Apply Migrations 002 and 005 first.';
    END IF;

    -- id: bigint NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'id';
    IF v_col_type IS NULL OR v_col_type <> 'bigint' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column id in public.shares is missing or incompatible (type=%, nullable=%, expected bigint NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- status: text NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'status';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column status in public.shares is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- visibility: text NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'visibility';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column visibility in public.shares is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- owner_supabase_id: uuid NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'owner_supabase_id';
    IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column owner_supabase_id in public.shares is missing or incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- permissions: text (nullable)
    SELECT data_type INTO v_col_type
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'permissions';
    IF v_col_type IS NULL THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column permissions in public.shares does not exist.';
    END IF;

    -- share_token: text (nullable)
    SELECT data_type INTO v_col_type
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'share_token';
    IF v_col_type IS NULL THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column share_token in public.shares does not exist.';
    END IF;

    -- recipient_supabase_id: uuid (nullable)
    SELECT data_type INTO v_col_type
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'recipient_supabase_id';
    IF v_col_type IS NULL THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column recipient_supabase_id in public.shares does not exist.';
    END IF;

    -- backup_remote_path: text (nullable)
    SELECT data_type INTO v_col_type
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'backup_remote_path';
    IF v_col_type IS NULL THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column backup_remote_path in public.shares does not exist.';
    END IF;

    -- expires_at: timestamp with time zone (nullable)
    SELECT data_type INTO v_col_type
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'expires_at';
    IF v_col_type IS NULL THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column expires_at in public.shares does not exist.';
    END IF;

    -- target_type: text NOT NULL (from 008)
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'target_type';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column target_type in public.shares is missing or incompatible (type=%, nullable=%, expected text NOT NULL). Apply Migration 008 first.', v_col_type, v_is_nullable;
    END IF;

    -- ----------------------------------------------------------------
    -- B. Verify public.share_folder_items prerequisites (from 008)
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'public' AND table_name = 'share_folder_items'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table public.share_folder_items does not exist. Apply Migration 008 first.';
    END IF;

    -- share_id: bigint NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'share_folder_items' AND column_name = 'share_id';
    IF v_col_type IS NULL OR v_col_type <> 'bigint' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column share_id in public.share_folder_items is missing or incompatible (type=%, nullable=%, expected bigint NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- relative_path: text NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'share_folder_items' AND column_name = 'relative_path';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column relative_path in public.share_folder_items is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- backup_remote_path: text NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'share_folder_items' AND column_name = 'backup_remote_path';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column backup_remote_path in public.share_folder_items is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- ----------------------------------------------------------------
    -- C. Verify public.backup_ownership prerequisites (from 005)
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'public' AND table_name = 'backup_ownership'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table public.backup_ownership does not exist. Apply Migration 005 first.';
    END IF;

    -- owner_id: uuid NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'backup_ownership' AND column_name = 'owner_id';
    IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column owner_id in public.backup_ownership is missing or incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- remote_path: text NOT NULL UNIQUE
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'backup_ownership' AND column_name = 'remote_path';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column remote_path in public.backup_ownership is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_constraint con
    JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
    JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
    WHERE nsp.nspname = 'public'
      AND rel.relname = 'backup_ownership'
      AND con.contype IN ('u', 'p')
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
      ) = ARRAY['remote_path'];
    IF v_count = 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: UNIQUE constraint on public.backup_ownership(remote_path) is missing or composite (single-column constraint required).';
    END IF;

    -- ----------------------------------------------------------------
    -- D. Verify public.user_entitlements prerequisites (from 002)
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'public' AND table_name = 'user_entitlements'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table public.user_entitlements does not exist. Apply Migration 002 first.';
    END IF;

    -- supabase_user_id: uuid NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'supabase_user_id';
    IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column supabase_user_id in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- is_premium: boolean NOT NULL
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'is_premium';
    IF v_col_type IS NULL OR v_col_type <> 'boolean' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column is_premium in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected boolean NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- ----------------------------------------------------------------
    -- E. Verify storage.objects table exists (Supabase built-in)
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'storage' AND table_name = 'objects'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table storage.objects does not exist. Storage must be enabled in Supabase.';
    END IF;

    -- ----------------------------------------------------------------
    -- F. Verify auth.users table exists (Supabase built-in)
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'auth' AND table_name = 'users'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table auth.users does not exist. Auth must be enabled in Supabase.';
    END IF;

    -- ----------------------------------------------------------------
    -- G. Safe Validation of Existing public.share_download_grants if present
    -- ----------------------------------------------------------------
    IF EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = 'public' AND table_name = 'share_download_grants'
    ) THEN
        -- 1. id: bigint NOT NULL GENERATED ALWAYS AS IDENTITY
        SELECT data_type, is_nullable, is_identity, identity_generation
        INTO v_col_type, v_is_nullable, v_is_identity, v_identity_gen
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'id';
        IF v_col_type IS NULL OR v_col_type <> 'bigint' OR v_is_nullable <> 'NO'
           OR v_is_identity <> 'YES' OR v_identity_gen <> 'ALWAYS' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column id in existing public.share_download_grants is incompatible (type=%, nullable=%, identity=%, gen=%, expected bigint NOT NULL GENERATED ALWAYS AS IDENTITY).', v_col_type, v_is_nullable, v_is_identity, v_identity_gen;
        END IF;

        -- 2. user_id: uuid NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'user_id';
        IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column user_id in existing public.share_download_grants is incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 3. share_id: bigint NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'share_id';
        IF v_col_type IS NULL OR v_col_type <> 'bigint' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column share_id in existing public.share_download_grants is incompatible (type=%, nullable=%, expected bigint NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 4. remote_path: text NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'remote_path';
        IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column remote_path in existing public.share_download_grants is incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 5. grant_token: uuid NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'grant_token';
        IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column grant_token in existing public.share_download_grants is incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 6. granted_at: timestamptz NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'granted_at';
        IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column granted_at in existing public.share_download_grants is incompatible (type=%, nullable=%, expected timestamptz NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 7. expires_at: timestamptz NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'expires_at';
        IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column expires_at in existing public.share_download_grants is incompatible (type=%, nullable=%, expected timestamptz NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 8. is_used: boolean NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'is_used';
        IF v_col_type IS NULL OR v_col_type <> 'boolean' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column is_used in existing public.share_download_grants is incompatible (type=%, nullable=%, expected boolean NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 9. used_at: timestamptz (nullable)
        SELECT data_type INTO v_col_type
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'share_download_grants' AND column_name = 'used_at';
        IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column used_at in existing public.share_download_grants is incompatible (type=%, expected timestamptz).', v_col_type;
        END IF;

        -- 10. PRIMARY KEY constraint on id: contype = 'p', strictly on column ARRAY['id']
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'share_download_grants'
          AND con.contype = 'p'
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['id'];
        IF v_count <> 1 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: PRIMARY KEY constraint on public.share_download_grants(id) is missing, composite, or incompatible (found % matching constraints).', v_count;
        END IF;

        -- 11. FOREIGN KEY 1: user_id REFERENCES auth.users(id) ON DELETE CASCADE
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        JOIN pg_catalog.pg_class frel ON frel.oid = con.confrelid
        JOIN pg_catalog.pg_namespace fnsp ON fnsp.oid = frel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'share_download_grants'
          AND con.contype = 'f'
          AND fnsp.nspname = 'auth'
          AND frel.relname = 'users'
          AND con.confdeltype = 'c'
          AND con.convalidated = TRUE
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['user_id']
          AND (
              SELECT array_agg(fatt.attname::text ORDER BY fk.n)
              FROM unnest(con.confkey) WITH ORDINALITY AS fk(attnum, n)
              JOIN pg_catalog.pg_attribute fatt ON fatt.attrelid = con.confrelid AND fatt.attnum = fk.attnum
          ) = ARRAY['id'];
        IF v_count <> 1 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: FOREIGN KEY constraint user_id REFERENCES auth.users(id) ON DELETE CASCADE is missing, unvalidated, or incompatible in public.share_download_grants (found %).', v_count;
        END IF;

        -- 12. FOREIGN KEY 2: share_id REFERENCES public.shares(id) ON DELETE CASCADE
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        JOIN pg_catalog.pg_class frel ON frel.oid = con.confrelid
        JOIN pg_catalog.pg_namespace fnsp ON fnsp.oid = frel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'share_download_grants'
          AND con.contype = 'f'
          AND fnsp.nspname = 'public'
          AND frel.relname = 'shares'
          AND con.confdeltype = 'c'
          AND con.convalidated = TRUE
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['share_id']
          AND (
              SELECT array_agg(fatt.attname::text ORDER BY fk.n)
              FROM unnest(con.confkey) WITH ORDINALITY AS fk(attnum, n)
              JOIN pg_catalog.pg_attribute fatt ON fatt.attrelid = con.confrelid AND fatt.attnum = fk.attnum
          ) = ARRAY['id'];
        IF v_count <> 1 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: FOREIGN KEY constraint share_id REFERENCES public.shares(id) ON DELETE CASCADE is missing, unvalidated, or incompatible in public.share_download_grants (found %).', v_count;
        END IF;
    END IF;

    RAISE NOTICE 'MIGRATION 010: All precondition checks PASSED.';
END;
$$;


-- ============================================================================
-- 2. CREATE TABLE public.share_download_grants (NON-DESTRUCTIVE)
-- Ephemeral download authorization tokens with 120-second TTL.
-- Each grant authorizes exactly one download of one remote path by one user.
-- Uses CREATE TABLE IF NOT EXISTS; NEVER drops existing data.
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.share_download_grants (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    share_id    BIGINT NOT NULL REFERENCES public.shares(id) ON DELETE CASCADE,
    remote_path TEXT NOT NULL,
    grant_token UUID NOT NULL DEFAULT gen_random_uuid(),
    granted_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL,
    is_used     BOOLEAN NOT NULL DEFAULT FALSE,
    used_at     TIMESTAMPTZ
);

COMMENT ON TABLE public.share_download_grants IS
    'Ephemeral 120-second download authorization grants. Each grant authorizes '
    'storage downloads for one authenticated user during the lease window. Grants '
    'are issued by request_share_download() and consumed by finalize_download_grant().';


-- ============================================================================
-- 3. INDEXES (NON-DESTRUCTIVE)
-- ============================================================================

-- Unique index on grant_token for fast single-token lookups
CREATE UNIQUE INDEX IF NOT EXISTS idx_sdg_grant_token
    ON public.share_download_grants(grant_token);

-- Partial unique index: at most one active (unused) grant per (user, path) at a time.
-- Serializes grant issuance and prevents concurrent unconsumed grants per user+path.
CREATE UNIQUE INDEX IF NOT EXISTS idx_sdg_active_user_path
    ON public.share_download_grants(user_id, remote_path)
    WHERE is_used = FALSE;

-- Index on expires_at for efficient cleanup queries
CREATE INDEX IF NOT EXISTS idx_sdg_expires
    ON public.share_download_grants(expires_at)
    WHERE is_used = FALSE;

-- Index on share_id for CASCADE deletion performance
CREATE INDEX IF NOT EXISTS idx_sdg_share_id
    ON public.share_download_grants(share_id);


-- ============================================================================
-- 4. ROW LEVEL SECURITY & TABLE PRIVILEGES
-- Direct table access is restricted to prevent unauthorized grant manipulation.
-- All DML is performed exclusively through SECURITY DEFINER functions.
-- ============================================================================

ALTER TABLE public.share_download_grants ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON public.share_download_grants FROM PUBLIC, anon, authenticated;
GRANT ALL ON public.share_download_grants TO postgres, service_role;

-- Grant sequence usage for the IDENTITY column
DO $$
DECLARE
    v_seq TEXT;
BEGIN
    v_seq := pg_get_serial_sequence('public.share_download_grants', 'id');
    IF v_seq IS NOT NULL THEN
        EXECUTE format('REVOKE ALL ON SEQUENCE %s FROM PUBLIC, anon, authenticated', v_seq);
        EXECUTE format('GRANT USAGE ON SEQUENCE %s TO postgres, service_role', v_seq);
    END IF;
END;
$$;


-- ============================================================================
-- 5. FUNCTION: public.has_valid_download_grant(p_remote_path text)
--
-- Called by storage RLS policies to authorize recipient downloads.
-- Returns TRUE if the caller has an active, unexpired, unused grant for
-- the specified remote path, AND the underlying share is still valid.
--
-- Dynamic validation covers:
--   1. Grant unexpired (expires_at > now()) and unconsumed (NOT is_used)
--   2. Share active (status = 'ACTIVE') and unexpired (expires_at > now())
--   3. Identity binding (owner, designated private recipient, or public token)
--   4. Permission binding (owner intrinsic or DOWNLOAD / READ,DOWNLOAD)
--   5. Entitlement binding (owner, private recipient, or public Premium)
--   6. Path integrity (FILE backup_remote_path or FOLDER share_folder_items)
--
-- Specification: Pass 23, Section 3.1 & Phase 5A.4
-- ============================================================================

CREATE OR REPLACE FUNCTION public.has_valid_download_grant(p_remote_path text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_caller uuid := auth.uid();
BEGIN
    IF v_caller IS NULL OR p_remote_path IS NULL OR p_remote_path = '' THEN
        RETURN FALSE;
    END IF;

    RETURN EXISTS (
        SELECT 1
        FROM public.share_download_grants g
        JOIN public.shares s ON s.id = g.share_id
        WHERE g.remote_path = p_remote_path
          AND g.user_id = v_caller
          AND g.expires_at > pg_catalog.now()
          AND NOT g.is_used
          -- Dynamic share validation: share must still be ACTIVE and unexpired
          AND s.status = 'ACTIVE'
          AND (s.expires_at IS NULL OR s.expires_at > pg_catalog.now())
          -- Identity binding: Owner, designated private recipient, or public token share
          AND (
              s.owner_supabase_id = v_caller
              OR (s.visibility = 'PRIVATE' AND s.recipient_supabase_id = v_caller)
              OR (s.visibility = 'PUBLIC' AND s.share_token IS NOT NULL AND pg_catalog.btrim(s.share_token) <> '')
          )
          -- Permission binding: Owner has intrinsic access; recipients need DOWNLOAD
          AND (
              s.owner_supabase_id = v_caller
              OR s.permissions IN ('DOWNLOAD', 'READ,DOWNLOAD')
          )
          -- Entitlement binding: Owner and private recipients (Free or Premium) allowed;
          -- public shares strictly require an active Premium entitlement
          AND (
              s.owner_supabase_id = v_caller
              OR s.visibility = 'PRIVATE'
              OR EXISTS (
                  SELECT 1 FROM public.user_entitlements ue
                  WHERE ue.supabase_user_id = v_caller
                    AND ue.is_premium = TRUE
              )
          )
          -- Target path integrity verification
          AND (
              (COALESCE(s.target_type, 'FILE') = 'FILE' AND s.backup_remote_path = p_remote_path)
              OR (
                  s.target_type = 'FOLDER'
                  AND EXISTS (
                      SELECT 1 FROM public.share_folder_items sfi
                      WHERE sfi.share_id = s.id
                        AND sfi.backup_remote_path = p_remote_path
                  )
              )
          )
    );
END;
$$;

ALTER FUNCTION public.has_valid_download_grant(text) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.has_valid_download_grant(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.has_valid_download_grant(text) TO authenticated, service_role;


-- ============================================================================
-- 6. FUNCTION: public.request_share_download(
--        p_share_token text, p_share_id bigint, p_relative_path text)
--
-- Issues an ephemeral 120-second download grant after validating:
--   - Caller authentication
--   - Share resolution (token->PUBLIC, id->PRIVATE)
--   - Share status and expiry
--   - Download permission (DOWNLOAD or READ,DOWNLOAD)
--   - Premium entitlement gating (PUBLIC shares only)
--   - Path resolution (FILE vs FOLDER item)
--   - Storage object physical existence and owner provenance
--   - Authoritative backup_ownership registry reconciliation
--
-- Concurrency Control:
--   Acquires a transaction-scoped exclusive advisory lock on the deterministic
--   key (v_caller || ':' || v_target_remote) to serialize parallel requests.
--   Invalidates stale active grants before inserting a fresh 120-second grant.
--   Defensively catches unexpected unique violations as a secondary safety net.
--
-- Returns JSONB: {success, grant_id, grant_token, remote_path, expires_in, expires_in_seconds}
--
-- Specification: Pass 23, Section 3.2 & Phase 5A.4
-- ============================================================================

CREATE OR REPLACE FUNCTION public.request_share_download(
    p_share_token text DEFAULT NULL,
    p_share_id bigint DEFAULT NULL,
    p_relative_path text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_caller uuid := auth.uid();
    v_share record;
    v_target_remote text;
    v_is_premium boolean := FALSE;
    v_clean_token text;
    v_clean_rel text;
    v_grant_id bigint;
    v_grant_token uuid;
    v_registry_owner uuid;
    v_violated_constraint text;
BEGIN
    -- Authentication check
    IF v_caller IS NULL THEN
        RAISE EXCEPTION 'Authentication required: User must be signed in to request a download grant.';
    END IF;

    v_clean_token := pg_catalog.btrim(p_share_token);
    v_clean_rel := pg_catalog.btrim(p_relative_path);

    -- ----------------------------------------------------------------
    -- 1. Share Resolution & Direct Token / Recipient Matching
    -- ----------------------------------------------------------------
    IF v_clean_token IS NOT NULL AND v_clean_token <> '' THEN
        -- Public share: resolve by token
        SELECT * INTO v_share
        FROM public.shares
        WHERE share_token = v_clean_token
          AND visibility = 'PUBLIC'
          AND status = 'ACTIVE'
          AND (expires_at IS NULL OR expires_at > pg_catalog.now());
    ELSIF p_share_id IS NOT NULL THEN
        -- Private share: resolve by ID with caller authorization
        SELECT * INTO v_share
        FROM public.shares
        WHERE id = p_share_id
          AND visibility = 'PRIVATE'
          AND status = 'ACTIVE'
          AND (expires_at IS NULL OR expires_at > pg_catalog.now())
          AND (recipient_supabase_id = v_caller OR owner_supabase_id = v_caller);
    ELSE
        RAISE EXCEPTION 'Invalid parameters: Must provide either share_token for public shares or share_id for private shares.';
    END IF;

    IF v_share.id IS NULL THEN
        RAISE EXCEPTION 'Access denied: Share is either invalid, revoked, expired, or unauthorized.';
    END IF;

    -- ----------------------------------------------------------------
    -- 2. Authorization & Entitlement Gating
    -- ----------------------------------------------------------------
    IF v_caller <> v_share.owner_supabase_id THEN
        -- Recipient download permission validation
        IF v_share.permissions IS NULL OR v_share.permissions NOT IN ('DOWNLOAD', 'READ,DOWNLOAD') THEN
            RAISE EXCEPTION 'PERMISSION_DENIED: Share does not permit file downloads (permissions: %).', COALESCE(v_share.permissions, 'NONE');
        END IF;

        -- Premium gating: STRICTLY FOR PUBLIC SHARES
        -- Private shares permit Free recipients with explicit DOWNLOAD permission
        IF v_share.visibility = 'PUBLIC' THEN
            SELECT is_premium INTO v_is_premium
            FROM public.user_entitlements
            WHERE supabase_user_id = v_caller;

            IF v_is_premium IS NOT TRUE THEN
                RAISE EXCEPTION 'PREMIUM_REQUIRED: Downloading publicly shared backups requires an active Falcon Premium Lifetime plan.';
            END IF;
        END IF;
    END IF;

    -- ----------------------------------------------------------------
    -- 3. Path Resolution (FILE vs FOLDER item)
    -- ----------------------------------------------------------------
    IF COALESCE(v_share.target_type, 'FILE') = 'FILE' THEN
        v_target_remote := v_share.backup_remote_path;
    ELSIF v_share.target_type = 'FOLDER' THEN
        IF v_clean_rel IS NULL OR v_clean_rel = '' THEN
            RAISE EXCEPTION 'Invalid request: relative_path is required for folder share item downloads.';
        END IF;

        SELECT backup_remote_path INTO v_target_remote
        FROM public.share_folder_items
        WHERE share_id = v_share.id
          AND relative_path = v_clean_rel;

        IF v_target_remote IS NULL THEN
            RAISE EXCEPTION 'Target item "%" not found in folder share.', v_clean_rel;
        END IF;
    END IF;

    -- ----------------------------------------------------------------
    -- 4. Storage Verification: Object physical existence & owner provenance
    -- ----------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM storage.objects o
        WHERE o.bucket_id = 'falcon-backups'
          AND o.name = v_target_remote
          AND (
              (pg_catalog.string_to_array(o.name, '/'))[1] = v_share.owner_supabase_id::text
              OR (o.owner = v_share.owner_supabase_id OR o.owner_id = v_share.owner_supabase_id::text)
              OR EXISTS (
                  SELECT 1 FROM public.backup_ownership bo
                  WHERE bo.remote_path = v_target_remote
                    AND bo.owner_id = v_share.owner_supabase_id
              )
          )
    ) THEN
        RAISE EXCEPTION 'Storage verification failure: Target object "%" does not exist or owner mismatch in storage.', v_target_remote;
    END IF;

    -- ----------------------------------------------------------------
    -- 5. Authoritative Registry Reconciliation & Concurrency Race Barrier
    -- ----------------------------------------------------------------
    INSERT INTO public.backup_ownership (owner_id, remote_path)
    VALUES (v_share.owner_supabase_id, v_target_remote)
    ON CONFLICT (remote_path) DO NOTHING;

    SELECT owner_id INTO v_registry_owner
    FROM public.backup_ownership
    WHERE remote_path = v_target_remote
    FOR SHARE;

    IF v_registry_owner IS NULL THEN
        RAISE EXCEPTION 'Ownership registration failure: Record for "%" missing from backup_ownership.', v_target_remote;
    END IF;

    IF v_registry_owner <> v_share.owner_supabase_id THEN
        RAISE EXCEPTION 'Ownership collision detected: Path "%" is registered to user %, not share owner %.',
            v_target_remote, v_registry_owner, v_share.owner_supabase_id;
    END IF;

    -- ----------------------------------------------------------------
    -- 6. CONCURRENCY LOCK: Transaction-Scoped Advisory Lock
    -- Serializes parallel grant requests for (user, remote_path).
    -- Deterministic lock key prevents duplicate key violations on
    -- idx_sdg_active_user_path. Released automatically at transaction end.
    -- ----------------------------------------------------------------
    PERFORM pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtext(v_caller::text || ':' || v_target_remote)
    );

    -- ----------------------------------------------------------------
    -- 7. Invalidate any existing active (unused) grant for this user+path
    -- ----------------------------------------------------------------
    UPDATE public.share_download_grants
    SET is_used = TRUE, used_at = pg_catalog.now()
    WHERE user_id = v_caller
      AND remote_path = v_target_remote
      AND is_used = FALSE;

    -- ----------------------------------------------------------------
    -- 8. Issue Ephemeral 120-Second Download Grant
    -- Wrapped in defensive block to safely catch any rare hash collisions.
    -- ----------------------------------------------------------------
    BEGIN
        INSERT INTO public.share_download_grants (
            user_id, share_id, remote_path, granted_at, expires_at
        ) VALUES (
            v_caller, v_share.id, v_target_remote, pg_catalog.now(), pg_catalog.now() + interval '120 seconds'
        ) RETURNING id, grant_token INTO v_grant_id, v_grant_token;
    EXCEPTION
        WHEN unique_violation THEN
            GET STACKED DIAGNOSTICS v_violated_constraint = CONSTRAINT_NAME;
            IF v_violated_constraint = 'idx_sdg_active_user_path' THEN
                -- Expected active-grant race collision: invalidate conflicting active grant and retry once
                UPDATE public.share_download_grants
                SET is_used = TRUE, used_at = pg_catalog.now()
                WHERE user_id = v_caller
                  AND remote_path = v_target_remote
                  AND is_used = FALSE;

                INSERT INTO public.share_download_grants (
                    user_id, share_id, remote_path, granted_at, expires_at
                ) VALUES (
                    v_caller, v_share.id, v_target_remote, pg_catalog.now(), pg_catalog.now() + interval '120 seconds'
                ) RETURNING id, grant_token INTO v_grant_id, v_grant_token;
            ELSE
                -- Re-raise unexpected unique constraint failures immediately without mutation
                RAISE;
            END IF;
    END;

    RETURN jsonb_build_object(
        'success', TRUE,
        'grant_id', v_grant_id,
        'grant_token', v_grant_token,
        'remote_path', v_target_remote,
        'expires_in', 120,
        'expires_in_seconds', 120
    );
END;
$$;

ALTER FUNCTION public.request_share_download(text, bigint, text) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.request_share_download(text, bigint, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.request_share_download(text, bigint, text) TO authenticated, service_role;


-- ============================================================================
-- 7. FUNCTION: public.finalize_download_grant(p_grant_token text)
--
-- Called by the Java client after a successful download to mark the grant
-- as consumed (is_used = TRUE), freeing the partial unique index slot.
--
-- Status codes (from Pass 32, Section 2.2):
--   FINALIZED         — success=true;  grant was valid and unexpired; consumed.
--   GRANT_EXPIRED     — success=true;  grant was unused but expired during
--                        transfer; consumed anyway (authorization was valid).
--   ALREADY_USED      — success=true;  idempotent replay (no-op).
--   GRANT_NOT_FOUND   — success=false; token doesn't exist or belongs to
--                        a different user (ownership enforced).
--   GRANT_TOKEN_REQUIRED — success=false; p_grant_token was NULL or empty.
--   UNAUTHENTICATED   — success=false; auth.uid() was NULL.
--
-- Specification: Pass 32, Section 2.2
-- ============================================================================

CREATE OR REPLACE FUNCTION public.finalize_download_grant(p_grant_token text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_caller uuid := auth.uid();
    v_grant record;
    v_clean_token text;
BEGIN
    -- Parameter validation
    v_clean_token := pg_catalog.btrim(p_grant_token);
    IF v_clean_token IS NULL OR v_clean_token = '' THEN
        RETURN jsonb_build_object(
            'success', FALSE,
            'status', 'GRANT_TOKEN_REQUIRED',
            'message', 'Grant token parameter is required.'
        );
    END IF;

    -- Authentication check (defense-in-depth; PostgREST rejects earlier)
    IF v_caller IS NULL THEN
        RETURN jsonb_build_object(
            'success', FALSE,
            'status', 'UNAUTHENTICATED',
            'message', 'Authentication required: caller session is missing.'
        );
    END IF;

    -- Fetch and lock the grant row (ownership enforced by user_id = v_caller)
    -- Handles invalid UUID formatting defensively
    BEGIN
        SELECT * INTO v_grant
        FROM public.share_download_grants
        WHERE grant_token = v_clean_token::uuid
          AND user_id = v_caller
        FOR UPDATE;
    EXCEPTION
        WHEN invalid_text_representation THEN
            RETURN jsonb_build_object(
                'success', FALSE,
                'status', 'GRANT_NOT_FOUND',
                'message', 'Download grant not found or invalid token format.'
            );
    END;

    IF v_grant.id IS NULL THEN
        RETURN jsonb_build_object(
            'success', FALSE,
            'status', 'GRANT_NOT_FOUND',
            'message', 'Download grant not found or access denied.'
        );
    END IF;

    -- Idempotent: already consumed
    IF v_grant.is_used THEN
        RETURN jsonb_build_object(
            'success', TRUE,
            'status', 'ALREADY_USED',
            'message', 'Grant was already finalized.'
        );
    END IF;

    -- Grant is unused — consume it
    UPDATE public.share_download_grants
    SET is_used = TRUE, used_at = pg_catalog.now()
    WHERE id = v_grant.id;

    -- Check if the grant expired during the transfer
    IF v_grant.expires_at <= pg_catalog.clock_timestamp() THEN
        RETURN jsonb_build_object(
            'success', TRUE,
            'status', 'GRANT_EXPIRED',
            'message', 'Grant expired during transfer but authorization was valid. Download is accepted.'
        );
    END IF;

    -- Normal finalization: grant is valid and unexpired
    RETURN jsonb_build_object(
        'success', TRUE,
        'status', 'FINALIZED',
        'message', 'Download grant successfully finalized.'
    );
END;
$$;

ALTER FUNCTION public.finalize_download_grant(text) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.finalize_download_grant(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.finalize_download_grant(text) TO authenticated, service_role;


-- ============================================================================
-- 8. STORAGE POLICY HARDENING: falcon_storage_select_hardened
--
-- Atomically drops legacy bypass policies on storage.objects and replaces
-- them with the permanent grant-enforced SELECT policy.
--
-- Security Guarantees:
--   1. Drops falcon_authenticated_storage_read to eliminate permissive OR bypass.
--   2. Preserves all 4 owner checks with OR: folder prefix, backup_ownership,
--      objects.owner, objects.owner_id. Decoupled from shares and grants.
--   3. Recipient downloads (private and public) strictly require
--      public.has_valid_download_grant(objects.name).
--   4. Scope restricted to authenticated users and bucket 'falcon-backups'.
--
-- Specification: Pass 23, Section 2.2 & Phase 5A.4
-- ============================================================================

DROP POLICY IF EXISTS "falcon_authenticated_storage_read" ON storage.objects;
DROP POLICY IF EXISTS "falcon_storage_select_hardened" ON storage.objects;

CREATE POLICY "falcon_storage_select_hardened" ON storage.objects
FOR SELECT TO authenticated
USING (
    bucket_id = 'falcon-backups'
    AND (
        -- --------------------------------------------------------------------
        -- BRANCH 1: Legitimate Owner Direct Access (All Four Migration 008 Mechanisms)
        -- Personal unshared backups accessible via folder containment, registry,
        -- or storage metadata. Combined with OR to prevent Owner Lockout.
        -- --------------------------------------------------------------------
        (
            (storage.foldername(name))[1] = (auth.uid())::text
            OR EXISTS (
                SELECT 1 FROM public.backup_ownership bo
                WHERE bo.remote_path = objects.name
                  AND bo.owner_id = auth.uid()
            )
            OR objects.owner = auth.uid()
            OR objects.owner_id = (auth.uid())::text
        )

        -- --------------------------------------------------------------------
        -- BRANCH 2: Strictly Grant-Enforced Recipient Access
        -- Direct share checks completely removed. 100% of recipient downloads
        -- strictly require an active, validated ephemeral grant.
        -- --------------------------------------------------------------------
        OR public.has_valid_download_grant(objects.name)
    )
);


-- ============================================================================
-- 9. POST-CREATION VERIFICATION
-- Validates that all schema objects, functions, and policies exist and
-- adhere to required security specifications.
-- ============================================================================

DO $$
DECLARE
    v_col_count INT;
    v_idx_count INT;
    v_func_count INT;
    v_policy_count INT;
    v_count INT;
BEGIN
    -- Verify table exists with expected column count
    SELECT count(*) INTO v_col_count
    FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'share_download_grants';
    IF v_col_count <> 9 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: public.share_download_grants has % columns, expected 9.', v_col_count;
    END IF;

    -- Verify RLS is enabled on share_download_grants
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_class c
        JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = 'share_download_grants' AND c.relrowsecurity = TRUE
    ) THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: RLS is not enabled on public.share_download_grants.';
    END IF;

    -- Verify indexes: total count and exact definitions of all five required indexes
    SELECT count(*) INTO v_idx_count
    FROM pg_catalog.pg_indexes
    WHERE schemaname = 'public' AND tablename = 'share_download_grants';
    IF v_idx_count < 5 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: public.share_download_grants has % indexes, expected at least 5.', v_idx_count;
    END IF;

    -- Index 1: share_download_grants_pkey (Unique btree on (id), non-partial, valid and ready)
    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_index i
    JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
    JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
    JOIN pg_catalog.pg_namespace n ON n.oid = tc.relnamespace
    JOIN pg_catalog.pg_am am ON am.oid = c.relam
    WHERE n.nspname = 'public'
      AND tc.relname = 'share_download_grants'
      AND c.relname = 'share_download_grants_pkey'
      AND am.amname = 'btree'
      AND i.indisunique = TRUE
      AND i.indisvalid = TRUE
      AND i.indisready = TRUE
      AND i.indnkeyatts = 1
      AND i.indpred IS NULL
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = tc.oid AND att.attnum = k.attnum
      ) = ARRAY['id'];
    IF v_count <> 1 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Index share_download_grants_pkey is missing, non-unique, invalid, or incorrectly defined (expected btree on (id), unique, non-partial).';
    END IF;

    -- Index 2: idx_sdg_grant_token (Unique btree on (grant_token), non-partial, valid and ready)
    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_index i
    JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
    JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
    JOIN pg_catalog.pg_namespace n ON n.oid = tc.relnamespace
    JOIN pg_catalog.pg_am am ON am.oid = c.relam
    WHERE n.nspname = 'public'
      AND tc.relname = 'share_download_grants'
      AND c.relname = 'idx_sdg_grant_token'
      AND am.amname = 'btree'
      AND i.indisunique = TRUE
      AND i.indisvalid = TRUE
      AND i.indisready = TRUE
      AND i.indnkeyatts = 1
      AND i.indpred IS NULL
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = tc.oid AND att.attnum = k.attnum
      ) = ARRAY['grant_token'];
    IF v_count <> 1 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Index idx_sdg_grant_token is missing, non-unique, invalid, or incorrectly defined (expected btree on (grant_token), unique, non-partial).';
    END IF;

    -- Index 3: idx_sdg_active_user_path (Unique btree on (user_id, remote_path) WHERE is_used = FALSE, valid and ready)
    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_index i
    JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
    JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
    JOIN pg_catalog.pg_namespace n ON n.oid = tc.relnamespace
    JOIN pg_catalog.pg_am am ON am.oid = c.relam
    WHERE n.nspname = 'public'
      AND tc.relname = 'share_download_grants'
      AND c.relname = 'idx_sdg_active_user_path'
      AND am.amname = 'btree'
      AND i.indisunique = TRUE
      AND i.indisvalid = TRUE
      AND i.indisready = TRUE
      AND i.indnkeyatts = 2
      AND i.indpred IS NOT NULL
      AND (
          pg_catalog.regexp_replace(lower(pg_catalog.pg_get_expr(i.indpred, i.indrelid)), '[\s\(\)]', '', 'g') IN ('is_used=false', 'notis_used')
      )
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = tc.oid AND att.attnum = k.attnum
      ) = ARRAY['user_id', 'remote_path'];
    IF v_count <> 1 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Index idx_sdg_active_user_path is missing, non-unique, invalid, or incorrectly defined (expected unique btree on (user_id, remote_path) WHERE is_used = FALSE).';
    END IF;

    -- Index 4: idx_sdg_expires (Non-unique btree on (expires_at) WHERE is_used = FALSE, valid and ready)
    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_index i
    JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
    JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
    JOIN pg_catalog.pg_namespace n ON n.oid = tc.relnamespace
    JOIN pg_catalog.pg_am am ON am.oid = c.relam
    WHERE n.nspname = 'public'
      AND tc.relname = 'share_download_grants'
      AND c.relname = 'idx_sdg_expires'
      AND am.amname = 'btree'
      AND i.indisunique = FALSE
      AND i.indisvalid = TRUE
      AND i.indisready = TRUE
      AND i.indnkeyatts = 1
      AND i.indpred IS NOT NULL
      AND (
          pg_catalog.regexp_replace(lower(pg_catalog.pg_get_expr(i.indpred, i.indrelid)), '[\s\(\)]', '', 'g') IN ('is_used=false', 'notis_used')
      )
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = tc.oid AND att.attnum = k.attnum
      ) = ARRAY['expires_at'];
    IF v_count <> 1 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Index idx_sdg_expires is missing, invalid, or incorrectly defined (expected non-unique btree on (expires_at) WHERE is_used = FALSE).';
    END IF;

    -- Index 5: idx_sdg_share_id (Non-unique btree on (share_id), non-partial, valid and ready)
    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_index i
    JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
    JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
    JOIN pg_catalog.pg_namespace n ON n.oid = tc.relnamespace
    JOIN pg_catalog.pg_am am ON am.oid = c.relam
    WHERE n.nspname = 'public'
      AND tc.relname = 'share_download_grants'
      AND c.relname = 'idx_sdg_share_id'
      AND am.amname = 'btree'
      AND i.indisunique = FALSE
      AND i.indisvalid = TRUE
      AND i.indisready = TRUE
      AND i.indnkeyatts = 1
      AND i.indpred IS NULL
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = tc.oid AND att.attnum = k.attnum
      ) = ARRAY['share_id'];
    IF v_count <> 1 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Index idx_sdg_share_id is missing, invalid, or incorrectly defined (expected non-unique btree on (share_id), non-partial).';
    END IF;

    -- Verify all 3 functions exist
    SELECT count(*) INTO v_func_count
    FROM pg_catalog.pg_proc p
    JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
    WHERE n.nspname = 'public'
      AND p.proname IN ('has_valid_download_grant', 'request_share_download', 'finalize_download_grant');
    IF v_func_count <> 3 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Expected 3 functions, found %.', v_func_count;
    END IF;

    -- Verify all 3 functions are SECURITY DEFINER
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_proc p
        JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public' AND p.proname = 'has_valid_download_grant' AND p.prosecdef = TRUE
    ) THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: has_valid_download_grant is not SECURITY DEFINER.';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_proc p
        JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public' AND p.proname = 'request_share_download' AND p.prosecdef = TRUE
    ) THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: request_share_download is not SECURITY DEFINER.';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_proc p
        JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public' AND p.proname = 'finalize_download_grant' AND p.prosecdef = TRUE
    ) THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: finalize_download_grant is not SECURITY DEFINER.';
    END IF;

    -- Verify falcon_storage_select_hardened is active on storage.objects
    SELECT count(*) INTO v_policy_count
    FROM pg_catalog.pg_policies
    WHERE schemaname = 'storage'
      AND tablename = 'objects'
      AND policyname = 'falcon_storage_select_hardened';
    IF v_policy_count = 0 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Policy falcon_storage_select_hardened is missing on storage.objects.';
    END IF;

    -- Verify falcon_authenticated_storage_read is completely dropped
    SELECT count(*) INTO v_policy_count
    FROM pg_catalog.pg_policies
    WHERE schemaname = 'storage'
      AND tablename = 'objects'
      AND policyname = 'falcon_authenticated_storage_read';
    IF v_policy_count > 0 THEN
        RAISE EXCEPTION 'POST-CREATION VERIFICATION FAILED: Legacy policy falcon_authenticated_storage_read was NOT dropped.';
    END IF;

    RAISE NOTICE 'MIGRATION 010: All post-creation verification checks PASSED.';
    RAISE NOTICE 'MIGRATION 010: Created/Validated: public.share_download_grants (9 columns, 5 indexes, RLS enabled)';
    RAISE NOTICE 'MIGRATION 010: Created: public.has_valid_download_grant(text) — STABLE SECURITY DEFINER';
    RAISE NOTICE 'MIGRATION 010: Created: public.request_share_download(text, bigint, text) — VOLATILE SECURITY DEFINER (Advisory Lock Enabled)';
    RAISE NOTICE 'MIGRATION 010: Created: public.finalize_download_grant(text) — VOLATILE SECURITY DEFINER';
    RAISE NOTICE 'MIGRATION 010: Installed: falcon_storage_select_hardened on storage.objects (falcon_authenticated_storage_read dropped)';
END;
$$;

COMMIT;
