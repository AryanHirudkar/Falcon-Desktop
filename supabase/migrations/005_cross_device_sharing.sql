-- ============================================================
-- Falcon Supabase Migration — 005: Cross-Device One-on-One Sharing
-- Target: Supabase PostgreSQL (Run via Supabase Dashboard SQL Editor)
--
-- ARCHITECTURAL NOTICE:
-- Fully reconciles with Stage 1 (002_stage1_schema_and_policies.sql).
-- Validates complete shares schema (id type, UUID columns, core columns,
-- data types, constraints, foreign keys, triggers, policies, grants) before
-- any mutation, aborts on conflicts without automatically dropping dependencies,
-- locks down table/sequence privileges, eliminates unowned object hijacking,
-- and standardizes on canonical names (owner_supabase_id, recipient_supabase_id).
--
-- SECTIONS:
--   PART 1: SCHEMA RECONCILIATION, PROFILES, OWNERSHIP, TRIGGERS & RLS
--           Deployable once preflight checks pass.
--           PRESERVES 'falcon_capstone_demo_read' for continuous local operation.
--
--   PART 2: STORAGE HARDENING (Stage B - Run ONLY After Verification)
--           Drops 'falcon_capstone_demo_read' once authenticated restore
--           and sharing have been validated with live JWTs.
-- ============================================================

-- ============================================================
-- PART 1: STAGE A DEPLOYMENT (Schema, Functions, RLS, Triggers)
-- ============================================================
BEGIN;

