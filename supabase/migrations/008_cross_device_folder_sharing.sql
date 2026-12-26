-- ============================================================================
-- Migration 008: Cross-Device Folder Sharing (Minimal Hardened Schema & RPC)
-- Target Sandbox: zchiurrodjewnqmulbkb
-- STATUS: PROPOSED DESIGN ONLY — DO NOT EXECUTE WITHOUT EXPLICIT APPROVAL
-- ============================================================================

BEGIN;

-- ----------------------------------------------------------------------------
-- 1. Extend public.shares with backwards-compatible folder columns
-- ----------------------------------------------------------------------------
ALTER TABLE public.shares
    ADD COLUMN IF NOT EXISTS target_type TEXT NOT NULL DEFAULT 'FILE',
    ADD COLUMN IF NOT EXISTS shared_folder_path TEXT;

ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_shares_target_type;
ALTER TABLE public.shares ADD CONSTRAINT ck_shares_target_type CHECK (
    target_type IN ('FILE', 'FOLDER')
);

ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_shares_folder_descriptor;
ALTER TABLE public.shares ADD CONSTRAINT ck_shares_folder_descriptor CHECK (
    (target_type = 'FILE')
    OR (
        target_type = 'FOLDER'
        AND shared_folder_path IS NOT NULL
        AND pg_catalog.btrim(shared_folder_path) <> ''
        AND backup_remote_path LIKE ('folder://' || owner_supabase_id::text || '/%')
    )
);

-- ----------------------------------------------------------------------------
-- 2. Create normalized child table public.share_folder_items
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.share_folder_items (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    share_id BIGINT NOT NULL REFERENCES public.shares(id) ON DELETE CASCADE,
    owner_supabase_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    relative_path TEXT NOT NULL,
    file_name TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    backup_remote_path TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_sfi_relative_path_safe CHECK (
        pg_catalog.btrim(relative_path) <> ''
        AND pg_catalog.left(relative_path, 1) <> '/'
        AND pg_catalog.left(relative_path, 1) <> pg_catalog.chr(92)
        AND pg_catalog.right(relative_path, 1) <> '/'
        AND pg_catalog.strpos(relative_path, ':') = 0
        AND pg_catalog.strpos(relative_path, pg_catalog.chr(92)) = 0
        AND pg_catalog.strpos(relative_path, '//') = 0
        AND relative_path !~ '[[:cntrl:]]'
        AND NOT ('..' = ANY (pg_catalog.string_to_array(relative_path, '/')))
        AND NOT ('.' = ANY (pg_catalog.string_to_array(relative_path, '/')))
    ),
    CONSTRAINT uq_sfi_share_relative_path UNIQUE (share_id, relative_path),
    CONSTRAINT uq_sfi_share_remote_path UNIQUE (share_id, backup_remote_path)
);

CREATE INDEX IF NOT EXISTS idx_sfi_share_id ON public.share_folder_items(share_id);
CREATE INDEX IF NOT EXISTS idx_sfi_remote_path ON public.share_folder_items(backup_remote_path);
CREATE INDEX IF NOT EXISTS idx_sfi_owner_id ON public.share_folder_items(owner_supabase_id);

-- Enforce zero direct write privileges on child table
ALTER TABLE public.share_folder_items ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.share_folder_items FROM PUBLIC, anon, authenticated;
GRANT SELECT ON public.share_folder_items TO authenticated;
GRANT ALL ON public.share_folder_items TO postgres, service_role;

-- ----------------------------------------------------------------------------
-- 3. Update public.validate_share_target()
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

    IF COALESCE(NEW.target_type, 'FILE') = 'FILE' THEN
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
    ELSIF NEW.target_type = 'FOLDER' THEN
        -- Engine-level guard: direct inserts under role 'authenticated' are rejected
        IF current_user = 'authenticated' THEN
            RAISE EXCEPTION 'Direct insertion of FOLDER shares is prohibited. Use create_folder_share() RPC.';
        END IF;

        IF NEW.backup_remote_path IS NULL
           OR NEW.backup_remote_path NOT LIKE ('folder://' || NEW.owner_supabase_id::text || '/%') THEN
            RAISE EXCEPTION 'Invalid folder share descriptor path for owner %', NEW.owner_supabase_id;
        END IF;
    ELSE
        RAISE EXCEPTION 'Unsupported share target_type: %', NEW.target_type;
    END IF;

    RETURN NEW;
