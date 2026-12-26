-- ============================================================================
-- Rollback for Migration 008: Exact Restoration of Migration 005 & 007 Baselines
-- Target Sandbox: zchiurrodjewnqmulbkb
-- STATUS: PROPOSED DESIGN ONLY — DO NOT EXECUTE WITHOUT EXPLICIT APPROVAL
-- ============================================================================

BEGIN;

-- ----------------------------------------------------------------------------
-- 1. Restore Migration 007 Storage Read Policy BEFORE dropping child table
-- ----------------------------------------------------------------------------
DROP POLICY IF EXISTS "falcon_authenticated_storage_read" ON storage.objects;

CREATE POLICY "falcon_authenticated_storage_read" ON storage.objects
FOR SELECT TO authenticated
USING (
    bucket_id = 'falcon-backups'
    AND (
        -- 1. Legitimate Owner Access
        (
            EXISTS (
                SELECT 1 FROM public.backup_ownership bo
                WHERE bo.remote_path = objects.name
                  AND bo.owner_id = auth.uid()
            )
            OR
            (storage.foldername(objects.name))[1] = (auth.uid())::text
            OR
            objects.owner = auth.uid()
            OR
            objects.owner_id = (auth.uid())::text
        )
        OR
        -- 2. Valid, Active, Private, Unexpired Recipient Access
        EXISTS (
            SELECT 1 FROM public.shares s
            WHERE s.backup_remote_path = objects.name
              AND s.recipient_supabase_id = auth.uid()
              AND s.status = 'ACTIVE'
              AND s.visibility = 'PRIVATE'
              AND (s.expires_at IS NULL OR s.expires_at > pg_catalog.now())
              AND (
                  EXISTS (
                      SELECT 1 FROM public.backup_ownership bo
                      WHERE bo.remote_path = objects.name
                        AND bo.owner_id = s.owner_supabase_id
                  )
                  OR
                  (storage.foldername(objects.name))[1] = (s.owner_supabase_id)::text
                  OR
                  objects.owner = s.owner_supabase_id
                  OR
                  objects.owner_id = (s.owner_supabase_id)::text
              )
        )
        OR
        -- 3. Valid, Active, Public, Unexpired Share Access
        EXISTS (
            SELECT 1 FROM public.shares s
            WHERE s.backup_remote_path = objects.name
              AND s.status = 'ACTIVE'
              AND s.visibility = 'PUBLIC'
              AND (s.expires_at IS NULL OR s.expires_at > pg_catalog.now())
              AND (
                  EXISTS (
                      SELECT 1 FROM public.backup_ownership bo
                      WHERE bo.remote_path = objects.name
                        AND bo.owner_id = s.owner_supabase_id
                  )
                  OR
                  (storage.foldername(objects.name))[1] = (s.owner_supabase_id)::text
                  OR
                  objects.owner = s.owner_supabase_id
                  OR
                  objects.owner_id = (s.owner_supabase_id)::text
              )
        )
    )
);

