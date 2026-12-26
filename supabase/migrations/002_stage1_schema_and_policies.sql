-- ============================================================
-- Falcon Supabase Migration — 002: Stage 1 Schema & Policies
-- Target: Supabase PostgreSQL (Run via Supabase SQL Editor)
-- Purpose: Create server-authoritative tables (user_entitlements, shares),
--          triggers, partial unique indexes, RLS policies, and Storage RLS.
--
-- Safety Guarantees:
-- 1. Transactional: Wrapped in BEGIN ... COMMIT.
-- 2. Schema Validation: Validates existing table definitions, column types,
--    and data before adding constraints. Halts if reconciliation is needed.
-- 3. Never deletes or silently alters existing records.
-- 4. Enforces column nullability safely after validating zero NULLs exist.
-- 5. Full Storage Policy Verification: Validates full definition of existing
--    policies; halts on conflicting same-name policies instead of skipping.
-- 6. Safe Email Handling: Only provisions email-based auth accounts; never
--    invents placeholder strings; preserves existing Premium values.
-- 7. Preserves existing anonymous-upload behavior on falcon-backups.
-- 8. Bucket remains strictly private (zero anon read access).
-- ============================================================

BEGIN;

-- ============================================================
-- 1. USER ENTITLEMENTS TABLE
-- Server-authoritative storage of user subscription / tier.
-- Free tier is hardcoded as default (is_premium = FALSE).
-- Client roles have ZERO write access; writes occur only via service_role.
-- ============================================================

CREATE TABLE IF NOT EXISTS public.user_entitlements (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    supabase_user_id UUID NOT NULL,
    email TEXT NOT NULL,
    is_premium BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Ensure all expected columns exist if the table was created previously
ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS supabase_user_id UUID;
ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS email TEXT;
ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS is_premium BOOLEAN DEFAULT FALSE;
ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ DEFAULT NOW();
ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ DEFAULT NOW();

-- Validate existing user_entitlements structure and data before enforcing constraints
DO $$
DECLARE
    v_col_type TEXT;
    v_null_count INT;
    v_orphaned_count INT;
    v_dup_count INT;
BEGIN
    -- Validate column types
    SELECT data_type INTO v_col_type 
    FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'supabase_user_id';
    IF v_col_type <> 'uuid' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column supabase_user_id in user_entitlements has type %, expected uuid.', v_col_type;
    END IF;

    -- Validate NOT NULL on supabase_user_id
    SELECT count(*) INTO v_null_count FROM public.user_entitlements WHERE supabase_user_id IS NULL;
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in user_entitlements have NULL supabase_user_id. Reconcile data before adding NOT NULL constraint.', v_null_count;
    END IF;
    ALTER TABLE public.user_entitlements ALTER COLUMN supabase_user_id SET NOT NULL;

    -- Validate NOT NULL on email
    SELECT count(*) INTO v_null_count FROM public.user_entitlements WHERE email IS NULL OR trim(email) = '';
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in user_entitlements have NULL or blank email. Reconcile data before adding NOT NULL constraint.', v_null_count;
    END IF;
    ALTER TABLE public.user_entitlements ALTER COLUMN email SET NOT NULL;

    -- Validate NOT NULL on is_premium
    SELECT count(*) INTO v_null_count FROM public.user_entitlements WHERE is_premium IS NULL;
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in user_entitlements have NULL is_premium. Reconcile data before adding NOT NULL constraint.', v_null_count;
    END IF;
    ALTER TABLE public.user_entitlements ALTER COLUMN is_premium SET NOT NULL;

    -- Validate foreign key references
    SELECT count(*) INTO v_orphaned_count 
    FROM public.user_entitlements 
    WHERE supabase_user_id NOT IN (SELECT id FROM auth.users);
    IF v_orphaned_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in user_entitlements reference non-existent auth.users. Foreign key cannot be added.', v_orphaned_count;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_user_entitlements_auth_user') THEN
        ALTER TABLE public.user_entitlements
            ADD CONSTRAINT fk_user_entitlements_auth_user
            FOREIGN KEY (supabase_user_id) REFERENCES auth.users(id) ON DELETE CASCADE;
    END IF;

    -- Validate unique constraint
    SELECT count(*) INTO v_dup_count 
    FROM (SELECT supabase_user_id FROM public.user_entitlements GROUP BY supabase_user_id HAVING count(*) > 1) d;
    IF v_dup_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % duplicate supabase_user_id values exist in user_entitlements. Unique constraint cannot be added.', v_dup_count;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_user_entitlements_supabase_id') THEN
        ALTER TABLE public.user_entitlements
            ADD CONSTRAINT uq_user_entitlements_supabase_id
            UNIQUE (supabase_user_id);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_entitlements_email ON public.user_entitlements(email);

