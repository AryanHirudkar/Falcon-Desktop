-- ============================================================================
-- Migration 007: Cross-Device Storage Download Authorization & Expiry Hardening
-- Target Sandbox: zchiurrodjewnqmulbkb
-- ============================================================================

BEGIN;

-- ----------------------------------------------------------------------------
-- Replace falcon_authenticated_storage_read with hardened expiry, owner verification,
-- and active private share checks
-- ----------------------------------------------------------------------------
DROP POLICY IF EXISTS "falcon_authenticated_storage_read" ON storage.objects;

CREATE POLICY "falcon_authenticated_storage_read" ON storage.objects
FOR SELECT TO authenticated
USING (
    bucket_id = 'falcon-backups'
    AND (
        -- 1. Legitimate Owner Access
        -- Authorized via backup_ownership registration, folder prefix, or owner metadata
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
        -- Must link authenticated recipient to the legitimate owner and backup object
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

COMMIT;
