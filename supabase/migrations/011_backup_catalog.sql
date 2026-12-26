BEGIN;

CREATE TABLE public.falcon_repositories (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    repository_key text NOT NULL CHECK (length(repository_key) BETWEEN 1 AND 100),
    name text NOT NULL CHECK (length(name) BETWEEN 1 AND 255),
    PRIMARY KEY (owner_id, repository_key)
);

CREATE TABLE public.falcon_backup_versions (
    owner_id uuid NOT NULL,
    repository_key text NOT NULL,
    operation_id uuid NOT NULL DEFAULT gen_random_uuid(),
    relative_path text NOT NULL CHECK (
        length(relative_path) BETWEEN 1 AND 1024
        AND relative_path !~ '(^|/)(\.|\.\.)(/|$)|(^/|/$|//|[[:cntrl:]:])'
        AND strpos(relative_path, chr(92)) = 0
    ),
    version integer NOT NULL CHECK (version > 0),
    object_key text NOT NULL UNIQUE,
    sha256 text CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    size_bytes bigint CHECK (size_bytes >= 0),
    label text CHECK (length(label) <= 1024),
    note text CHECK (length(note) <= 8192),
    pinned boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, operation_id),
    UNIQUE (owner_id, repository_key, relative_path, version),
    FOREIGN KEY (owner_id, repository_key)
        REFERENCES public.falcon_repositories(owner_id, repository_key) ON DELETE CASCADE
);

ALTER TABLE public.falcon_repositories ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.falcon_backup_versions ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.falcon_repositories, public.falcon_backup_versions FROM PUBLIC, anon, authenticated;

-- These tables are accessed only through the narrowly scoped RPCs below.
-- An empty table-policy set gives direct access a default deny.

CREATE FUNCTION public.falcon_reserve_backup(
    p_repository_key text, p_name text, p_relative_path text,
    p_operation_id uuid, p_sha256 text, p_size_bytes bigint, p_local_version integer
) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $$
DECLARE
    caller uuid := auth.uid();
    reserved public.falcon_backup_versions%ROWTYPE;
    next_version integer;
BEGIN
    IF caller IS NULL THEN RAISE insufficient_privilege; END IF;
    IF p_operation_id IS NULL OR p_size_bytes IS NULL OR p_sha256 IS NULL
        OR p_local_version IS NULL OR p_local_version < 1
        OR p_repository_key !~ '^(device:[0-9a-f-]{36}:[1-9][0-9]*|legacy:[1-9][0-9]*)$'
    THEN RAISE EXCEPTION 'Invalid backup reservation' USING ERRCODE = '22023'; END IF;

    INSERT INTO public.falcon_repositories (owner_id, repository_key, name)
        VALUES (caller, p_repository_key, p_name) ON CONFLICT DO NOTHING;
    PERFORM 1 FROM public.falcon_repositories
        WHERE owner_id = caller AND repository_key = p_repository_key FOR UPDATE;

    SELECT * INTO reserved FROM public.falcon_backup_versions
        WHERE owner_id = caller AND operation_id = p_operation_id;
    IF FOUND THEN
        IF reserved.repository_key IS DISTINCT FROM p_repository_key
            OR reserved.relative_path IS DISTINCT FROM p_relative_path
            OR reserved.sha256 IS DISTINCT FROM p_sha256
            OR reserved.size_bytes IS DISTINCT FROM p_size_bytes
        THEN RAISE EXCEPTION 'Backup operation ID already used' USING ERRCODE = '22023'; END IF;
    ELSE
        SELECT greatest(COALESCE(max(v.version), 0) + 1, p_local_version) INTO next_version
        FROM public.falcon_backup_versions v
        WHERE v.owner_id = caller AND v.repository_key = p_repository_key AND v.relative_path = p_relative_path;
        INSERT INTO public.falcon_backup_versions
            (owner_id, repository_key, operation_id, relative_path, version, object_key, sha256, size_bytes)
        VALUES (caller, p_repository_key, p_operation_id, p_relative_path, next_version,
            caller::text || '/catalog/' || p_operation_id::text, p_sha256, p_size_bytes)
        RETURNING * INTO reserved;
    END IF;
    RETURN jsonb_build_object('object_key', reserved.object_key, 'version', reserved.version);
END
$$;

