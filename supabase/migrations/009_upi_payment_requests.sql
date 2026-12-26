-- Falcon Supabase Migration — 009: UPI Payment Requests & Manual Approval (v8.2)
-- Target: Supabase PostgreSQL (Executed via Supabase SQL Editor by Administrator)
-- Purpose: Server-authoritative UPI payment requests, manual approval, and entitlement sync.

BEGIN;

-- ============================================================
-- 1. PRECONDITION & EXHAUSTIVE SCHEMA VERIFICATION
-- Halts migration safely if required tables/columns/constraints/indexes
-- are missing or incompatible, or if data duplicates exist.
-- Does NOT delete, truncate, or modify any existing records.
-- ============================================================

DO $$
DECLARE
    v_col_type TEXT;
    v_is_nullable TEXT;
    v_is_identity TEXT;
    v_identity_gen TEXT;
    v_count INT;
    v_dup_pending_count INT;
    v_dup_utr_count INT;
BEGIN
    -- ------------------------------------------------------------
    -- A. Verify public.user_entitlements prerequisites
    -- ------------------------------------------------------------
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables 
        WHERE table_schema = 'public' AND table_name = 'user_entitlements'
    ) THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Required table public.user_entitlements does not exist. Apply Migration 002 first.';
    END IF;

    -- Verify columns: supabase_user_id (uuid NOT NULL), email (text NOT NULL),
    -- is_premium (boolean NOT NULL), created_at (timestamptz NOT NULL), updated_at (timestamptz NOT NULL)
    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'supabase_user_id';
    IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column supabase_user_id in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'email';
    IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column email in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'is_premium';
    IF v_col_type IS NULL OR v_col_type <> 'boolean' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column is_premium in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected boolean NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'created_at';
    IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column created_at in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected timestamptz NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
    FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'user_entitlements' AND column_name = 'updated_at';
    IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'NO' THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Column updated_at in public.user_entitlements is missing or incompatible (type=%, nullable=%, expected timestamptz NOT NULL).', v_col_type, v_is_nullable;
    END IF;

    -- Verify exact single-column, non-deferrable, validated unique constraint on user_entitlements(supabase_user_id)
    SELECT count(*) INTO v_count
    FROM pg_catalog.pg_constraint con
    JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
    JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
    WHERE nsp.nspname = 'public'
      AND rel.relname = 'user_entitlements'
      AND con.contype IN ('u', 'p')
      AND con.condeferrable = false
      AND con.convalidated = true
      AND (
          SELECT array_agg(att.attname::text ORDER BY k.n)
          FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
          JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
      ) = ARRAY['supabase_user_id'];
    IF v_count = 0 THEN
        RAISE EXCEPTION 'MIGRATION HALTED: Exact single-column non-deferrable unique constraint on public.user_entitlements(supabase_user_id) is missing. Cannot support ON CONFLICT (supabase_user_id).';
    END IF;

    -- ------------------------------------------------------------
    -- B. Verify existing public.payment_requests if present
    -- ------------------------------------------------------------
    IF EXISTS (
        SELECT 1 FROM information_schema.tables 
        WHERE table_schema = 'public' AND table_name = 'payment_requests'
    ) THEN
        -- 1. id: bigint NOT NULL GENERATED ALWAYS AS IDENTITY
        SELECT data_type, is_nullable, is_identity, identity_generation 
        INTO v_col_type, v_is_nullable, v_is_identity, v_identity_gen
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'id';
        IF v_col_type IS NULL OR v_col_type <> 'bigint' OR v_is_nullable <> 'NO' 
           OR v_is_identity <> 'YES' OR v_identity_gen <> 'ALWAYS' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column id in public.payment_requests is missing or incompatible (type=%, nullable=%, identity=%, gen=%, expected bigint NOT NULL GENERATED ALWAYS AS IDENTITY).', v_col_type, v_is_nullable, v_is_identity, v_identity_gen;
        END IF;

        -- 2. user_id: uuid NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'user_id';
        IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column user_id in public.payment_requests is missing or incompatible (type=%, nullable=%, expected uuid NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 3. utr: text NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'utr';
        IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column utr in public.payment_requests is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 4. amount: numeric NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'amount';
        IF v_col_type IS NULL OR v_col_type <> 'numeric' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column amount in public.payment_requests is missing or incompatible (type=%, nullable=%, expected numeric NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 5. currency: text NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'currency';
        IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column currency in public.payment_requests is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 6. status: text NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'status';
        IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column status in public.payment_requests is missing or incompatible (type=%, nullable=%, expected text NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 7. notes: text nullable
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'notes';
        IF v_col_type IS NULL OR v_col_type <> 'text' OR v_is_nullable <> 'YES' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column notes in public.payment_requests is missing or incompatible (type=%, nullable=%, expected text nullable).', v_col_type, v_is_nullable;
        END IF;

        -- 8. reviewed_by: uuid nullable
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'reviewed_by';
        IF v_col_type IS NULL OR v_col_type <> 'uuid' OR v_is_nullable <> 'YES' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column reviewed_by in public.payment_requests is missing or incompatible (type=%, nullable=%, expected uuid nullable).', v_col_type, v_is_nullable;
        END IF;

        -- 9. reviewed_at: timestamptz nullable
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'reviewed_at';
        IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'YES' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column reviewed_at in public.payment_requests is missing or incompatible (type=%, nullable=%, expected timestamptz nullable).', v_col_type, v_is_nullable;
        END IF;

        -- 10. created_at: timestamptz NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'created_at';
        IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column created_at in public.payment_requests is missing or incompatible (type=%, nullable=%, expected timestamptz NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- 11. updated_at: timestamptz NOT NULL
        SELECT data_type, is_nullable INTO v_col_type, v_is_nullable
        FROM information_schema.columns 
        WHERE table_schema = 'public' AND table_name = 'payment_requests' AND column_name = 'updated_at';
        IF v_col_type IS NULL OR v_col_type <> 'timestamp with time zone' OR v_is_nullable <> 'NO' THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Column updated_at in public.payment_requests is missing or incompatible (type=%, nullable=%, expected timestamptz NOT NULL).', v_col_type, v_is_nullable;
        END IF;

        -- Verify Primary Key on exactly (id) (non-deferrable)
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'payment_requests'
          AND con.contype = 'p'
          AND con.condeferrable = false
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['id'];
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Primary key on public.payment_requests is missing or not exactly on column (id) or is deferrable.';
        END IF;

        -- Verify Foreign Key on user_id referencing auth.users(id) with ON DELETE CASCADE (confdeltype = 'c', validated, non-deferrable)
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        JOIN pg_catalog.pg_class frel ON frel.oid = con.confrelid
        JOIN pg_catalog.pg_namespace fnsp ON fnsp.oid = frel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'payment_requests'
          AND con.contype = 'f'
          AND con.confdeltype = 'c'
          AND con.convalidated = true
          AND con.condeferrable = false
          AND fnsp.nspname = 'auth'
          AND frel.relname = 'users'
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['user_id']
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.confkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.confrelid AND att.attnum = k.attnum
          ) = ARRAY['id'];
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Foreign key on public.payment_requests(user_id) referencing auth.users(id) with ON DELETE CASCADE is missing, unvalidated, or deferrable.';
        END IF;

        -- Verify Foreign Key on reviewed_by referencing auth.users(id) (confdeltype = 'a', validated, non-deferrable)
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        JOIN pg_catalog.pg_class frel ON frel.oid = con.confrelid
        JOIN pg_catalog.pg_namespace fnsp ON fnsp.oid = frel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'payment_requests'
          AND con.contype = 'f'
          AND con.confdeltype = 'a'
          AND con.convalidated = true
          AND con.condeferrable = false
          AND fnsp.nspname = 'auth'
          AND frel.relname = 'users'
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['reviewed_by']
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.confkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.confrelid AND att.attnum = k.attnum
          ) = ARRAY['id'];
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Foreign key on public.payment_requests(reviewed_by) referencing auth.users(id) is missing, unvalidated, or deferrable.';
        END IF;

        -- Verify exact single-column non-deferrable Unique Constraint on (utr)
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public'
          AND rel.relname = 'payment_requests'
          AND con.contype = 'u'
          AND con.condeferrable = false
          AND (
              SELECT array_agg(att.attname::text ORDER BY k.n)
              FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, n)
              JOIN pg_catalog.pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum
          ) = ARRAY['utr'];
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Exact single-column non-deferrable unique constraint on public.payment_requests(utr) is missing.';
        END IF;

        -- Verify validated CHECK constraints
        -- 1. status check: CHECK ((status = ANY (ARRAY['PENDING'::text, 'APPROVED'::text, 'REJECTED'::text])))
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public' AND rel.relname = 'payment_requests' 
          AND con.contype = 'c' AND con.convalidated = true
          AND pg_catalog.pg_get_constraintdef(con.oid) = 'CHECK ((status = ANY (ARRAY[''PENDING''::text, ''APPROVED''::text, ''REJECTED''::text])))';
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Validated CHECK constraint on status IN (PENDING, APPROVED, REJECTED) is missing or incompatible on public.payment_requests.';
        END IF;

        -- 2. utr format check: CHECK ((utr ~ '^[0-9]{12}$'::text))
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public' AND rel.relname = 'payment_requests' 
          AND con.contype = 'c' AND con.convalidated = true
          AND pg_catalog.pg_get_constraintdef(con.oid) = 'CHECK ((utr ~ ''^[0-9]{12}$''::text))';
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Validated CHECK constraint on utr format (12 numeric digits) is missing or incompatible on public.payment_requests.';
        END IF;

        -- 3. amount check: CHECK ((amount = 49.00))
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public' AND rel.relname = 'payment_requests' 
          AND con.contype = 'c' AND con.convalidated = true
          AND pg_catalog.pg_get_constraintdef(con.oid) = 'CHECK ((amount = 49.00))';
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Validated CHECK constraint on amount = 49.00 is missing or incompatible on public.payment_requests.';
        END IF;

        -- 4. currency check: CHECK ((currency = 'INR'::text))
        SELECT count(*) INTO v_count
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
        JOIN pg_catalog.pg_namespace nsp ON nsp.oid = rel.relnamespace
        WHERE nsp.nspname = 'public' AND rel.relname = 'payment_requests' 
          AND con.contype = 'c' AND con.convalidated = true
          AND pg_catalog.pg_get_constraintdef(con.oid) = 'CHECK ((currency = ''INR''::text))';
        IF v_count = 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: Validated CHECK constraint on currency = ''INR'' is missing or incompatible on public.payment_requests.';
        END IF;

        -- Verify existing indexes (reject incompatible same-name indexes)
        -- Checks: access method ('btree'), indnatts = 1, indnkeyatts = 1 (no INCLUDE), indexprs IS NULL (no expressions),
        -- indisunique, indisvalid, indisready, indpred, and exact column key array.
        -- 1. idx_payment_requests_user_id: non-unique btree on (user_id), predicate null, valid, ready
        IF EXISTS (SELECT 1 FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname = 'idx_payment_requests_user_id') THEN
            SELECT count(*) INTO v_count
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
            JOIN pg_catalog.pg_am am ON am.oid = c.relam
            WHERE n.nspname = 'public' AND c.relname = 'idx_payment_requests_user_id' AND tc.relname = 'payment_requests'
              AND am.amname = 'btree' AND i.indnatts = 1 AND i.indnkeyatts = 1 AND i.indexprs IS NULL
              AND i.indisunique = false AND i.indisvalid = true AND i.indisready = true AND i.indpred IS NULL
              AND (
                  SELECT array_agg(att.attname::text ORDER BY k.n)
                  FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
                  JOIN pg_catalog.pg_attribute att ON att.attrelid = i.indrelid AND att.attnum = k.attnum
              ) = ARRAY['user_id'];
            IF v_count = 0 THEN
                RAISE EXCEPTION 'MIGRATION HALTED: Incompatible same-name index idx_payment_requests_user_id exists on public.payment_requests.';
            END IF;
        END IF;

        -- 2. idx_payment_requests_status: non-unique btree on (status), predicate null, valid, ready
        IF EXISTS (SELECT 1 FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname = 'idx_payment_requests_status') THEN
            SELECT count(*) INTO v_count
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
            JOIN pg_catalog.pg_am am ON am.oid = c.relam
            WHERE n.nspname = 'public' AND c.relname = 'idx_payment_requests_status' AND tc.relname = 'payment_requests'
              AND am.amname = 'btree' AND i.indnatts = 1 AND i.indnkeyatts = 1 AND i.indexprs IS NULL
              AND i.indisunique = false AND i.indisvalid = true AND i.indisready = true AND i.indpred IS NULL
              AND (
                  SELECT array_agg(att.attname::text ORDER BY k.n)
                  FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
                  JOIN pg_catalog.pg_attribute att ON att.attrelid = i.indrelid AND att.attnum = k.attnum
              ) = ARRAY['status'];
            IF v_count = 0 THEN
                RAISE EXCEPTION 'MIGRATION HALTED: Incompatible same-name index idx_payment_requests_status exists on public.payment_requests.';
            END IF;
        END IF;

        -- 3. uq_payment_requests_pending_user: unique btree on (user_id), predicate (status = 'PENDING'::text), valid, ready
        IF EXISTS (SELECT 1 FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname = 'uq_payment_requests_pending_user') THEN
            SELECT count(*) INTO v_count
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_catalog.pg_class tc ON tc.oid = i.indrelid
            JOIN pg_catalog.pg_am am ON am.oid = c.relam
            WHERE n.nspname = 'public' AND c.relname = 'uq_payment_requests_pending_user' AND tc.relname = 'payment_requests'
              AND am.amname = 'btree' AND i.indnatts = 1 AND i.indnkeyatts = 1 AND i.indexprs IS NULL
              AND i.indisunique = true AND i.indisvalid = true AND i.indisready = true
              AND pg_catalog.pg_get_expr(i.indpred, i.indrelid) = '(status = ''PENDING''::text)'
              AND (
                  SELECT array_agg(att.attname::text ORDER BY k.n)
                  FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, n)
                  JOIN pg_catalog.pg_attribute att ON att.attrelid = i.indrelid AND att.attnum = k.attnum
              ) = ARRAY['user_id'];
            IF v_count = 0 THEN
                RAISE EXCEPTION 'MIGRATION HALTED: Incompatible same-name index uq_payment_requests_pending_user exists on public.payment_requests.';
            END IF;
        END IF;

        -- Check duplicate pending requests per user
        SELECT count(*) INTO v_dup_pending_count
        FROM (SELECT user_id FROM public.payment_requests WHERE status = 'PENDING' GROUP BY user_id HAVING count(*) > 1) dups;
        IF v_dup_pending_count > 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: % user(s) have duplicate PENDING payment requests. Manual data reconciliation required before creating partial unique index.', v_dup_pending_count;
        END IF;

        -- Check duplicate UTRs across all records
        SELECT count(*) INTO v_dup_utr_count
        FROM (SELECT utr FROM public.payment_requests GROUP BY utr HAVING count(*) > 1) dups;
        IF v_dup_utr_count > 0 THEN
            RAISE EXCEPTION 'MIGRATION HALTED: % duplicate UTR(s) exist in public.payment_requests. Unique constraint uq_payment_requests_utr cannot be added.', v_dup_utr_count;
        END IF;
    END IF;