-- ----------------------------------------------------------------------------
-- 2. Data-Preserving Archival: Archive folder shares & manifest items BEFORE drops
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.archived_folder_shares (
    id BIGINT PRIMARY KEY,
    owner_supabase_id UUID NOT NULL,
    recipient_supabase_id UUID,
    backup_remote_path TEXT NOT NULL,
    file_name TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1,
    visibility TEXT NOT NULL,
    permissions TEXT NOT NULL,
    share_token TEXT,
    status TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,
    target_type TEXT NOT NULL,
    shared_folder_path TEXT NOT NULL,
    archived_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS public.archived_share_folder_items (
    id BIGINT PRIMARY KEY,
    share_id BIGINT NOT NULL,
    owner_supabase_id UUID NOT NULL,
    relative_path TEXT NOT NULL,
    file_name TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1,
    backup_remote_path TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    archived_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_archived_sfi_share_id ON public.archived_share_folder_items(share_id);
CREATE INDEX IF NOT EXISTS idx_archived_sfi_owner_id ON public.archived_share_folder_items(owner_supabase_id);

-- Enforce security and isolation on archive tables
ALTER TABLE public.archived_folder_shares ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.archived_share_folder_items ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.archived_folder_shares FROM PUBLIC, anon;
REVOKE ALL ON public.archived_share_folder_items FROM PUBLIC, anon;
GRANT SELECT ON public.archived_folder_shares TO authenticated;
GRANT SELECT ON public.archived_share_folder_items TO authenticated;
GRANT ALL ON public.archived_folder_shares TO postgres, service_role;
GRANT ALL ON public.archived_share_folder_items TO postgres, service_role;

DROP POLICY IF EXISTS "Users read own archived folder shares" ON public.archived_folder_shares;
CREATE POLICY "Users read own archived folder shares" ON public.archived_folder_shares
FOR SELECT TO authenticated
USING (auth.uid() = owner_supabase_id OR auth.uid() = recipient_supabase_id);

DROP POLICY IF EXISTS "Users read own archived folder items" ON public.archived_share_folder_items;
CREATE POLICY "Users read own archived folder items" ON public.archived_share_folder_items
FOR SELECT TO authenticated
USING (auth.uid() = owner_supabase_id);

-- Guard against overwriting mismatched historical archive records with conflicting IDs
DO $$
BEGIN
    -- 1. Folder shares: abort if any existing archived row with matching ID differs in ANY field
    IF EXISTS (
        SELECT 1
        FROM public.shares s
        JOIN public.archived_folder_shares a ON a.id = s.id
        WHERE s.target_type = 'FOLDER'
          AND (
              a.owner_supabase_id IS DISTINCT FROM s.owner_supabase_id
              OR a.recipient_supabase_id IS DISTINCT FROM s.recipient_supabase_id
              OR a.backup_remote_path IS DISTINCT FROM s.backup_remote_path
              OR a.file_name IS DISTINCT FROM s.file_name
              OR a.version IS DISTINCT FROM s.version
              OR a.visibility IS DISTINCT FROM s.visibility
              OR a.permissions IS DISTINCT FROM s.permissions
              OR a.share_token IS DISTINCT FROM s.share_token
              OR a.status IS DISTINCT FROM s.status
              OR a.created_at IS DISTINCT FROM s.created_at
              OR a.expires_at IS DISTINCT FROM s.expires_at
              OR a.target_type IS DISTINCT FROM s.target_type
              OR a.shared_folder_path IS DISTINCT FROM s.shared_folder_path
          )
    ) THEN
        RAISE EXCEPTION 'Rollback aborted: Conflict detected with existing archived folder share (id in archive has differing field values from live record)';
    END IF;

    -- 2. Manifest items: abort if any existing archived manifest item with matching ID differs in ANY field
    IF EXISTS (
        SELECT 1
        FROM public.share_folder_items i
        JOIN public.archived_share_folder_items a ON a.id = i.id
        WHERE a.share_id IS DISTINCT FROM i.share_id
           OR a.owner_supabase_id IS DISTINCT FROM i.owner_supabase_id
           OR a.relative_path IS DISTINCT FROM i.relative_path
           OR a.file_name IS DISTINCT FROM i.file_name
           OR a.version IS DISTINCT FROM i.version
           OR a.backup_remote_path IS DISTINCT FROM i.backup_remote_path
           OR a.created_at IS DISTINCT FROM i.created_at
    ) THEN
        RAISE EXCEPTION 'Rollback aborted: Conflict detected with existing archived manifest item (id in archive has differing field values or parent share_id from live record)';
    END IF;
END;
$$;

-- Copy all live folder shares into archive (DO NOTHING on conflict to preserve existing identical archive records)
INSERT INTO public.archived_folder_shares (
    id, owner_supabase_id, recipient_supabase_id, backup_remote_path,
    file_name, version, visibility, permissions, share_token,
    status, created_at, expires_at, target_type, shared_folder_path, archived_at
)
SELECT
    id, owner_supabase_id, recipient_supabase_id, backup_remote_path,
    file_name, version, visibility, permissions, share_token,
    status, created_at, expires_at, target_type, shared_folder_path, pg_catalog.now()
FROM public.shares
WHERE target_type = 'FOLDER'
ON CONFLICT (id) DO NOTHING;

-- Copy all live manifest items into archive (DO NOTHING on conflict to preserve existing identical archive records)
INSERT INTO public.archived_share_folder_items (
    id, share_id, owner_supabase_id, relative_path, file_name, version, backup_remote_path, created_at, archived_at
)
SELECT
    id, share_id, owner_supabase_id, relative_path, file_name, version, backup_remote_path, created_at, pg_catalog.now()
FROM public.share_folder_items
ON CONFLICT (id) DO NOTHING;

-- ----------------------------------------------------------------------------
-- 3. Archival Verification Gate: Abort rollback if archive is incomplete or mismatched
-- ----------------------------------------------------------------------------
DO $$
DECLARE
    v_missing_folder_shares INT;
    v_missing_manifest_items INT;
BEGIN
    -- Verify every live folder share exists with identical identity and content in archive
    SELECT pg_catalog.count(*)
    INTO v_missing_folder_shares
    FROM public.shares s
    WHERE s.target_type = 'FOLDER'
      AND NOT EXISTS (
          SELECT 1
          FROM public.archived_folder_shares a
          WHERE a.id = s.id
            AND a.owner_supabase_id = s.owner_supabase_id
            AND a.recipient_supabase_id IS NOT DISTINCT FROM s.recipient_supabase_id
            AND a.backup_remote_path = s.backup_remote_path
            AND a.file_name = s.file_name
            AND a.version = s.version
            AND a.visibility = s.visibility
            AND a.permissions = s.permissions
            AND a.share_token IS NOT DISTINCT FROM s.share_token
            AND a.status = s.status
            AND a.created_at = s.created_at
            AND a.expires_at IS NOT DISTINCT FROM s.expires_at
            AND a.target_type = s.target_type
            AND a.shared_folder_path IS NOT DISTINCT FROM s.shared_folder_path
      );

    IF v_missing_folder_shares > 0 THEN
        RAISE EXCEPTION 'Rollback aborted: Archival verification failed. % live folder share(s) missing or mismatched in public.archived_folder_shares',
            v_missing_folder_shares;
    END IF;

    -- Verify every live manifest item exists with identical identity and content in archive
    SELECT pg_catalog.count(*)
    INTO v_missing_manifest_items
    FROM public.share_folder_items i
    WHERE NOT EXISTS (
        SELECT 1
        FROM public.archived_share_folder_items a
        WHERE a.id = i.id
          AND a.share_id = i.share_id
          AND a.owner_supabase_id = i.owner_supabase_id
          AND a.relative_path = i.relative_path
          AND a.file_name = i.file_name
          AND a.version = i.version
          AND a.backup_remote_path = i.backup_remote_path
          AND a.created_at = i.created_at
    );

    IF v_missing_manifest_items > 0 THEN
        RAISE EXCEPTION 'Rollback aborted: Archival verification failed. % live manifest item(s) missing or mismatched in public.archived_share_folder_items',
            v_missing_manifest_items;
    END IF;
END;
$$;

-- ----------------------------------------------------------------------------
-- 4. Clean live folder share rows now that complete copy is archived
-- ----------------------------------------------------------------------------
DELETE FROM public.shares WHERE target_type = 'FOLDER';

-- ----------------------------------------------------------------------------
-- 5. Drop RPC and child table
-- ----------------------------------------------------------------------------
DROP FUNCTION IF EXISTS public.create_folder_share;
DROP TABLE IF EXISTS public.share_folder_items CASCADE;

-- ----------------------------------------------------------------------------
-- 6. Restore Migration 005 validate_share_target()
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.validate_share_target()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, public, storage, pg_temp
AS $$
BEGIN
    IF auth.uid() IS NULL OR NEW.owner_supabase_id IS DISTINCT FROM auth.uid() THEN
        RAISE EXCEPTION 'Impersonation rejected: sender owner_supabase_id does not match authenticated user';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM storage.objects
        WHERE bucket_id = 'falcon-backups' AND name = NEW.backup_remote_path
    ) THEN
        RAISE EXCEPTION 'Target remote backup object does not exist in storage: %', NEW.backup_remote_path;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM public.backup_ownership
        WHERE remote_path = NEW.backup_remote_path AND owner_id = NEW.owner_supabase_id
    ) THEN
        RAISE EXCEPTION 'Unauthorized: User % does not own remote backup path "%"', NEW.owner_supabase_id, NEW.backup_remote_path;
    END IF;

    RETURN NEW;