-- A reserved/failed upload is private and undiscoverable until Storage contains
-- a matching object. Successful uploads need no second write to become visible.
CREATE FUNCTION public.falcon_catalog_rows(p_after text, p_object_key text)
RETURNS TABLE(object_key text, repository_key text, repository_name text, relative_path text,
    version integer, sha256 text, created_at timestamptz, label text, note text, pinned boolean, catalogued boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
    WITH owned_objects AS (
        SELECT o.name, o.created_at, o.metadata,
            regexp_match(o.name, '^[^/]+/([1-9][0-9]*)/([^/]+)/version_([1-9][0-9]{0,8})$') AS legacy
        FROM storage.objects o
        WHERE auth.uid() IS NOT NULL AND o.bucket_id = 'falcon-backups'
            AND o.name COLLATE "C" > p_after COLLATE "C"
            AND (p_object_key IS NULL OR o.name = p_object_key)
            AND (
                (o.owner_id = auth.uid()::text AND (o.owner IS NULL OR o.owner = auth.uid()))
                OR (o.owner_id IS NULL AND o.owner = auth.uid())
                OR (o.owner_id IS NULL AND o.owner IS NULL AND EXISTS (
                    SELECT 1 FROM public.backup_ownership b
                    WHERE b.owner_id = auth.uid() AND b.remote_path = o.name
                ))
            )
            AND NOT EXISTS (
                SELECT 1 FROM public.backup_ownership b
                WHERE b.remote_path = o.name AND b.owner_id <> auth.uid()
            )
    ), page AS (
        SELECT o.name AS object_key,
            COALESCE(v.repository_key, 'legacy:' || o.legacy[1]) AS repository_key,
            COALESCE(r.name, 'Recovered repository ' || o.legacy[1]) AS repository_name,
            COALESCE(v.relative_path, o.legacy[2]) AS relative_path,
            COALESCE(v.version, o.legacy[3]::integer) AS version,
            v.sha256, COALESCE(v.created_at, o.created_at) AS created_at,
            v.label, v.note, COALESCE(v.pinned, false) AS pinned, v.object_key IS NOT NULL AS catalogued
        FROM owned_objects o
        LEFT JOIN public.falcon_backup_versions v ON v.owner_id = auth.uid() AND v.object_key = o.name
        LEFT JOIN public.falcon_repositories r ON r.owner_id = v.owner_id AND r.repository_key = v.repository_key
        WHERE (v.object_key IS NULL AND o.legacy IS NOT NULL)
            OR (v.object_key IS NOT NULL AND (v.size_bytes IS NULL OR o.metadata->>'size' = v.size_bytes::text))
        ORDER BY o.name COLLATE "C"
        LIMIT 200
    )
    SELECT * FROM page
$$;

CREATE FUNCTION public.falcon_list_backups(p_after text DEFAULT '')
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
    SELECT COALESCE(jsonb_agg(to_jsonb(b) ORDER BY b.object_key COLLATE "C"), '[]'::jsonb)
    FROM public.falcon_catalog_rows(p_after, NULL) b
$$;

CREATE FUNCTION public.falcon_get_backup(p_object_key text)
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
    SELECT to_jsonb(b) FROM public.falcon_catalog_rows('', p_object_key) b WHERE b.object_key = p_object_key
$$;

-- The original client can supply the relative path and labels missing from old
-- object keys. Existing Storage keys and share references are never changed.
CREATE FUNCTION public.falcon_import_backup(
    p_object_key text, p_repository_name text, p_relative_path text,
    p_label text, p_note text, p_pinned boolean
) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $$
DECLARE
    caller uuid := auth.uid();
    parts text[] := regexp_match(p_object_key, '^[^/]+/([1-9][0-9]*)/([^/]+)/version_([1-9][0-9]{0,8})$');
    repository text;
    uploaded_at timestamptz;
BEGIN
    IF caller IS NULL OR parts IS NULL THEN RAISE insufficient_privilege; END IF;
    SELECT o.created_at INTO uploaded_at
    FROM storage.objects o
    WHERE o.bucket_id = 'falcon-backups' AND o.name = p_object_key AND (
        (o.owner_id = caller::text AND (o.owner IS NULL OR o.owner = caller))
        OR (o.owner_id IS NULL AND o.owner = caller)
        OR (o.owner_id IS NULL AND o.owner IS NULL AND EXISTS (
            SELECT 1 FROM public.backup_ownership b WHERE b.owner_id = caller AND b.remote_path = o.name
        ))
    ) AND NOT EXISTS (
        SELECT 1 FROM public.backup_ownership b WHERE b.remote_path = o.name AND b.owner_id <> caller
    );
    IF NOT FOUND THEN RAISE insufficient_privilege; END IF;
    IF lower(regexp_replace(p_relative_path, '^.*/', '')) IS DISTINCT FROM lower(parts[2])
    THEN RAISE EXCEPTION 'Legacy file name mismatch' USING ERRCODE = '22023'; END IF;
    repository := 'legacy:' || parts[1];
    INSERT INTO public.falcon_repositories(owner_id, repository_key, name)
        VALUES (caller, repository, p_repository_name) ON CONFLICT DO NOTHING;
    INSERT INTO public.falcon_backup_versions(owner_id, repository_key, relative_path, version,
        object_key, label, note, pinned, created_at)
        VALUES (caller, repository, p_relative_path, parts[3]::integer,
            p_object_key, p_label, p_note, COALESCE(p_pinned, false), uploaded_at)
        ON CONFLICT (object_key) DO NOTHING;
END
$$;

CREATE FUNCTION public.falcon_edit_backup(
    p_object_key text, p_label text, p_note text, p_pinned boolean
) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $$
BEGIN
    IF auth.uid() IS NULL THEN RAISE insufficient_privilege; END IF;
    UPDATE public.falcon_backup_versions v
    SET label = CASE WHEN p_pinned IS NULL THEN p_label ELSE v.label END,
        note = CASE WHEN p_pinned IS NULL THEN p_note ELSE v.note END,
        pinned = COALESCE(p_pinned, v.pinned)
    WHERE v.owner_id = auth.uid() AND v.object_key = p_object_key
        AND public.falcon_get_backup(p_object_key) IS NOT NULL;
    RETURN FOUND;
END
$$;

REVOKE ALL ON FUNCTION public.falcon_reserve_backup(text,text,text,uuid,text,bigint,integer),
    public.falcon_list_backups(text), public.falcon_import_backup(text,text,text,text,text,boolean),
    public.falcon_catalog_rows(text,text), public.falcon_get_backup(text), public.falcon_edit_backup(text,text,text,boolean)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.falcon_reserve_backup(text,text,text,uuid,text,bigint,integer),
    public.falcon_list_backups(text), public.falcon_import_backup(text,text,text,text,text,boolean),
    public.falcon_get_backup(text), public.falcon_edit_backup(text,text,text,boolean)
    TO authenticated;

COMMIT;