END $$;

-- ============================================================
-- 2. PAYMENT REQUESTS TABLE
-- ============================================================

CREATE TABLE IF NOT EXISTS public.payment_requests (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    utr TEXT NOT NULL,
    amount NUMERIC(10, 2) NOT NULL DEFAULT 49.00,
    currency TEXT NOT NULL DEFAULT 'INR',
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    notes TEXT,
    reviewed_by UUID REFERENCES auth.users(id),
    reviewed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    CONSTRAINT uq_payment_requests_utr UNIQUE (utr),
    CONSTRAINT chk_payment_requests_utr_format CHECK (utr ~ '^[0-9]{12}$'),
    CONSTRAINT chk_payment_requests_amount CHECK (amount = 49.00),
    CONSTRAINT chk_payment_requests_currency CHECK (currency = 'INR')
);

CREATE INDEX IF NOT EXISTS idx_payment_requests_user_id
    ON public.payment_requests(user_id);

CREATE INDEX IF NOT EXISTS idx_payment_requests_status
    ON public.payment_requests(status);

-- Partial Unique Index: Atomically restricts users to at most ONE pending request.
-- Prevents concurrent race conditions across transactions even with different UTRs.
CREATE UNIQUE INDEX IF NOT EXISTS uq_payment_requests_pending_user
    ON public.payment_requests(user_id)
    WHERE status = 'PENDING';