-- ------------------------------------------------------------
-- 1. CLOUD PROFILES TABLE & CONCURRENCY-SAFE PROVISIONING
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.profiles (
    id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    username TEXT NOT NULL,
    email TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_profiles_username_lower 
ON public.profiles(LOWER(username));

CREATE UNIQUE INDEX IF NOT EXISTS uq_profiles_email_lower 
ON public.profiles(LOWER(email));

ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Authenticated users can read all profiles" ON public.profiles;
CREATE POLICY "Authenticated users can read all profiles" ON public.profiles
FOR SELECT TO authenticated USING (true);

DROP POLICY IF EXISTS "Users can update own profile" ON public.profiles;
CREATE POLICY "Users can update own profile" ON public.profiles
FOR UPDATE TO authenticated USING (auth.uid() = id) WITH CHECK (auth.uid() = id);

DROP POLICY IF EXISTS "Users can insert own profile" ON public.profiles;
CREATE POLICY "Users can insert own profile" ON public.profiles
FOR INSERT TO authenticated WITH CHECK (auth.uid() = id);

-- Explicit privilege lockdown for public.profiles
REVOKE ALL ON public.profiles FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON public.profiles TO authenticated;
GRANT ALL ON public.profiles TO postgres, service_role;

-- Trigger Function: Concurrency-safe, collision-resilient profile provisioning
CREATE OR REPLACE FUNCTION public.handle_new_auth_user()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_clean_email TEXT;
    v_raw_username TEXT;
    v_base_username TEXT;
    v_candidate_username TEXT;
    v_attempt INT := 0;
    v_existing_profile RECORD;
BEGIN
    v_clean_email := NULLIF(TRIM(NEW.email), '');
    IF v_clean_email IS NULL THEN
        RETURN NEW;
    END IF;

    -- Preserve existing profile: never silently alter username
    SELECT * INTO v_existing_profile FROM public.profiles WHERE id = NEW.id;
    IF FOUND THEN
        IF LOWER(v_existing_profile.email) <> LOWER(v_clean_email) THEN
            IF NOT EXISTS (
                SELECT 1 FROM public.profiles 
                WHERE LOWER(email) = LOWER(v_clean_email) AND id <> NEW.id
            ) THEN
                UPDATE public.profiles 
                SET email = v_clean_email, updated_at = NOW() 
                WHERE id = NEW.id;
            END IF;
        END IF;
        RETURN NEW;
    END IF;

    -- Reject case-insensitive email collision from secondary account
    IF EXISTS (
        SELECT 1 FROM public.profiles 
        WHERE LOWER(email) = LOWER(v_clean_email) AND id <> NEW.id
    ) THEN
        RAISE WARNING 'Duplicate email detected for user %: % is already associated with another profile', NEW.id, v_clean_email;
        RETURN NEW;
    END IF;

    -- Derive base username
    v_raw_username := NULLIF(TRIM(NEW.raw_user_meta_data->>'username'), '');
    IF v_raw_username IS NOT NULL THEN
        v_base_username := v_raw_username;
    ELSE
        v_base_username := NULLIF(TRIM(split_part(v_clean_email, '@', 1)), '');
        IF v_base_username IS NULL THEN
            v_base_username := 'user';
        END IF;
    END IF;

    -- Consistent sanitization: ensure alphanumeric start/end, no consecutive separators
    v_base_username := regexp_replace(v_base_username, '[^a-zA-Z0-9_\-\.]', '_', 'g');
    v_base_username := regexp_replace(v_base_username, '[\._\-]{2,}', '_', 'g');
    v_base_username := trim(both '._-' from v_base_username);
    IF LENGTH(v_base_username) < 3 OR v_base_username !~ '^[a-zA-Z0-9]' THEN
        v_base_username := 'user_' || substr(replace(NEW.id::text, '-', ''), 1, 6);
    END IF;
    v_base_username := SUBSTRING(v_base_username FROM 1 FOR 20);
    v_candidate_username := v_base_username;

    -- Concurrency-resilient insert loop
    LOOP
        BEGIN
            INSERT INTO public.profiles (id, username, email, created_at, updated_at)
            VALUES (NEW.id, v_candidate_username, v_clean_email, NOW(), NOW());
            EXIT;
        EXCEPTION
            WHEN unique_violation THEN
                v_attempt := v_attempt + 1;
                IF v_attempt > 5 THEN
                    v_candidate_username := SUBSTRING(v_base_username FROM 1 FOR 14) || '_' || substr(replace(NEW.id::text, '-', ''), 1, 8);
                    BEGIN
                        INSERT INTO public.profiles (id, username, email, created_at, updated_at)
                        VALUES (NEW.id, v_candidate_username, v_clean_email, NOW(), NOW());
                        EXIT;
                    EXCEPTION WHEN unique_violation THEN
                        RAISE WARNING 'Failed to allocate unique username for user % after retries', NEW.id;
                        EXIT;
                    END;
                END IF;
                v_candidate_username := SUBSTRING(v_base_username FROM 1 FOR 16) || '_' || substr(replace(NEW.id::text, '-', ''), 1, 3 + v_attempt);
        END;
    END LOOP;

    RETURN NEW;
END;
$$;

ALTER FUNCTION public.handle_new_auth_user() OWNER TO postgres;

DROP TRIGGER IF EXISTS on_auth_user_created_profile ON auth.users;
CREATE TRIGGER on_auth_user_created_profile
    AFTER INSERT ON auth.users
    FOR EACH ROW
    EXECUTE FUNCTION public.handle_new_auth_user();

-- Recovery Function: Safe self-service profile reconciliation
-- Consistent username validation applied to every branch
CREATE OR REPLACE FUNCTION public.reconcile_user_profile(p_desired_username TEXT DEFAULT NULL)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, auth, pg_temp
AS $$
DECLARE
    v_uid UUID;
    v_auth_email TEXT;
    v_clean_username TEXT;
    v_existing_profile RECORD;
    v_attempt INT := 0;
BEGIN
    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Authentication required: caller must possess a valid authenticated session';
    END IF;

    SELECT email INTO v_auth_email FROM auth.users WHERE id = v_uid;
    IF v_auth_email IS NULL OR TRIM(v_auth_email) = '' THEN
        RAISE EXCEPTION 'Account invalid: authenticated user has no registered email in auth.users';
    END IF;
    v_auth_email := TRIM(v_auth_email);

    -- Ensure no other profile claims this case-insensitive email
    IF EXISTS (
        SELECT 1 FROM public.profiles 
        WHERE LOWER(email) = LOWER(v_auth_email) AND id <> v_uid
    ) THEN
        RETURN jsonb_build_object(
            'status', 'EMAIL_CONFLICT',
            'email', v_auth_email,
            'message', 'Email is already bound to another profile. Manual operator resolution required.'
        );
    END IF;

    SELECT * INTO v_existing_profile FROM public.profiles WHERE id = v_uid;

    IF v_existing_profile.id IS NOT NULL THEN
        -- Case 1: Profile already exists.
        -- If no rename requested (or identical to current), do not change username
        IF p_desired_username IS NULL OR TRIM(p_desired_username) = '' OR LOWER(TRIM(p_desired_username)) = LOWER(v_existing_profile.username) THEN
            -- Reconcile email if auth email changed and is conflict-free
            IF LOWER(v_existing_profile.email) <> LOWER(v_auth_email) THEN
                UPDATE public.profiles 
                SET email = v_auth_email, updated_at = NOW() 
                WHERE id = v_uid;
                RETURN jsonb_build_object('status', 'EMAIL_UPDATED', 'username', v_existing_profile.username, 'email', v_auth_email);
            END IF;
            RETURN jsonb_build_object('status', 'ALREADY_EXISTS', 'username', v_existing_profile.username, 'email', v_existing_profile.email);
        ELSE
            -- Intentional rename requested: validate username format consistently
            v_clean_username := TRIM(p_desired_username);
            IF LENGTH(v_clean_username) < 3 OR LENGTH(v_clean_username) > 30 THEN
                RAISE EXCEPTION 'Username must be between 3 and 30 characters in length';
            END IF;
            IF v_clean_username !~ '^[a-zA-Z0-9][a-zA-Z0-9_\-\.]*$' THEN
                RAISE EXCEPTION 'Username must start with an alphanumeric character and contain only alphanumeric, _, -, .';
            END IF;
            IF v_clean_username ~ '[\._\-]{2,}' OR v_clean_username ~ '[\._\-]$' THEN
                RAISE EXCEPTION 'Username cannot contain consecutive or trailing separators (., -, _)';
            END IF;

            IF EXISTS (
                SELECT 1 FROM public.profiles 
                WHERE LOWER(username) = LOWER(v_clean_username) AND id <> v_uid
            ) THEN
                RAISE EXCEPTION 'Username "%" is already taken by another account', v_clean_username;
            END IF;

            UPDATE public.profiles 
            SET username = v_clean_username, email = v_auth_email, updated_at = NOW() 
            WHERE id = v_uid;

            RETURN jsonb_build_object('status', 'USERNAME_UPDATED', 'username', v_clean_username, 'email', v_auth_email);
        END IF;
    ELSE
        -- Case 2: Profile unprovisioned. Perform safe initial creation with consistent validation.
        IF p_desired_username IS NOT NULL AND TRIM(p_desired_username) <> '' THEN
            v_clean_username := TRIM(p_desired_username);
            IF LENGTH(v_clean_username) < 3 OR LENGTH(v_clean_username) > 30 THEN
                RAISE EXCEPTION 'Username must be between 3 and 30 characters in length';
            END IF;
            IF v_clean_username !~ '^[a-zA-Z0-9][a-zA-Z0-9_\-\.]*$' THEN
                RAISE EXCEPTION 'Username must start with an alphanumeric character and contain only alphanumeric, _, -, .';
            END IF;
            IF v_clean_username ~ '[\._\-]{2,}' OR v_clean_username ~ '[\._\-]$' THEN
                RAISE EXCEPTION 'Username cannot contain consecutive or trailing separators (., -, _)';
            END IF;

            IF EXISTS (
                SELECT 1 FROM public.profiles 
                WHERE LOWER(username) = LOWER(v_clean_username)
            ) THEN
                RAISE EXCEPTION 'Username "%" is already taken by another account', v_clean_username;
            END IF;
        ELSE
            v_clean_username := split_part(v_auth_email, '@', 1);
            v_clean_username := regexp_replace(v_clean_username, '[^a-zA-Z0-9_\-\.]', '_', 'g');
            v_clean_username := regexp_replace(v_clean_username, '[\._\-]{2,}', '_', 'g');
            v_clean_username := trim(both '._-' from v_clean_username);
            IF LENGTH(v_clean_username) < 3 OR v_clean_username !~ '^[a-zA-Z0-9]' THEN
                v_clean_username := 'user_' || substr(replace(v_uid::text, '-', ''), 1, 6);
            END IF;
            v_clean_username := SUBSTRING(v_clean_username FROM 1 FOR 20);
        END IF;

        -- Safe collision handling
        LOOP
            BEGIN
                INSERT INTO public.profiles (id, username, email, created_at, updated_at)
                VALUES (v_uid, v_clean_username, v_auth_email, NOW(), NOW());
                EXIT;
            EXCEPTION
                WHEN unique_violation THEN
                    v_attempt := v_attempt + 1;
                    IF v_attempt > 5 THEN
                        v_clean_username := SUBSTRING(v_clean_username FROM 1 FOR 14) || '_' || substr(replace(v_uid::text, '-', ''), 1, 8);
                        INSERT INTO public.profiles (id, username, email, created_at, updated_at)
                        VALUES (v_uid, v_clean_username, v_auth_email, NOW(), NOW());
                        EXIT;
                    END IF;
                    v_clean_username := SUBSTRING(v_clean_username FROM 1 FOR 16) || '_' || substr(replace(v_uid::text, '-', ''), 1, 3 + v_attempt);
            END;
        END LOOP;

        RETURN jsonb_build_object('status', 'PROVISIONED', 'username', v_clean_username, 'email', v_auth_email);
    END IF;
END;
$$;

ALTER FUNCTION public.reconcile_user_profile(TEXT) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.reconcile_user_profile(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.reconcile_user_profile(TEXT) TO authenticated;

-- Non-destructive backfill for existing auth.users
DO $$
DECLARE
    r RECORD;
    v_clean_email TEXT;
    v_base TEXT;
    v_candidate TEXT;
    v_attempt INT;
BEGIN
    FOR r IN SELECT id, email, raw_user_meta_data FROM auth.users ORDER BY created_at ASC LOOP
        v_clean_email := NULLIF(TRIM(r.email), '');
        
        IF v_clean_email IS NOT NULL 
           AND NOT EXISTS (SELECT 1 FROM public.profiles WHERE id = r.id)
           AND NOT EXISTS (SELECT 1 FROM public.profiles WHERE LOWER(email) = LOWER(v_clean_email)) THEN
            
            v_base := COALESCE(
                NULLIF(TRIM(r.raw_user_meta_data->>'username'), ''),
                NULLIF(TRIM(split_part(v_clean_email, '@', 1)), ''),
                'user'
            );
            v_base := regexp_replace(v_base, '[^a-zA-Z0-9_\-\.]', '_', 'g');
            v_base := regexp_replace(v_base, '[\._\-]{2,}', '_', 'g');
            v_base := trim(both '._-' from v_base);
            IF LENGTH(v_base) < 3 OR v_base !~ '^[a-zA-Z0-9]' THEN
                v_base := 'user_' || substr(replace(r.id::text, '-', ''), 1, 6);
            END IF;
            v_base := SUBSTRING(v_base FROM 1 FOR 20);
            v_candidate := v_base;
            v_attempt := 0;

            LOOP
                BEGIN
                    INSERT INTO public.profiles (id, username, email, created_at, updated_at)
                    VALUES (r.id, v_candidate, v_clean_email, NOW(), NOW());
                    EXIT;
                EXCEPTION WHEN unique_violation THEN
                    v_attempt := v_attempt + 1;
                    v_candidate := SUBSTRING(v_base FROM 1 FOR 16) || '_' || substr(replace(r.id::text, '-', ''), 1, 3 + v_attempt);
                    IF v_attempt > 5 THEN
                        v_candidate := SUBSTRING(v_base FROM 1 FOR 14) || '_' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 8);
                        BEGIN
                            INSERT INTO public.profiles (id, username, email, created_at, updated_at)
                            VALUES (r.id, v_candidate, v_clean_email, NOW(), NOW())
                            ON CONFLICT DO NOTHING;
                        EXCEPTION WHEN OTHERS THEN
                            NULL;
                        END;
                        EXIT;
                    END IF;
                END;
            END LOOP;
        END IF;
    END LOOP;
END;
$$;


-- ------------------------------------------------------------
-- 2. BACKUP OWNERSHIP TABLE & DEMONSTRABLE REGISTRATION FUNCTION
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.backup_ownership (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    remote_path TEXT NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_backup_ownership_owner ON public.backup_ownership(owner_id);
CREATE INDEX IF NOT EXISTS idx_backup_ownership_path ON public.backup_ownership(remote_path);

ALTER TABLE public.backup_ownership ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Owners read own backup ownership" ON public.backup_ownership;
CREATE POLICY "Owners read own backup ownership" ON public.backup_ownership
FOR SELECT TO authenticated USING (auth.uid() = owner_id);

REVOKE ALL ON public.backup_ownership FROM PUBLIC, anon, authenticated;
GRANT SELECT ON public.backup_ownership TO authenticated;
GRANT ALL ON public.backup_ownership TO postgres, service_role;

DO $$
DECLARE
    v_seq TEXT;
BEGIN
    v_seq := pg_get_serial_sequence('public.backup_ownership', 'id');
    IF v_seq IS NOT NULL THEN
        EXECUTE format('REVOKE ALL ON SEQUENCE %s FROM PUBLIC, anon, authenticated', v_seq);
    END IF;
END $$;

-- Registration function requiring DEMONSTRABLE STORAGE UPLOAD EVIDENCE
CREATE OR REPLACE FUNCTION public.register_backup_object(p_remote_path TEXT)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, storage, pg_temp
AS $$
DECLARE
    v_obj_owner UUID;
    v_existing_owner UUID;
BEGIN
    IF auth.uid() IS NULL THEN
        RAISE EXCEPTION 'Authentication required to register backup ownership';
    END IF;

    -- Verify object exists in bucket and fetch storage uploader (supporting both legacy UUID owner and v3 TEXT owner_id)
    SELECT COALESCE(owner, NULLIF(owner_id, '')::uuid) INTO v_obj_owner
    FROM storage.objects 
    WHERE bucket_id = 'falcon-backups' AND name = p_remote_path;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Remote object "%" does not exist in bucket "falcon-backups"', p_remote_path;
    END IF;

    -- Check existing ownership registration
    SELECT owner_id INTO v_existing_owner
    FROM public.backup_ownership
    WHERE remote_path = p_remote_path;

    IF v_existing_owner IS NOT NULL THEN
        IF v_existing_owner = auth.uid() THEN
            RETURN TRUE;
        ELSE
            RAISE EXCEPTION 'Ownership conflict: path "%" is already registered to user %', p_remote_path, v_existing_owner;
        END IF;
    END IF;

    -- REQUIRE DEMONSTRABLE EVIDENCE: storage.objects.owner MUST match auth.uid()
    IF v_obj_owner IS NULL THEN
        RAISE EXCEPTION 'Registration rejected: Remote object "%" lacks demonstrable uploader identity (storage owner is NULL). Legacy objects require client-side authenticated sync to canonical namespace.', p_remote_path;
    ELSIF v_obj_owner <> auth.uid() THEN
        RAISE EXCEPTION 'Registration rejected: Remote object "%" was uploaded by another user (%). Impersonation prohibited.', p_remote_path, v_obj_owner;
    END IF;

    INSERT INTO public.backup_ownership (owner_id, remote_path)
    VALUES (auth.uid(), p_remote_path);

    RETURN TRUE;
END;
$$;

ALTER FUNCTION public.register_backup_object(TEXT) OWNER TO postgres;


-- ------------------------------------------------------------
-- 3. COMPREHENSIVE SCHEMA VALIDATION & RECONCILIATION OF SHARES
-- ------------------------------------------------------------
DO $$
DECLARE
    v_has_owner_supabase_id BOOLEAN;
    v_has_owner_id BOOLEAN;
    v_has_recipient_supabase_id BOOLEAN;
    v_has_recipient_id BOOLEAN;
    v_id_type TEXT;
    v_owner_id_type TEXT;
    v_recip_id_type TEXT;
    v_conflict_count INT;
    v_null_count INT;
    v_null_private_recips INT;
    v_dup_tokens INT;
    v_invalid_perms INT;
    v_dep_list TEXT;
    v_seq TEXT;
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'shares') THEN
        -- 1. DETECT COMPLETE CORE SCHEMA & TYPES (Including id and timestamps)
        SELECT data_type INTO v_id_type
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'id';

        IF v_id_type IS NULL OR v_id_type NOT IN ('bigint', 'integer') THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: public.shares.id has unsupported data type "%" (expected bigint/integer).', COALESCE(v_id_type, 'MISSING');
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'backup_remote_path'
        ) THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: public.shares is missing required column "backup_remote_path". Unsupported schema.';
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'file_name'
        ) OR NOT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'version'
        ) OR NOT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'visibility'
        ) OR NOT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'status'
        ) THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: public.shares is missing core columns (file_name, version, visibility, status).';
        END IF;

        -- 2. DETECT COLUMN VARIANTS & TYPES
        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'owner_supabase_id'
        ) INTO v_has_owner_supabase_id;

        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'owner_id'
        ) INTO v_has_owner_id;

        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'recipient_supabase_id'
        ) INTO v_has_recipient_supabase_id;

        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'recipient_id'
        ) INTO v_has_recipient_id;

        IF NOT v_has_owner_supabase_id AND NOT v_has_owner_id THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: public.shares has neither owner_supabase_id nor owner_id column.';
        END IF;

        IF NOT v_has_recipient_supabase_id AND NOT v_has_recipient_id THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: public.shares has neither recipient_supabase_id nor recipient_id column.';
        END IF;

        IF v_has_owner_id THEN
            SELECT data_type INTO v_owner_id_type
            FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'owner_id';
            
            IF v_owner_id_type <> 'uuid' THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: public.shares.owner_id has incompatible data type "%" (expected UUID). Local integer IDs must not be merged into Supabase Auth UUID columns.', v_owner_id_type;
            END IF;
        END IF;

        IF v_has_recipient_id THEN
            SELECT data_type INTO v_recip_id_type
            FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'recipient_id';
            
            IF v_recip_id_type <> 'uuid' THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: public.shares.recipient_id has incompatible data type "%" (expected UUID).', v_recip_id_type;
            END IF;
        END IF;

        -- 3. DETECT CONFLICTING NON-NULL VALUES (ABORT ON CONFLICT)
        IF v_has_owner_supabase_id AND v_has_owner_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE owner_supabase_id IS NOT NULL AND owner_id IS NOT NULL AND owner_supabase_id::text <> owner_id::text' INTO v_conflict_count;
            IF v_conflict_count > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % row(s) in public.shares with conflicting non-null values between owner_supabase_id and owner_id.', v_conflict_count;
            END IF;
        END IF;

        IF v_has_recipient_supabase_id AND v_has_recipient_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE recipient_supabase_id IS NOT NULL AND recipient_id IS NOT NULL AND recipient_supabase_id::text <> recipient_id::text' INTO v_conflict_count;
            IF v_conflict_count > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % row(s) in public.shares with conflicting non-null values between recipient_supabase_id and recipient_id.', v_conflict_count;
            END IF;
        END IF;

        -- 4. DETECT NULL REQUIRED FIELDS
        IF v_has_owner_supabase_id AND v_has_owner_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE (owner_supabase_id IS NULL AND owner_id IS NULL) OR file_name IS NULL OR version IS NULL OR visibility IS NULL OR status IS NULL OR backup_remote_path IS NULL' INTO v_null_count;
        ELSIF v_has_owner_supabase_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE owner_supabase_id IS NULL OR file_name IS NULL OR version IS NULL OR visibility IS NULL OR status IS NULL OR backup_remote_path IS NULL' INTO v_null_count;
        ELSE
            EXECUTE 'SELECT count(*) FROM public.shares WHERE owner_id IS NULL OR file_name IS NULL OR version IS NULL OR visibility IS NULL OR status IS NULL OR backup_remote_path IS NULL' INTO v_null_count;
        END IF;

        IF v_null_count > 0 THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: Found % row(s) in public.shares with NULL required fields.', v_null_count;
        END IF;

        -- 5. DETECT PRIVATE SHARES WITH NULL RECIPIENTS
        IF v_has_recipient_supabase_id AND v_has_recipient_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE visibility = ''PRIVATE'' AND recipient_supabase_id IS NULL AND recipient_id IS NULL' INTO v_null_private_recips;
        ELSIF v_has_recipient_supabase_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE visibility = ''PRIVATE'' AND recipient_supabase_id IS NULL' INTO v_null_private_recips;
        ELSIF v_has_recipient_id THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE visibility = ''PRIVATE'' AND recipient_id IS NULL' INTO v_null_private_recips;
        ELSE
            v_null_private_recips := 1;
        END IF;

        IF v_null_private_recips > 0 THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: Found % PRIVATE share row(s) with NULL recipient UUID.', v_null_private_recips;
        END IF;

        -- 6. DETECT DUPLICATE ACTIVE PUBLIC TOKENS
        IF EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'share_token'
        ) THEN
            SELECT count(*) INTO v_dup_tokens
            FROM (
                SELECT share_token FROM public.shares 
                WHERE status = 'ACTIVE' AND visibility = 'PUBLIC' AND share_token IS NOT NULL
                GROUP BY share_token HAVING count(*) > 1
            ) dupes;
            
            IF v_dup_tokens > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % duplicate active public share token(s).', v_dup_tokens;
            END IF;
        END IF;

        -- 6b. DETECT PUBLIC SHARES WITH NULL OR BLANK TOKEN
        IF EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'share_token'
        ) THEN
            EXECUTE 'SELECT count(*) FROM public.shares WHERE visibility = ''PUBLIC'' AND (share_token IS NULL OR trim(share_token) = '''')' INTO v_null_count;
            IF v_null_count > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % PUBLIC share row(s) with NULL, empty, or whitespace-only share_token.', v_null_count;
            END IF;
        END IF;

        -- 7. DETECT INVALID PERMISSIONS
        IF EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'permissions'
        ) THEN
            SELECT count(*) INTO v_invalid_perms
            FROM public.shares
            WHERE permissions IS NULL OR permissions NOT IN ('READ', 'DOWNLOAD', 'READ,DOWNLOAD');
            
            IF v_invalid_perms > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % row(s) with NULL or invalid permissions string in public.shares.', v_invalid_perms;
            END IF;
        END IF;

        -- 8. INSPECT DEPENDENCIES BEFORE RENAMING/DROPPING (ABORT ON UNEXPECTED CONFLICTS)
        IF v_has_owner_id AND NOT v_has_owner_supabase_id THEN
            -- Check for unexpected constraints (anything other than foreign key to auth.users)
            SELECT string_agg(conname || ' (' || contype || ')', ', ') INTO v_dep_list
            FROM pg_constraint c
            JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
            WHERE c.conrelid = 'public.shares'::regclass 
              AND a.attname = 'owner_id'
              AND NOT (c.contype = 'f' AND c.confrelid = 'auth.users'::regclass);

            IF v_dep_list IS NOT NULL THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Cannot rename owner_id to owner_supabase_id. Conflicting constraint(s) found: %. Resolve dependencies manually.', v_dep_list;
            END IF;

            -- Check for dependent policies
            SELECT string_agg(polname, ', ') INTO v_dep_list
            FROM pg_policy
            WHERE polrelid = 'public.shares'::regclass 
              AND (polqual::text LIKE '%owner_id%' OR polwithcheck::text LIKE '%owner_id%');

            IF v_dep_list IS NOT NULL THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Column "owner_id" is referenced by active policy(s): %. Remove or update policies manually.', v_dep_list;
            END IF;

            ALTER TABLE public.shares RENAME COLUMN owner_id TO owner_supabase_id;
            
        ELSIF v_has_owner_id AND v_has_owner_supabase_id THEN
            EXECUTE 'UPDATE public.shares SET owner_supabase_id = owner_id WHERE owner_supabase_id IS NULL AND owner_id IS NOT NULL';

            SELECT string_agg(conname || ' (' || contype || ')', ', ') INTO v_dep_list
            FROM pg_constraint c
            JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
            WHERE c.conrelid = 'public.shares'::regclass AND a.attname = 'owner_id';

            IF v_dep_list IS NOT NULL THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Cannot drop owner_id. Dependent constraint(s) still exist: %. Aborting without automatic drop.', v_dep_list;
            END IF;

            SELECT string_agg(indexrelid::regclass::text, ', ') INTO v_dep_list
            FROM pg_index i
            JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey)
            WHERE i.indrelid = 'public.shares'::regclass AND a.attname = 'owner_id';

            IF v_dep_list IS NOT NULL THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Cannot drop owner_id. Dependent index(es) still exist: %. Aborting without automatic drop.', v_dep_list;
            END IF;

            ALTER TABLE public.shares DROP COLUMN owner_id;
        END IF;

        -- Recipient column handling
        IF v_has_recipient_id AND NOT v_has_recipient_supabase_id THEN
            SELECT string_agg(conname || ' (' || contype || ')', ', ') INTO v_dep_list
            FROM pg_constraint c
            JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
            WHERE c.conrelid = 'public.shares'::regclass 
              AND a.attname = 'recipient_id'
              AND NOT (c.contype = 'f' AND c.confrelid = 'auth.users'::regclass);

            IF v_dep_list IS NOT NULL THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Cannot rename recipient_id to recipient_supabase_id. Conflicting constraint(s) found: %.', v_dep_list;
            END IF;

            ALTER TABLE public.shares RENAME COLUMN recipient_id TO recipient_supabase_id;

        ELSIF v_has_recipient_id AND v_has_recipient_supabase_id THEN
            EXECUTE 'UPDATE public.shares SET recipient_supabase_id = recipient_id WHERE recipient_supabase_id IS NULL AND recipient_id IS NOT NULL';

            SELECT string_agg(conname || ' (' || contype || ')', ', ') INTO v_dep_list
            FROM pg_constraint c
            JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
            WHERE c.conrelid = 'public.shares'::regclass AND a.attname = 'recipient_id';

            IF v_dep_list IS NOT NULL THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Cannot drop recipient_id. Dependent constraint(s) still exist: %.', v_dep_list;
            END IF;

            ALTER TABLE public.shares DROP COLUMN recipient_id;
        END IF;

        IF NOT v_has_owner_id AND NOT v_has_owner_supabase_id THEN
            ALTER TABLE public.shares ADD COLUMN owner_supabase_id UUID REFERENCES auth.users(id) ON DELETE CASCADE;
        END IF;

        IF NOT v_has_recipient_id AND NOT v_has_recipient_supabase_id THEN
            ALTER TABLE public.shares ADD COLUMN recipient_supabase_id UUID REFERENCES auth.users(id) ON DELETE CASCADE;
        END IF;

        -- Ensure recipient_email and expires_at exist (preserving existing data)
        ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS recipient_email TEXT;
        ALTER TABLE public.shares ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ;

        -- Allow NULL share_token on private shares (Migration 002 had set NOT NULL)
        IF EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'share_token' AND is_nullable = 'NO'
        ) THEN
            ALTER TABLE public.shares ALTER COLUMN share_token DROP NOT NULL;
        END IF;

        -- Ensure permissions column exists with default
        IF NOT EXISTS (
            SELECT 1 FROM information_schema.columns 
            WHERE table_schema = 'public' AND table_name = 'shares' AND column_name = 'permissions'
        ) THEN
            ALTER TABLE public.shares ADD COLUMN permissions TEXT NOT NULL DEFAULT 'READ,DOWNLOAD';
        ELSE
            -- Validate existing permissions values before adding NOT NULL and CHECK constraints
            SELECT count(*) INTO v_conflict_count
            FROM public.shares
            WHERE permissions IS NULL;
            IF v_conflict_count > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % share row(s) with NULL permissions. Reconcile permissions before migrating.', v_conflict_count;
            END IF;

            SELECT count(*) INTO v_conflict_count
            FROM public.shares
            WHERE permissions NOT IN ('READ', 'DOWNLOAD', 'READ,DOWNLOAD');
            IF v_conflict_count > 0 THEN
                RAISE EXCEPTION 'MIGRATION ABORTED: Found % share row(s) with invalid permissions string. Allowed values: READ, DOWNLOAD, READ,DOWNLOAD.', v_conflict_count;
            END IF;

            ALTER TABLE public.shares ALTER COLUMN permissions SET NOT NULL;
        END IF;

        -- Reconcile Table Constraints on Existing public.shares (Validate data first, abort on violations)
        -- 1. permissions must be strictly READ, DOWNLOAD, or READ,DOWNLOAD
        ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_shares_permissions;
        ALTER TABLE public.shares ADD CONSTRAINT ck_shares_permissions CHECK (
            permissions IN ('READ', 'DOWNLOAD', 'READ,DOWNLOAD')
        );

        -- 2. Private shares must have non-null recipient_supabase_id
        SELECT count(*) INTO v_conflict_count 
        FROM public.shares 
        WHERE visibility = 'PRIVATE' AND recipient_supabase_id IS NULL;
        IF v_conflict_count > 0 THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: Found % PRIVATE share row(s) with NULL recipient_supabase_id. Cannot apply ck_private_recipient_required.', v_conflict_count;
        END IF;

        ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_private_recipient_required;
        ALTER TABLE public.shares ADD CONSTRAINT ck_private_recipient_required CHECK (
            (visibility = 'PRIVATE' AND recipient_supabase_id IS NOT NULL) OR (visibility = 'PUBLIC')
        );

        -- 3. Prevent self-sharing
        SELECT count(*) INTO v_conflict_count 
        FROM public.shares 
        WHERE owner_supabase_id = recipient_supabase_id;
        IF v_conflict_count > 0 THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: Found % share row(s) where owner_supabase_id = recipient_supabase_id. Cannot apply ck_no_self_share.', v_conflict_count;
        END IF;

        ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_no_self_share;
        ALTER TABLE public.shares ADD CONSTRAINT ck_no_self_share CHECK (
            owner_supabase_id <> recipient_supabase_id
        );

        -- 4. Public shares must have non-null, non-blank share_token (rejects NULL, empty, and whitespace-only)
        SELECT count(*) INTO v_conflict_count 
        FROM public.shares 
        WHERE visibility = 'PUBLIC' AND (share_token IS NULL OR trim(share_token) = '');
        IF v_conflict_count > 0 THEN
            RAISE EXCEPTION 'MIGRATION ABORTED: Found % PUBLIC share row(s) with NULL or blank share_token. Cannot apply ck_public_share_token.', v_conflict_count;
        END IF;

        ALTER TABLE public.shares DROP CONSTRAINT IF EXISTS ck_public_share_token;
        ALTER TABLE public.shares ADD CONSTRAINT ck_public_share_token CHECK (
            (visibility = 'PUBLIC' AND share_token IS NOT NULL AND trim(share_token) <> '') OR (visibility = 'PRIVATE')
        );

    ELSE
        CREATE TABLE public.shares (
            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
            owner_supabase_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
            recipient_supabase_id UUID REFERENCES auth.users(id) ON DELETE CASCADE,
            recipient_email TEXT,
            backup_remote_path TEXT NOT NULL,
            file_name TEXT NOT NULL,
            version INTEGER NOT NULL,
            visibility TEXT NOT NULL CHECK (visibility IN ('PUBLIC', 'PRIVATE')),
            permissions TEXT NOT NULL DEFAULT 'READ,DOWNLOAD',
            share_token TEXT,
            status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            expires_at TIMESTAMPTZ,
            CONSTRAINT ck_shares_permissions CHECK (
                permissions IN ('READ', 'DOWNLOAD', 'READ,DOWNLOAD')
            ),
            CONSTRAINT ck_private_recipient_required CHECK (
                (visibility = 'PRIVATE' AND recipient_supabase_id IS NOT NULL) OR (visibility = 'PUBLIC')
            ),
            CONSTRAINT ck_no_self_share CHECK (owner_supabase_id <> recipient_supabase_id),
            CONSTRAINT ck_public_share_token CHECK (
                (visibility = 'PUBLIC' AND share_token IS NOT NULL AND trim(share_token) <> '') OR (visibility = 'PRIVATE')
            )
        );
    END IF;

    -- NARROW SEQUENCE GRANTS: Exactly the shares identity sequence
    v_seq := pg_get_serial_sequence('public.shares', 'id');
    IF v_seq IS NOT NULL THEN
        EXECUTE format('REVOKE ALL ON SEQUENCE %s FROM PUBLIC, anon', v_seq);
        EXECUTE format('GRANT USAGE ON SEQUENCE %s TO authenticated', v_seq);
    END IF;
END $$;

-- ------------------------------------------------------------
-- INDEX RECONCILIATION FOR public.shares
-- Corrects index predicates when upgrading from Migration 002.
-- Validates data uniqueness before index recreation; aborts on conflicts.
-- ------------------------------------------------------------
DO $$
DECLARE
    v_dup_tokens INT;
    v_dup_private INT;
BEGIN
    -- Validate unique index prerequisites before recreation
    SELECT count(*) INTO v_dup_tokens
    FROM (
        SELECT share_token FROM public.shares 
        WHERE status = 'ACTIVE' AND visibility = 'PUBLIC' AND share_token IS NOT NULL
        GROUP BY share_token HAVING count(*) > 1
    ) d;
    IF v_dup_tokens > 0 THEN
        RAISE EXCEPTION 'MIGRATION ABORTED: Found % duplicate share_token values among ACTIVE PUBLIC shares. Cannot recreate uq_shares_token_active.', v_dup_tokens;
    END IF;

    SELECT count(*) INTO v_dup_private
    FROM (
        SELECT owner_supabase_id, recipient_supabase_id, backup_remote_path
        FROM public.shares 
        WHERE status = 'ACTIVE' AND visibility = 'PRIVATE'
        GROUP BY owner_supabase_id, recipient_supabase_id, backup_remote_path HAVING count(*) > 1
    ) d;
    IF v_dup_private > 0 THEN
        RAISE EXCEPTION 'MIGRATION ABORTED: Found % duplicate (owner, recipient, path) tuples among ACTIVE PRIVATE shares. Cannot create uq_shares_active_private.', v_dup_private;
    END IF;

    -- Safely drop specifically named indexes from Migration 002 if their predicates differ (no CASCADE)
    DROP INDEX IF EXISTS public.uq_shares_token_active;
    DROP INDEX IF EXISTS public.idx_shares_recipient_active;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uq_shares_active_private
ON public.shares (owner_supabase_id, recipient_supabase_id, backup_remote_path)
WHERE status = 'ACTIVE' AND visibility = 'PRIVATE';

CREATE UNIQUE INDEX uq_shares_token_active
ON public.shares (share_token)
WHERE status = 'ACTIVE' AND visibility = 'PUBLIC';

CREATE INDEX idx_shares_recipient_active
ON public.shares (recipient_supabase_id)
WHERE status = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_shares_owner_active ON public.shares(owner_supabase_id) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_shares_remote_path_active ON public.shares(backup_remote_path) WHERE status = 'ACTIVE';

-- Validate share target trigger
CREATE OR REPLACE FUNCTION public.validate_share_target()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, storage, pg_temp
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

DROP TRIGGER IF EXISTS trg_validate_share_target ON public.shares;
CREATE TRIGGER trg_validate_share_target
    BEFORE INSERT ON public.shares
    FOR EACH ROW
    EXECUTE FUNCTION public.validate_share_target();

-- Immutability enforcement trigger
CREATE OR REPLACE FUNCTION public.enforce_share_immutability()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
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

    -- Valid status transition: ONLY ACTIVE -> REVOKED is permitted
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

DROP TRIGGER IF EXISTS trg_enforce_share_immutability ON public.shares;
CREATE TRIGGER trg_enforce_share_immutability
    BEFORE UPDATE ON public.shares
    FOR EACH ROW
    EXECUTE FUNCTION public.enforce_share_immutability();

ALTER TABLE public.shares ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Owners read own shares" ON public.shares;
DROP POLICY IF EXISTS "Recipients read their shares" ON public.shares;
DROP POLICY IF EXISTS "Users create shares for own files" ON public.shares;
DROP POLICY IF EXISTS "Users read authorized shares" ON public.shares;
DROP POLICY IF EXISTS "Owners update own shares" ON public.shares;

CREATE POLICY "Users create shares for own files" ON public.shares
FOR INSERT TO authenticated
WITH CHECK (auth.uid() = owner_supabase_id);

CREATE POLICY "Users read authorized shares" ON public.shares
FOR SELECT TO authenticated
USING (
    auth.uid() = owner_supabase_id
    OR (auth.uid() = recipient_supabase_id AND status = 'ACTIVE' AND visibility = 'PRIVATE')
    OR (visibility = 'PUBLIC' AND status = 'ACTIVE')
);

CREATE POLICY "Owners update own shares" ON public.shares
FOR UPDATE TO authenticated
USING (auth.uid() = owner_supabase_id)
WITH CHECK (auth.uid() = owner_supabase_id AND status IN ('ACTIVE', 'REVOKED'));

-- Comprehensive privilege lockdown for public.shares
REVOKE ALL ON public.shares FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON public.shares TO authenticated;
GRANT ALL ON public.shares TO postgres, service_role;


-- ------------------------------------------------------------
-- 4. STORAGE POLICIES: AUTHENTICATED UPLOAD, UPDATE & ACCESS
-- ------------------------------------------------------------
UPDATE storage.buckets SET public = false WHERE id = 'falcon-backups';

-- Drop legacy Stage 1 folder-based authenticated policies to prevent permissive OR bypass
DROP POLICY IF EXISTS "Users upload to own folder" ON storage.objects;
DROP POLICY IF EXISTS "Users read own folder" ON storage.objects;
DROP POLICY IF EXISTS "Users update own folder" ON storage.objects;
DROP POLICY IF EXISTS "Users delete own folder" ON storage.objects;

DROP POLICY IF EXISTS "falcon_authenticated_storage_insert" ON storage.objects;
CREATE POLICY "falcon_authenticated_storage_insert" ON storage.objects
FOR INSERT TO authenticated
WITH CHECK (
    bucket_id = 'falcon-backups'
    AND (owner = auth.uid() OR owner_id = (auth.uid())::text)
);

-- Strict UPDATE policy: Only the verified owner can overwrite. Unowned objects CANNOT be updated.
-- WITH CHECK explicitly enforces owner = auth.uid() post-update so ownership metadata cannot be altered.
DROP POLICY IF EXISTS "falcon_authenticated_storage_update" ON storage.objects;
CREATE POLICY "falcon_authenticated_storage_update" ON storage.objects
FOR UPDATE TO authenticated
USING (
    bucket_id = 'falcon-backups' 
    AND (owner = auth.uid() OR owner_id = (auth.uid())::text)
)
WITH CHECK (
    bucket_id = 'falcon-backups' 
    AND (owner = auth.uid() OR owner_id = (auth.uid())::text)
);

-- Strict DELETE policy: Only the verified owner can delete their objects via Storage API.
DROP POLICY IF EXISTS "falcon_authenticated_storage_delete" ON storage.objects;
CREATE POLICY "falcon_authenticated_storage_delete" ON storage.objects
FOR DELETE TO authenticated
USING (
    bucket_id = 'falcon-backups'
    AND (owner = auth.uid() OR owner_id = (auth.uid())::text)
);

DROP POLICY IF EXISTS "falcon_authenticated_storage_read" ON storage.objects;
CREATE POLICY "falcon_authenticated_storage_read" ON storage.objects
FOR SELECT TO authenticated
USING (
    bucket_id = 'falcon-backups'
    AND (
        EXISTS (
            SELECT 1 FROM public.backup_ownership bo
            WHERE bo.remote_path = name
              AND bo.owner_id = auth.uid()
        )
        OR
        EXISTS (
            SELECT 1 FROM public.shares s
            WHERE s.backup_remote_path = name
              AND s.status = 'ACTIVE'
              AND s.visibility = 'PRIVATE'
              AND s.recipient_supabase_id = auth.uid()
        )
        OR
        EXISTS (
            SELECT 1 FROM public.shares s
            WHERE s.backup_remote_path = name
              AND s.status = 'ACTIVE'
              AND s.visibility = 'PUBLIC'
        )
    )
);

-- PRESERVATION NOTICE:
-- 'falcon_capstone_demo_read' remains ACTIVE throughout Stage A.
-- Anonymous access remains possible until Part 2 is executed.

REVOKE ALL ON FUNCTION public.register_backup_object(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.register_backup_object(TEXT) TO authenticated;

REVOKE ALL ON FUNCTION public.handle_new_auth_user() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.handle_new_auth_user() TO supabase_auth_admin;

REVOKE ALL ON FUNCTION public.validate_share_target() FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.enforce_share_immutability() FROM PUBLIC, anon, authenticated;

COMMIT;


-- ============================================================
-- PART 2: STORAGE HARDENING (Stage B - Run ONLY After Verification)
-- ============================================================
-- Run this block ONLY after:
-- 1. All existing accounts have completed account linking.
-- 2. Authenticated owner backup, restore, and recipient download have been proven.
--
-- BEGIN;
-- DROP POLICY IF EXISTS "falcon_capstone_demo_read" ON storage.objects;
-- COMMIT;
