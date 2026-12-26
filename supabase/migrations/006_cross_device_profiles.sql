-- ============================================================================
-- Migration 006: Hardened Profile Privacy & Recipient Discovery
-- Target Sandbox: zchiurrodjewnqmulbkb
-- ============================================================================

BEGIN;

-- ----------------------------------------------------------------------------
-- 1. Close Privacy Hole: Drop the permissive "read all profiles" policy
-- ----------------------------------------------------------------------------
DROP POLICY IF EXISTS "Authenticated users can read all profiles" ON public.profiles;

-- ----------------------------------------------------------------------------
-- 2. Restrict Profile Read Policy: Self OR Active Private Counterparty
-- ----------------------------------------------------------------------------
DROP POLICY IF EXISTS "profiles_select_self_or_counterparty" ON public.profiles;
CREATE POLICY "profiles_select_self_or_counterparty" ON public.profiles
FOR SELECT TO authenticated
USING (
    -- User can always read their own profile
    auth.uid() = id
    OR
    -- Counterparties can view each other ONLY if connected by an ACTIVE, PRIVATE, unexpired share
    EXISTS (
        SELECT 1 FROM public.shares s
        WHERE (
            (s.owner_supabase_id = auth.uid() AND s.recipient_supabase_id = public.profiles.id)
            OR
            (s.recipient_supabase_id = auth.uid() AND s.owner_supabase_id = public.profiles.id)
        )
        AND (s.expires_at IS NULL OR s.expires_at > pg_catalog.now())
        AND s.status = 'ACTIVE'
        AND s.visibility = 'PRIVATE'
    )
);

-- ----------------------------------------------------------------------------
-- 3. Least-Privilege Recipient Discovery Function
--    - SECURITY DEFINER with pinned empty search_path
--    - Fully schema-qualified objects
--    - Excludes self (auth.uid()) in both email and username lookup routes
--    - Never returns email or multiple candidates
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.find_recipient_identity(lookup_term text)
RETURNS TABLE (recipient_id uuid, recipient_username text)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_clean text := pg_catalog.lower(pg_catalog.btrim(lookup_term));
    v_caller uuid := auth.uid();
BEGIN
    -- Reject unauthenticated invocations immediately
    IF v_caller IS NULL THEN
        RETURN;
    END IF;

    -- Validate input length
    IF pg_catalog.char_length(v_clean) < 3 OR pg_catalog.char_length(v_clean) > 254 THEN
        RETURN;
    END IF;

    IF v_clean LIKE '%@%' THEN
        -- Email Branch:
        -- 1. Match lower(email)
        -- 2. Exclude the caller (cannot share with yourself)
        -- 3. Require verified email and active user account
        RETURN QUERY
        SELECT u.id, p.username
        FROM auth.users u
        JOIN public.profiles p ON p.id = u.id
        WHERE pg_catalog.lower(u.email) = v_clean
          AND u.id <> v_caller
          AND u.email_confirmed_at IS NOT NULL
          AND u.deleted_at IS NULL
        LIMIT 1;
    ELSE
        -- Username Branch:
        -- 1. Match lower(username) case-insensitively
        -- 2. Exclude the caller
        -- 3. Require active user account
        RETURN QUERY
        SELECT p.id, p.username
        FROM public.profiles p
        JOIN auth.users u ON u.id = p.id
        WHERE pg_catalog.lower(p.username) = v_clean
          AND p.id <> v_caller
          AND u.deleted_at IS NULL
        LIMIT 1;
    END IF;
END;
$$;

-- ----------------------------------------------------------------------------
-- 4. Explicit Function Privilege Grants & Revocations
-- ----------------------------------------------------------------------------
REVOKE ALL ON FUNCTION public.find_recipient_identity(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.find_recipient_identity(text) FROM anon;
GRANT EXECUTE ON FUNCTION public.find_recipient_identity(text) TO authenticated;

COMMIT;