-- ============================================================
-- 3. TABLE PRIVILEGES & RLS (Zero direct table access for client roles)
-- ============================================================

-- Revoke all direct client privileges
REVOKE ALL ON TABLE public.payment_requests FROM PUBLIC, anon, authenticated;
GRANT ALL ON TABLE public.payment_requests TO postgres, service_role;

-- Enable RLS as default-deny defense-in-depth; drop dead client policies
ALTER TABLE public.payment_requests ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS payment_requests_select_policy ON public.payment_requests;

-- Preserve the deployed Migration 002 entitlement grants and RLS policies.
-- Falcon's sharing checks and older clients rely on the existing own-row SELECT.

-- ============================================================
-- 4. STORED PROCEDURE: submit_payment_request(text)
-- ============================================================

CREATE OR REPLACE FUNCTION public.submit_payment_request(p_utr text)
RETURNS json
LANGUAGE plpgsql
VOLATILE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user_id uuid;
    v_clean_utr text;
    v_req_id bigint;
    v_created_at timestamptz;
BEGIN
    v_user_id := auth.uid();
    IF v_user_id IS NULL THEN
        RAISE EXCEPTION 'Authentication required'
            USING ERRCODE = '42501', DETAIL = 'AUTH_REQUIRED';
    END IF;

    -- Concurrency Protection: Serialize concurrent submissions by the same user
    PERFORM pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext(v_user_id::text));

    v_clean_utr := pg_catalog.btrim(p_utr);
    IF v_clean_utr IS NULL OR v_clean_utr !~ '^[0-9]{12}$' THEN
        RAISE EXCEPTION 'Invalid UTR format: must be exactly 12 numeric digits'
            USING ERRCODE = '22023', DETAIL = 'INVALID_UTR_FORMAT';
    END IF;

    -- Recheck conditions under held advisory lock (lock acquisition order: advisory lock first):
    -- 1. Check if user is already Premium in user_entitlements
    IF EXISTS (
        SELECT 1 FROM public.user_entitlements
        WHERE supabase_user_id = v_user_id AND is_premium = true
    ) THEN
        RAISE EXCEPTION 'User already has an active Premium entitlement'
            USING ERRCODE = '22000', DETAIL = 'ALREADY_PREMIUM';
    END IF;

    -- 2. Check if user already has an APPROVED payment request
    IF EXISTS (
        SELECT 1 FROM public.payment_requests
        WHERE user_id = v_user_id AND status = 'APPROVED'
    ) THEN
        RAISE EXCEPTION 'User already has an approved payment request'
            USING ERRCODE = '22000', DETAIL = 'ALREADY_PREMIUM';
    END IF;

    -- 3. Check if user already has a pending payment request
    IF EXISTS (
        SELECT 1 FROM public.payment_requests
        WHERE user_id = v_user_id AND status = 'PENDING'
    ) THEN
        RAISE EXCEPTION 'A payment request is already pending verification'
            USING ERRCODE = '23505', DETAIL = 'ALREADY_PENDING';
    END IF;

    -- Check if this specific UTR has ever been submitted (pending, approved, or rejected)
    IF EXISTS (
        SELECT 1 FROM public.payment_requests
        WHERE utr = v_clean_utr
    ) THEN
        RAISE EXCEPTION 'This UTR has already been submitted and cannot be reused'
            USING ERRCODE = '23505', DETAIL = 'DUPLICATE_UTR';
    END IF;

    v_created_at := pg_catalog.clock_timestamp();

    INSERT INTO public.payment_requests (
        user_id,
        utr,
        amount,
        currency,
        status,
        created_at,
        updated_at
    ) VALUES (
        v_user_id,
        v_clean_utr,
        49.00,
        'INR',
        'PENDING',
        v_created_at,
        v_created_at
    )
    RETURNING id INTO v_req_id;

    -- Format explicitly in UTC before appending Z
    RETURN pg_catalog.json_build_object(
        'success', true,
        'request_id', v_req_id,
        'status', 'PENDING',
        'amount', 49.00,
        'currency', 'INR',
        'submitted_at', pg_catalog.to_char(v_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')
    );
END;
$$;

-- ============================================================
-- 5. STORED PROCEDURE: get_my_payment_status()
-- Deterministic selection: ORDER BY created_at DESC, id DESC LIMIT 1
-- Compatibility for grandfathered/admin Premium without payment_requests:
-- Returns status='APPROVED' with is_premium=true and null payment details.
-- ============================================================

CREATE OR REPLACE FUNCTION public.get_my_payment_status()
RETURNS json
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user_id uuid;
    v_is_premium boolean := false;
    v_status text := NULL;
    v_submitted_at timestamptz;
    v_amount numeric(10, 2);
    v_currency text;
    v_notes text;
BEGIN
    v_user_id := auth.uid();
    IF v_user_id IS NULL THEN
        RAISE EXCEPTION 'Authentication required'
            USING ERRCODE = '42501', DETAIL = 'AUTH_REQUIRED';
    END IF;

    -- Authoritative entitlement check
    SELECT is_premium INTO v_is_premium
    FROM public.user_entitlements
    WHERE supabase_user_id = v_user_id;

    IF v_is_premium IS NULL THEN
        v_is_premium := false;
    END IF;

    -- Deterministic latest payment request selection
    SELECT status, created_at, amount, currency, notes
    INTO v_status, v_submitted_at, v_amount, v_currency, v_notes
    FROM public.payment_requests
    WHERE user_id = v_user_id
    ORDER BY created_at DESC, id DESC
    LIMIT 1;

    -- Entitlement Precedence & Grandfathered Entitlement Resolution:
    -- If user is authoritative Premium in user_entitlements:
    IF v_is_premium THEN
        IF v_status IS DISTINCT FROM 'APPROVED' THEN
            -- User is Premium, but payment request is either NULL, PENDING, or REJECTED.
            -- Authoritative entitlement takes absolute precedence over payment records.
            -- Report APPROVED with strictly NULL payment details (Grandfathered/Administrative entitlement).
            v_status := 'APPROVED';
            v_submitted_at := NULL;
            v_amount := NULL;
            v_currency := NULL;
            v_notes := NULL;
        END IF;
        -- If v_status = 'APPROVED', we return the actual payment request details (payment-backed).
    ELSE
        -- Non-premium user:
        IF v_status IS NULL THEN
            v_status := 'NO_REQUEST';
        END IF;
    END IF;

    RETURN pg_catalog.json_build_object(
        'status', v_status,
        'is_premium', v_is_premium,
        'submitted_at', CASE 
            WHEN v_submitted_at IS NOT NULL 
            THEN pg_catalog.to_char(v_submitted_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')
            ELSE NULL 
        END,
        'amount', v_amount,
        'currency', v_currency,
        'notes', v_notes
    );
END;
$$;

-- ============================================================
-- 6. ADMIN STORED PROCEDURE: approve_upi_payment(bigint, text)
-- Execution restricted strictly to postgres superuser.
-- Mandatory admin notes required.
-- ============================================================

CREATE OR REPLACE FUNCTION public.approve_upi_payment(
    p_request_id bigint,
    p_notes text
)
RETURNS json
LANGUAGE plpgsql
VOLATILE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_admin_id uuid;
    v_user_id uuid;
    v_current_status text;
    v_email text;
    v_now timestamptz;
    v_clean_notes text;
BEGIN
    -- Mandatory administrator notes validation
    v_clean_notes := pg_catalog.btrim(p_notes);
    IF v_clean_notes IS NULL OR v_clean_notes = '' THEN
        RAISE EXCEPTION 'Administrator notes are mandatory for payment approval. Specify reviewer identity and verification reference.'
            USING ERRCODE = '22023', DETAIL = 'MANDATORY_NOTES_REQUIRED';
    END IF;

    -- Note: auth.uid() evaluates to NULL when executed via Supabase SQL Editor as postgres.
    -- reviewed_by is nullable and records NULL accordingly. Identity is never invented.
    v_admin_id := auth.uid();
    v_now := pg_catalog.clock_timestamp();

    -- Find target user_id first without row-locking to establish consistent lock acquisition order
    SELECT user_id INTO v_user_id
    FROM public.payment_requests
    WHERE id = p_request_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Payment request id % not found', p_request_id
            USING ERRCODE = 'P0002', DETAIL = 'REQUEST_NOT_FOUND';
    END IF;

    -- Concurrency Protection: Strict lock acquisition order.
    -- Always acquire per-user advisory lock FIRST (same lock as submit_payment_request).
    PERFORM pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext(v_user_id::text));

    -- Now acquire exclusive row lock on payment_requests
    SELECT status INTO v_current_status
    FROM public.payment_requests
    WHERE id = p_request_id
    FOR UPDATE;

    -- The request may have been deleted between the initial lookup and the row lock.
    IF v_current_status IS DISTINCT FROM 'PENDING' THEN
        RAISE EXCEPTION 'Cannot approve payment request id %: status is % (only PENDING requests can be approved)',
            p_request_id, v_current_status
            USING ERRCODE = '22000', DETAIL = 'NOT_PENDING';
    END IF;

    UPDATE public.payment_requests
    SET status = 'APPROVED',
        notes = v_clean_notes,
        reviewed_by = v_admin_id,
        reviewed_at = v_now,
        updated_at = v_now
    WHERE id = p_request_id;

    SELECT email INTO v_email
    FROM auth.users
    WHERE id = v_user_id;

    -- Upsert entitlement backed by verified unique constraint uq_user_entitlements_supabase_id
    INSERT INTO public.user_entitlements (
        supabase_user_id,
        email,
        is_premium,
        created_at,
        updated_at
    ) VALUES (
        v_user_id,
        COALESCE(v_email, ''),
        true,
        v_now,
        v_now
    )
    ON CONFLICT (supabase_user_id)
    DO UPDATE SET
        is_premium = true,
        updated_at = v_now;

    RETURN pg_catalog.json_build_object(
        'success', true,
        'request_id', p_request_id,
        'user_id', v_user_id,
        'status', 'APPROVED',
        'reviewed_at', pg_catalog.to_char(v_now AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')
    );
END;
$$;

-- ============================================================
-- 7. ADMIN STORED PROCEDURE: reject_upi_payment(bigint, text)
-- Execution restricted strictly to postgres superuser.
-- Mandatory admin notes required.
-- ============================================================

CREATE OR REPLACE FUNCTION public.reject_upi_payment(
    p_request_id bigint,
    p_notes text
)
RETURNS json
LANGUAGE plpgsql
VOLATILE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_admin_id uuid;
    v_user_id uuid;
    v_current_status text;
    v_now timestamptz;
    v_clean_notes text;
BEGIN
    -- Mandatory administrator notes validation
    v_clean_notes := pg_catalog.btrim(p_notes);
    IF v_clean_notes IS NULL OR v_clean_notes = '' THEN
        RAISE EXCEPTION 'Administrator notes are mandatory for payment rejection. Specify reason for rejection.'
            USING ERRCODE = '22023', DETAIL = 'MANDATORY_NOTES_REQUIRED';
    END IF;

    v_admin_id := auth.uid();
    v_now := pg_catalog.clock_timestamp();

    -- Find target user_id first without row-locking to establish consistent lock acquisition order
    SELECT user_id INTO v_user_id
    FROM public.payment_requests
    WHERE id = p_request_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Payment request id % not found', p_request_id
            USING ERRCODE = 'P0002', DETAIL = 'REQUEST_NOT_FOUND';
    END IF;

    -- Concurrency Protection: Strict lock acquisition order.
    -- Always acquire per-user advisory lock FIRST (same lock as submit_payment_request).
    PERFORM pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext(v_user_id::text));

    -- Now acquire exclusive row lock on payment_requests
    SELECT status INTO v_current_status
    FROM public.payment_requests
    WHERE id = p_request_id
    FOR UPDATE;

    -- The request may have been deleted between the initial lookup and the row lock.
    IF v_current_status IS DISTINCT FROM 'PENDING' THEN
        RAISE EXCEPTION 'Cannot reject payment request id %: status is % (only PENDING requests can be rejected)',
            p_request_id, v_current_status
            USING ERRCODE = '22000', DETAIL = 'NOT_PENDING';
    END IF;

    UPDATE public.payment_requests
    SET status = 'REJECTED',
        notes = v_clean_notes,
        reviewed_by = v_admin_id,
        reviewed_at = v_now,
        updated_at = v_now
    WHERE id = p_request_id;

    RETURN pg_catalog.json_build_object(
        'success', true,
        'request_id', p_request_id,
        'user_id', v_user_id,
        'status', 'REJECTED',
        'reviewed_at', pg_catalog.to_char(v_now AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')
    );
END;
$$;

-- ============================================================
-- 8. FUNCTION PERMISSIONS & PRIVILEGES
-- ============================================================

-- Revoke default public/anon/service_role execution on user RPCs
REVOKE ALL ON FUNCTION public.submit_payment_request(text) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.get_my_payment_status() FROM PUBLIC, anon, service_role;

-- Grant execution strictly to authenticated role for user RPCs
GRANT EXECUTE ON FUNCTION public.submit_payment_request(text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.get_my_payment_status() TO authenticated;

-- Administrator RPCs: Revoked from all roles (including service_role); granted strictly to postgres
REVOKE ALL ON FUNCTION public.approve_upi_payment(bigint, text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.reject_upi_payment(bigint, text) FROM PUBLIC, anon, authenticated, service_role;

GRANT EXECUTE ON FUNCTION public.approve_upi_payment(bigint, text) TO postgres;
GRANT EXECUTE ON FUNCTION public.reject_upi_payment(bigint, text) TO postgres;

COMMIT;