END;
$$;

ALTER FUNCTION public.validate_share_target() OWNER TO postgres;
REVOKE ALL ON FUNCTION public.validate_share_target() FROM PUBLIC, anon, authenticated;

-- ----------------------------------------------------------------------------
-- 4. Update public.enforce_share_immutability()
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

    IF NEW.target_type IS DISTINCT FROM OLD.target_type THEN
        RAISE EXCEPTION 'Forbidden: target_type cannot be changed';
    END IF;

    IF NEW.shared_folder_path IS DISTINCT FROM OLD.shared_folder_path THEN
        RAISE EXCEPTION 'Forbidden: shared_folder_path cannot be changed';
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
-- 5. RLS Policies on public.shares & public.share_folder_items
-- ----------------------------------------------------------------------------
-- Block direct client INSERTs of FOLDER shares at the RLS policy boundary
DROP POLICY IF EXISTS "Users create shares for own files" ON public.shares;
CREATE POLICY "Users create shares for own files" ON public.shares
FOR INSERT TO authenticated
WITH CHECK (
    auth.uid() = owner_supabase_id
    AND COALESCE(target_type, 'FILE') = 'FILE'
);

DROP POLICY IF EXISTS "Users read authorized shares" ON public.shares;
CREATE POLICY "Users read authorized shares" ON public.shares
FOR SELECT TO authenticated
USING (
    auth.uid() = owner_supabase_id
    OR (auth.uid() = recipient_supabase_id AND status = 'ACTIVE' AND visibility = 'PRIVATE')
    OR (visibility = 'PUBLIC' AND status = 'ACTIVE')
);

DROP POLICY IF EXISTS "Users read authorized folder share items" ON public.share_folder_items;
CREATE POLICY "Users read authorized folder share items" ON public.share_folder_items
FOR SELECT TO authenticated
USING (
    auth.uid() = owner_supabase_id
    OR EXISTS (
        SELECT 1 FROM public.shares s
        WHERE s.id = share_folder_items.share_id
          AND s.owner_supabase_id = share_folder_items.owner_supabase_id
          AND s.target_type = 'FOLDER'
          AND s.status = 'ACTIVE'
          AND (
              (s.visibility = 'PRIVATE' AND s.recipient_supabase_id = auth.uid())
              OR (s.visibility = 'PUBLIC')
          )
    )
);

-- ----------------------------------------------------------------------------
-- 6. Storage Download Policy (falcon_authenticated_storage_read)
-- ----------------------------------------------------------------------------
DROP POLICY IF EXISTS "falcon_authenticated_storage_read" ON storage.objects;