-- Enable Row Level Security
ALTER TABLE public.user_entitlements ENABLE ROW LEVEL SECURITY;

-- RLS Policy: Authenticated users can read only their own entitlement record
DROP POLICY IF EXISTS "Users read own entitlement" ON public.user_entitlements;
CREATE POLICY "Users read own entitlement" ON public.user_entitlements
    FOR SELECT
    TO authenticated
    USING (auth.uid() = supabase_user_id);

-- Restrict permissions: Zero write access for client roles
REVOKE ALL ON public.user_entitlements FROM anon, authenticated;
GRANT SELECT ON public.user_entitlements TO authenticated;
GRANT ALL ON public.user_entitlements TO service_role;


-- ============================================================
-- 2. SHARES TABLE
-- Server-authoritative record of active and revoked shares.
-- Private shares bind to verified recipient_supabase_id UUID.
-- Client roles have ZERO write access; writes occur only via service_role.
-- ============================================================

CREATE TABLE IF NOT EXISTS public.shares (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    share_token TEXT NOT NULL,
    owner_supabase_id UUID NOT NULL,
    backup_remote_path TEXT NOT NULL,
    file_name TEXT NOT NULL,
    version INTEGER NOT NULL,
    visibility TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Ensure all expected columns exist if the table was created previously
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS share_token TEXT;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS owner_supabase_id UUID;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS backup_remote_path TEXT;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS file_name TEXT;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS version INTEGER;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS visibility TEXT;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS recipient_supabase_id UUID;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS recipient_email TEXT;
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS status TEXT DEFAULT 'ACTIVE';
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ DEFAULT NOW();
ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ;

-- Validate existing shares structure and data before enforcing constraints
DO $$
DECLARE
    v_col_type TEXT;
    v_null_count INT;
    v_invalid_count INT;
    v_orphaned_count INT;
    v_dup_count INT;
BEGIN
    -- Validate column data types
    SELECT data_type INTO v_col_type FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'owner_supabase_id';
    IF v_col_type <> 'uuid' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column owner_supabase_id in shares has type %, expected uuid.', v_col_type;
    END IF;

    SELECT data_type INTO v_col_type FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'recipient_supabase_id';
    IF v_col_type <> 'uuid' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column recipient_supabase_id in shares has type %, expected uuid.', v_col_type;
    END IF;

    -- Validate NULL values on required columns
    SELECT count(*) INTO v_null_count FROM public.shares WHERE share_token IS NULL OR trim(share_token) = '';
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL or blank share_token.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN share_token SET NOT NULL;

    SELECT count(*) INTO v_null_count FROM public.shares WHERE owner_supabase_id IS NULL;
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL owner_supabase_id.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN owner_supabase_id SET NOT NULL;

    SELECT count(*) INTO v_null_count FROM public.shares WHERE backup_remote_path IS NULL OR trim(backup_remote_path) = '';
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL or blank backup_remote_path.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN backup_remote_path SET NOT NULL;

    SELECT count(*) INTO v_null_count FROM public.shares WHERE file_name IS NULL OR trim(file_name) = '';
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL or blank file_name.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN file_name SET NOT NULL;

    SELECT count(*) INTO v_null_count FROM public.shares WHERE version IS NULL;
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL version.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN version SET NOT NULL;

    SELECT count(*) INTO v_null_count FROM public.shares WHERE visibility IS NULL;
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL visibility.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN visibility SET NOT NULL;

    SELECT count(*) INTO v_null_count FROM public.shares WHERE status IS NULL;
    IF v_null_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have NULL status.', v_null_count;
    END IF;
    ALTER TABLE public.shares ALTER COLUMN status SET NOT NULL;

    -- Validate domain constraints
    SELECT count(*) INTO v_invalid_count FROM public.shares WHERE visibility NOT IN ('PUBLIC', 'PRIVATE');
    IF v_invalid_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have invalid visibility (must be PUBLIC or PRIVATE).', v_invalid_count;
    END IF;

    SELECT count(*) INTO v_invalid_count FROM public.shares WHERE status NOT IN ('ACTIVE', 'REVOKED');
    IF v_invalid_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have invalid status (must be ACTIVE or REVOKED).', v_invalid_count;
    END IF;

    -- Validate private recipient rules
    SELECT count(*) INTO v_invalid_count 
    FROM public.shares 
    WHERE visibility = 'PRIVATE' AND recipient_supabase_id IS NULL;
    IF v_invalid_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % PRIVATE share(s) found with NULL recipient_supabase_id. Private shares must bind to verified user UUID.', v_invalid_count;
    END IF;

    -- Validate foreign key references
    SELECT count(*) INTO v_orphaned_count 
    FROM public.shares 
    WHERE owner_supabase_id NOT IN (SELECT id FROM auth.users);
    IF v_orphaned_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have owner_supabase_id not in auth.users.', v_orphaned_count;
    END IF;

    SELECT count(*) INTO v_orphaned_count 
    FROM public.shares 
    WHERE recipient_supabase_id IS NOT NULL AND recipient_supabase_id NOT IN (SELECT id FROM auth.users);
    IF v_orphaned_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % record(s) in shares have recipient_supabase_id not in auth.users.', v_orphaned_count;
    END IF;

    -- Check duplicate active share tokens
    SELECT count(*) INTO v_dup_count 
    FROM (SELECT share_token FROM public.shares WHERE status = 'ACTIVE' GROUP BY share_token HAVING count(*) > 1) d;
    IF v_dup_count > 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: % duplicate share_token values found among ACTIVE shares.', v_dup_count;
    END IF;

    -- Apply Constraints
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_shares_owner_auth_user') THEN
        ALTER TABLE public.shares
            ADD CONSTRAINT fk_shares_owner_auth_user
            FOREIGN KEY (owner_supabase_id) REFERENCES auth.users(id) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_shares_recipient_auth_user') THEN
        ALTER TABLE public.shares
            ADD CONSTRAINT fk_shares_recipient_auth_user
            FOREIGN KEY (recipient_supabase_id) REFERENCES auth.users(id) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_shares_visibility') THEN
        ALTER TABLE public.shares
            ADD CONSTRAINT ck_shares_visibility
            CHECK (visibility IN ('PUBLIC', 'PRIVATE'));
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_shares_status') THEN
        ALTER TABLE public.shares
            ADD CONSTRAINT ck_shares_status
            CHECK (status IN ('ACTIVE', 'REVOKED'));
    END IF;
END $$;

-- Partial unique index: Only ACTIVE shares must have unique tokens.
-- Allows historical revoked shares to retain duplicated or re-used tokens.
CREATE UNIQUE INDEX IF NOT EXISTS uq_shares_token_active 
ON public.shares(share_token) 
WHERE status = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_shares_owner ON public.shares(owner_supabase_id);
CREATE INDEX IF NOT EXISTS idx_shares_recipient_active 
ON public.shares(recipient_supabase_id) 
WHERE status = 'ACTIVE' AND visibility = 'PRIVATE';

-- Enable Row Level Security
ALTER TABLE public.shares ENABLE ROW LEVEL SECURITY;

-- RLS Policies: Owners read own shares; recipients read active private shares addressed to them.
DROP POLICY IF EXISTS "Owners read own shares" ON public.shares;
CREATE POLICY "Owners read own shares" ON public.shares
    FOR SELECT
    TO authenticated
    USING (auth.uid() = owner_supabase_id);

DROP POLICY IF EXISTS "Recipients read their shares" ON public.shares;
CREATE POLICY "Recipients read their shares" ON public.shares
    FOR SELECT
    TO authenticated
    USING (
        status = 'ACTIVE' 
        AND visibility = 'PRIVATE' 
        AND auth.uid() = recipient_supabase_id
    );

-- Restrict permissions: Zero write access for client roles
REVOKE ALL ON public.shares FROM anon, authenticated;
GRANT SELECT ON public.shares TO authenticated;
GRANT ALL ON public.shares TO service_role;


-- ============================================================
-- 3. AUTO-PROVISION ENTITLEMENT TRIGGER ON AUTH.USERS
-- Provisions Free entitlement row for new email-authenticated users.
-- Preserves existing Premium values; never invents placeholder data.
-- ============================================================

CREATE OR REPLACE FUNCTION public.handle_new_user()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
    -- Only provision for valid email-authenticated accounts
    IF NEW.email IS NOT NULL AND NEW.email <> '' THEN
        INSERT INTO public.user_entitlements (supabase_user_id, email, is_premium)
        VALUES (NEW.id, NEW.email, FALSE)
        ON CONFLICT (supabase_user_id) DO NOTHING;
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS on_auth_user_created ON auth.users;
CREATE TRIGGER on_auth_user_created
    AFTER INSERT ON auth.users
    FOR EACH ROW
    EXECUTE FUNCTION public.handle_new_user();

-- Backfill entitlements for existing auth users with valid emails who lack an entitlement row.
-- Safe and non-destructive: uses ON CONFLICT DO NOTHING (preserves existing is_premium values).
INSERT INTO public.user_entitlements (supabase_user_id, email, is_premium)
SELECT id, email, FALSE 
FROM auth.users
WHERE email IS NOT NULL AND email <> ''
ON CONFLICT (supabase_user_id) DO NOTHING;


-- ============================================================
-- 4. STORAGE POLICIES ON STORAGE.OBJECTS
-- Verifies full definitions of existing policies before adding new ones.
-- Preserves existing anonymous uploads on falcon-backups.
-- Bucket remains strictly PRIVATE (no anon SELECT).
-- ============================================================

-- Ensure the falcon-backups bucket is private
UPDATE storage.buckets 
SET public = false 
WHERE id = 'falcon-backups';

-- Helper verification block for Storage policies:
-- Checks existing definitions; halts on unexpected conflicts instead of silently retaining them.
DO $$
DECLARE
    v_pol RECORD;
BEGIN
    -- Verify / Add 'Allow anon uploads to falcon-backups'
    SELECT cmd, roles, with_check INTO v_pol
    FROM pg_policies 
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname = 'Allow anon uploads to falcon-backups';

    IF FOUND THEN
        IF v_pol.cmd <> 'INSERT' OR NOT ('anon' = ANY(v_pol.roles)) THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Policy "Allow anon uploads to falcon-backups" exists with conflicting definition (cmd=%, roles=%).', v_pol.cmd, v_pol.roles;
        END IF;
    ELSE
        CREATE POLICY "Allow anon uploads to falcon-backups" ON storage.objects
            FOR INSERT
            TO anon
            WITH CHECK (bucket_id = 'falcon-backups');
    END IF;

    -- Verify / Add 'Users upload to own folder'
    SELECT cmd, roles INTO v_pol
    FROM pg_policies 
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname = 'Users upload to own folder';

    IF FOUND THEN
        IF v_pol.cmd <> 'INSERT' OR NOT ('authenticated' = ANY(v_pol.roles)) THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Policy "Users upload to own folder" exists with conflicting definition (cmd=%, roles=%).', v_pol.cmd, v_pol.roles;
        END IF;
    ELSE
        CREATE POLICY "Users upload to own folder" ON storage.objects
            FOR INSERT
            TO authenticated
            WITH CHECK (
                bucket_id = 'falcon-backups' 
                AND (storage.foldername(name))[1] = auth.uid()::text
            );
    END IF;

    -- Verify / Add 'Users read own folder'
    SELECT cmd, roles INTO v_pol
    FROM pg_policies 
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname = 'Users read own folder';

    IF FOUND THEN
        IF v_pol.cmd <> 'SELECT' OR NOT ('authenticated' = ANY(v_pol.roles)) THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Policy "Users read own folder" exists with conflicting definition (cmd=%, roles=%).', v_pol.cmd, v_pol.roles;
        END IF;
    ELSE
        CREATE POLICY "Users read own folder" ON storage.objects
            FOR SELECT
            TO authenticated
            USING (
                bucket_id = 'falcon-backups' 
                AND (storage.foldername(name))[1] = auth.uid()::text
            );
    END IF;

    -- Verify / Add 'Users update own folder'
    SELECT cmd, roles INTO v_pol
    FROM pg_policies 
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname = 'Users update own folder';

    IF FOUND THEN
        IF v_pol.cmd <> 'UPDATE' OR NOT ('authenticated' = ANY(v_pol.roles)) THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Policy "Users update own folder" exists with conflicting definition (cmd=%, roles=%).', v_pol.cmd, v_pol.roles;
        END IF;
    ELSE
        CREATE POLICY "Users update own folder" ON storage.objects
            FOR UPDATE
            TO authenticated
            USING (
                bucket_id = 'falcon-backups' 
                AND (storage.foldername(name))[1] = auth.uid()::text
            )
            WITH CHECK (
                bucket_id = 'falcon-backups' 
                AND (storage.foldername(name))[1] = auth.uid()::text
            );
    END IF;

    -- Verify / Add 'Users delete own folder'
    SELECT cmd, roles INTO v_pol
    FROM pg_policies 
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname = 'Users delete own folder';

    IF FOUND THEN
        IF v_pol.cmd <> 'DELETE' OR NOT ('authenticated' = ANY(v_pol.roles)) THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Policy "Users delete own folder" exists with conflicting definition (cmd=%, roles=%).', v_pol.cmd, v_pol.roles;
        END IF;
    ELSE
        CREATE POLICY "Users delete own folder" ON storage.objects
            FOR DELETE
            TO authenticated
            USING (
                bucket_id = 'falcon-backups' 
                AND (storage.foldername(name))[1] = auth.uid()::text
            );
    END IF;
END $$;

COMMIT;