END;
$$;

ALTER FUNCTION public.validate_share_target() OWNER TO postgres;
REVOKE ALL ON FUNCTION public.validate_share_target() FROM PUBLIC, anon, authenticated;

-- ----------------------------------------------------------------------------
-- 7. Restore Migration 005 enforce_share_immutability()
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.enforce_share_immutability()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, public, pg_temp
AS $$
BEGIN
    IF auth.uid() IS NULL OR auth.uid() IS DISTINCT FROM OLD.owner_supabase_id THEN
        RAISE EXCEPTION 'Unauthorized: Only the share owner can modify this share';
    END IF;

    IF NEW.owner_supabase_id <> OLD.owner_supabase_id THEN
        RAISE EXCEPTION 'Forbidden: share owner_supabase_id cannot be changed';
    END IF;

    IF NEW.recipient_supabase_id IS DISTINCT FROM OLD.recipient_supabase_id THEN
        RAISE EXCEPTION 'Forbidden: share recipient cannot be changed or redirected';
    END IF;

    IF NEW.backup_remote_path <> OLD.backup_remote_path THEN
        RAISE EXCEPTION 'Forbidden: backup_remote_path cannot be changed';
    END IF;

    IF NEW.file_name <> OLD.file_name OR NEW.version <> OLD.version THEN
        RAISE EXCEPTION 'Forbidden: file metadata cannot be changed';
    END IF;

    IF NEW.visibility <> OLD.visibility THEN
        RAISE EXCEPTION 'Forbidden: share visibility cannot be changed';
    END IF;

    IF NEW.permissions <> OLD.permissions THEN
        RAISE EXCEPTION 'Forbidden: share permissions cannot be changed';
    END IF;

    IF NEW.share_token IS DISTINCT FROM OLD.share_token THEN
        RAISE EXCEPTION 'Forbidden: share_token cannot be changed';
    END IF;

    IF OLD.status = 'REVOKED' AND NEW.status <> 'REVOKED' THEN
        RAISE EXCEPTION 'Invalid status transition: A REVOKED share cannot be re-activated';
    END IF;

    IF OLD.status = 'ACTIVE' AND NEW.status NOT IN ('ACTIVE', 'REVOKED') THEN
        RAISE EXCEPTION 'Invalid status transition: Only ACTIVE -> REVOKED is permitted';
    END IF;

    RETURN NEW;