CREATE POLICY "falcon_authenticated_storage_read" ON storage.objects
FOR SELECT TO authenticated
USING (
    bucket_id = 'falcon-backups'
    AND (
        -- 1. Legitimate Owner Access (Exact Migration 007 Baseline)
        (
            EXISTS (
                SELECT 1 FROM public.backup_ownership bo
                WHERE bo.remote_path = objects.name
                  AND bo.owner_id = auth.uid()
            )
            OR (storage.foldername(objects.name))[1] = (auth.uid())::text
            OR objects.owner = auth.uid()
            OR objects.owner_id = (auth.uid())::text
        )
        OR
        -- 2. FILE Share Access (Exact Migration 007 Baseline Preserved)
        EXISTS (
            SELECT 1 FROM public.shares s
            WHERE COALESCE(s.target_type, 'FILE') = 'FILE'
              AND s.backup_remote_path = objects.name
              AND s.status = 'ACTIVE'
              AND (s.expires_at IS NULL OR s.expires_at > pg_catalog.now())
              AND (
                  (s.visibility = 'PRIVATE' AND s.recipient_supabase_id = auth.uid())
                  OR (s.visibility = 'PUBLIC')
              )
              AND (
                  EXISTS (
                      SELECT 1 FROM public.backup_ownership bo
                      WHERE bo.remote_path = objects.name
                        AND bo.owner_id = s.owner_supabase_id
                  )
                  OR (storage.foldername(objects.name))[1] = (s.owner_supabase_id)::text
                  OR objects.owner = s.owner_supabase_id
                  OR objects.owner_id = (s.owner_supabase_id)::text
              )
        )
        OR
        -- 3. FOLDER Share Child Item Access (Active, Unexpired, Recipient/Public Authorized, Owner Verified)
        EXISTS (
            SELECT 1
            FROM public.share_folder_items sfi
            JOIN public.shares s
              ON s.id = sfi.share_id
             AND s.owner_supabase_id = sfi.owner_supabase_id
            WHERE sfi.backup_remote_path = objects.name
              AND s.target_type = 'FOLDER'
              AND s.status = 'ACTIVE'
              AND (s.expires_at IS NULL OR s.expires_at > pg_catalog.now())
              AND (
                  (s.visibility = 'PRIVATE' AND s.recipient_supabase_id = auth.uid())
                  OR (s.visibility = 'PUBLIC')
              )
              AND (
                  EXISTS (
                      SELECT 1 FROM public.backup_ownership bo
                      WHERE bo.remote_path = objects.name
                        AND bo.owner_id = s.owner_supabase_id
                  )
                  OR (storage.foldername(objects.name))[1] = (s.owner_supabase_id)::text
                  OR objects.owner = s.owner_supabase_id
                  OR objects.owner_id = (s.owner_supabase_id)::text
              )
        )
    )
);

-- ----------------------------------------------------------------------------
-- 7. Atomic Function: public.create_folder_share
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.create_folder_share(
    p_folder_name TEXT,
    p_shared_folder_path TEXT,
    p_visibility TEXT,
    p_recipient_supabase_id UUID DEFAULT NULL,
    p_share_token TEXT DEFAULT NULL,
    p_expires_at TIMESTAMPTZ DEFAULT NULL,
    p_items JSONB DEFAULT '[]'::jsonb
)
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, public, storage, pg_temp
AS $$
DECLARE
    v_owner UUID := auth.uid();
    v_clean_name TEXT;
    v_clean_folder_path TEXT;
    v_desc_path TEXT;
    v_share_id BIGINT;
    v_item RECORD;
    v_total_items INT;
    v_raw_rel TEXT;
    v_clean_rel TEXT;
    v_clean_fname TEXT;
    v_clean_remote TEXT;
    v_ver_str TEXT;
    v_ver INT;
    v_rel_parts TEXT[];
    v_expected_fname TEXT;
BEGIN
    IF v_owner IS NULL THEN
        RAISE EXCEPTION 'Authentication required: caller must possess a valid session';
    END IF;

    v_clean_name := pg_catalog.btrim(p_folder_name);
    v_clean_folder_path := pg_catalog.btrim(p_shared_folder_path);

    IF v_clean_name IS NULL OR v_clean_name = '' OR pg_catalog.char_length(v_clean_name) > 255 THEN
        RAISE EXCEPTION 'Invalid folder name: length must be between 1 and 255 characters';
    END IF;

    IF v_clean_folder_path IS NULL OR v_clean_folder_path = '' OR pg_catalog.char_length(v_clean_folder_path) > 1024 THEN
        RAISE EXCEPTION 'Invalid shared folder path: length must be between 1 and 1024 characters';
    END IF;

    IF p_visibility NOT IN ('PRIVATE', 'PUBLIC') THEN
        RAISE EXCEPTION 'Invalid visibility: must be PRIVATE or PUBLIC';
    END IF;

    IF p_visibility = 'PRIVATE' THEN
        IF p_recipient_supabase_id IS NULL THEN
            RAISE EXCEPTION 'Recipient ID required for private folder share';
        END IF;
        IF p_recipient_supabase_id = v_owner THEN
            RAISE EXCEPTION 'Self-sharing prohibited: recipient cannot equal owner';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM auth.users WHERE id = p_recipient_supabase_id) THEN
            RAISE EXCEPTION 'Recipient does not exist in auth.users';
        END IF;
        p_share_token := NULL;
    ELSIF p_visibility = 'PUBLIC' THEN
        IF p_share_token IS NULL OR pg_catalog.btrim(p_share_token) = '' THEN
            RAISE EXCEPTION 'Share token required for public folder share';
        END IF;
        IF p_share_token !~ '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$' THEN
            RAISE EXCEPTION 'Invalid share token: must be a valid UUID format';
        END IF;
        p_recipient_supabase_id := NULL;
    END IF;

    IF p_expires_at IS NOT NULL AND p_expires_at <= pg_catalog.now() THEN
        RAISE EXCEPTION 'Invalid expiration: expires_at must be in the future';
    END IF;

    IF p_items IS NULL OR pg_catalog.jsonb_typeof(p_items) <> 'array' THEN
        RAISE EXCEPTION 'Invalid items payload: must be a valid JSON array';
    END IF;

    -- Assert object type on each item before accessing fields
    IF EXISTS (
        SELECT 1 FROM pg_catalog.jsonb_array_elements(p_items) AS arr(elem)
        WHERE pg_catalog.jsonb_typeof(elem) <> 'object'
    ) THEN
        RAISE EXCEPTION 'Malformed manifest item: each entry must be a JSON object';
    END IF;

    v_total_items := pg_catalog.jsonb_array_length(p_items);
    IF v_total_items > 5000 THEN
        RAISE EXCEPTION 'Item limit exceeded: folder share cannot exceed 5000 items (received %)', v_total_items;
    END IF;

    IF EXISTS (
        SELECT (val->>'relative_path')
        FROM pg_catalog.jsonb_array_elements(p_items) AS arr(val)
        GROUP BY (val->>'relative_path')
        HAVING pg_catalog.count(*) > 1
    ) THEN
        RAISE EXCEPTION 'Malformed input: duplicate relative_path entries detected in folder manifest';
    END IF;

    IF EXISTS (
        SELECT (val->>'backup_remote_path')
        FROM pg_catalog.jsonb_array_elements(p_items) AS arr(val)
        GROUP BY (val->>'backup_remote_path')
        HAVING pg_catalog.count(*) > 1
    ) THEN
        RAISE EXCEPTION 'Malformed input: duplicate backup_remote_path entries detected in folder manifest';
    END IF;

    v_desc_path := 'folder://' || v_owner::text || '/' || pg_catalog.md5(v_clean_folder_path);

    IF p_visibility = 'PRIVATE' AND EXISTS (
        SELECT 1 FROM public.shares
        WHERE owner_supabase_id = v_owner
          AND recipient_supabase_id = p_recipient_supabase_id
          AND backup_remote_path = v_desc_path
          AND status = 'ACTIVE'
    ) THEN
        RAISE EXCEPTION 'Duplicate share: an active private share for this folder already exists for this recipient';
    END IF;

    INSERT INTO public.shares (
        owner_supabase_id, recipient_supabase_id, backup_remote_path,
        file_name, version, visibility, permissions, share_token,
        status, created_at, expires_at, target_type, shared_folder_path
    ) VALUES (
        v_owner, p_recipient_supabase_id, v_desc_path,
        v_clean_name, 1, p_visibility, 'READ,DOWNLOAD', p_share_token,
        'ACTIVE', pg_catalog.now(), p_expires_at, 'FOLDER', v_clean_folder_path
    ) RETURNING id INTO v_share_id;

    FOR v_item IN SELECT elem AS obj FROM pg_catalog.jsonb_array_elements(p_items) AS arr(elem) LOOP
        v_raw_rel := v_item.obj->>'relative_path';
        v_clean_fname := pg_catalog.btrim(v_item.obj->>'file_name');
        v_clean_remote := pg_catalog.btrim(v_item.obj->>'backup_remote_path');
        v_ver_str := pg_catalog.btrim(v_item.obj->>'version');

        IF v_raw_rel IS NULL OR v_raw_rel = '' THEN
            RAISE EXCEPTION 'Missing required field: relative_path is required on all items';
        END IF;

        IF pg_catalog.left(v_raw_rel, 1) = '/'
           OR pg_catalog.left(v_raw_rel, 1) = pg_catalog.chr(92)
           OR pg_catalog.right(v_raw_rel, 1) = '/'
           OR pg_catalog.strpos(v_raw_rel, ':') > 0
           OR pg_catalog.strpos(v_raw_rel, pg_catalog.chr(92)) > 0
           OR pg_catalog.strpos(v_raw_rel, '//') > 0
           OR v_raw_rel ~ '[[:cntrl:]]'
           OR ('..' = ANY (pg_catalog.string_to_array(v_raw_rel, '/')))
           OR ('.' = ANY (pg_catalog.string_to_array(v_raw_rel, '/'))) THEN
            RAISE EXCEPTION 'Path traversal or invalid characters rejected in relative_path: "%"', v_raw_rel;
        END IF;

        v_clean_rel := pg_catalog.btrim(v_raw_rel);
        IF pg_catalog.char_length(v_clean_rel) > 1024 THEN
            RAISE EXCEPTION 'Invalid child relative_path: length exceeds 1024 characters';
        END IF;

        v_rel_parts := pg_catalog.string_to_array(v_clean_rel, '/');
        v_expected_fname := v_rel_parts[pg_catalog.array_length(v_rel_parts, 1)];

        IF v_clean_fname IS NULL OR v_clean_fname = '' OR v_clean_fname <> v_expected_fname THEN
            RAISE EXCEPTION 'Filename mismatch: file_name "%" does not match leaf of relative_path "%"', v_clean_fname, v_expected_fname;
        END IF;

        IF v_clean_remote IS NULL OR v_clean_remote = '' THEN
            RAISE EXCEPTION 'Missing required field: backup_remote_path is required on all items';
        END IF;

        IF v_ver_str IS NOT NULL AND v_ver_str <> '' THEN
            IF v_ver_str !~ '^[0-9]{1,9}$' THEN
                RAISE EXCEPTION 'Invalid version: must be a positive integer <= 999,999,999';
            END IF;
            v_ver := v_ver_str::int;
        ELSE
            v_ver := 1;
        END IF;

        IF v_ver < 1 THEN
            RAISE EXCEPTION 'Invalid version: must be >= 1';
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM storage.objects
            WHERE bucket_id = 'falcon-backups' AND name = v_clean_remote
        ) THEN
            RAISE EXCEPTION 'Storage verification failed: remote object "%" does not exist in bucket "falcon-backups"', v_clean_remote;
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM public.backup_ownership
            WHERE remote_path = v_clean_remote AND owner_id = v_owner
        ) THEN
            RAISE EXCEPTION 'Ownership verification failed: caller does not own remote backup path "%"', v_clean_remote;
        END IF;

        INSERT INTO public.share_folder_items (
            share_id, owner_supabase_id, relative_path, file_name, version, backup_remote_path
        ) VALUES (
            v_share_id, v_owner, v_clean_rel, v_clean_fname, v_ver, v_clean_remote
        );
    END LOOP;

    RETURN v_share_id;
END;
$$;

ALTER FUNCTION public.create_folder_share OWNER TO postgres;
REVOKE ALL ON FUNCTION public.create_folder_share FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_folder_share TO authenticated;

COMMIT;