END;
$$;

ALTER FUNCTION public.enforce_share_immutability() OWNER TO postgres;
REVOKE ALL ON FUNCTION public.enforce_share_immutability() FROM PUBLIC, anon, authenticated;

-- ----------------------------------------------------------------------------
-- 8. Restore baseline RLS policies on public.shares
-- ----------------------------------------------------------------------------
DROP POLICY IF EXISTS "Users create shares for own files" ON public.shares;
CREATE POLICY "Users create shares for own files" ON public.shares
FOR INSERT TO authenticated
WITH CHECK (auth.uid() = owner_supabase_id);

DROP POLICY IF EXISTS "Users read authorized shares" ON public.shares;
CREATE POLICY "Users read authorized shares" ON public.shares
FOR SELECT TO authenticated
USING (
    auth.uid() = owner_supabase_id
    OR (auth.uid() = recipient_supabase_id AND status = 'ACTIVE' AND visibility = 'PRIVATE')
    OR (visibility = 'PUBLIC' AND status = 'ACTIVE')
);

-- ----------------------------------------------------------------------------
-- 9. Drop constraints and columns from public.shares
-- ----------------------------------------------------------------------------
ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_shares_folder_descriptor;
ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_shares_target_type;
ALTER TABLE public.shares DROP COLUMN IF EXISTS shared_folder_path;
ALTER TABLE public.shares DROP COLUMN IF EXISTS target_type;

COMMIT;
