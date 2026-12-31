-- fuzzystrmatch gives levenshtein(). It is a trusted extension since PostgreSQL 13.
CREATE EXTENSION IF NOT EXISTS fuzzystrmatch;

-- Records that must be read from HCM and compared.
CREATE TABLE pending_check (
    tenant_id  varchar(256) NOT NULL,
    child_ref  varchar(64)  NOT NULL,
    due_at     timestamptz  NOT NULL,
    attempts   int          NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, child_ref)
);
CREATE INDEX idx_pending_check_due ON pending_check (due_at);

-- Holds personal data. It can be deleted and built again from HCM.
CREATE TABLE matching_record (
    tenant_id       varchar(256) NOT NULL,
    child_ref       varchar(64)  NOT NULL,
    project_id      varchar(64)  NOT NULL,
    project_path    text         NOT NULL,
    beneficiary_ref varchar(64)  NOT NULL,
    household_ref   varchar(64)  NOT NULL,
    locality        varchar(256) NOT NULL,
    name_clean      text         NOT NULL,
    name_key        text         NOT NULL,
    birth_date      date,
    gender          varchar(32),
    registered_at   bigint       NOT NULL,
    dormant         boolean      NOT NULL DEFAULT false,
    PRIMARY KEY (tenant_id, child_ref, project_id)
);
CREATE INDEX idx_matching_record_block ON matching_record (tenant_id, project_id, locality, birth_date);
CREATE INDEX idx_matching_record_beneficiary ON matching_record (tenant_id, beneficiary_ref);

CREATE TABLE link (
    id            uuid PRIMARY KEY,
    tenant_id     varchar(256) NOT NULL,
    project_id    varchar(64)  NOT NULL,
    project_path  text         NOT NULL,
    keep_ref      varchar(64)  NOT NULL,
    duplicate_ref varchar(64)  NOT NULL,
    score         numeric(4,3) NOT NULL,
    status        varchar(16)  NOT NULL
        CHECK (status IN ('PROPOSED','REJECTED','MERGING','MERGED','UNDOING','UNDONE','BLOCKED')),
    reason        text,
    double_dose   boolean      NOT NULL DEFAULT false,
    attempts      int          NOT NULL DEFAULT 0,
    next_try_at   timestamptz,
    created_at    timestamptz  NOT NULL DEFAULT now(),
    updated_at    timestamptz  NOT NULL DEFAULT now(),
    CHECK (keep_ref <> duplicate_ref)
);
-- A pair is proposed once. A rejected pair does not come back.
CREATE UNIQUE INDEX uq_link_pair ON link
    (tenant_id, project_id, least(keep_ref, duplicate_ref), greatest(keep_ref, duplicate_ref));
-- A record can be merged into one record only.
CREATE UNIQUE INDEX uq_link_one_target ON link (tenant_id, project_id, duplicate_ref)
    WHERE status IN ('MERGING','MERGED','UNDOING');
CREATE INDEX idx_link_work ON link (next_try_at) WHERE status IN ('MERGING','UNDOING');
CREATE INDEX idx_link_review ON link (tenant_id, status, created_at);

CREATE TABLE decision (
    id         bigserial PRIMARY KEY,
    link_id    uuid        NOT NULL REFERENCES link (id),
    action     varchar(16) NOT NULL,
    user_uuid  varchar(64) NOT NULL,
    note       text,
    decided_at timestamptz NOT NULL DEFAULT now()
);

-- One row for each HCM record that a merge changes. The undo reads it.
CREATE TABLE merge_log (
    id         bigserial PRIMARY KEY,
    link_id    uuid        NOT NULL REFERENCES link (id),
    entity     varchar(32) NOT NULL,
    record_ref varchar(64) NOT NULL,
    old_id     varchar(64),
    old_ref    varchar(64),
    new_id     varchar(64),
    new_ref    varchar(64),
    logged_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (link_id, entity, record_ref)
);

-- Last known projects of a reviewer, used when the project service is down.
CREATE TABLE reviewer_area (
    tenant_id   varchar(256) NOT NULL,
    user_uuid   varchar(64)  NOT NULL,
    project_ids text         NOT NULL,
    read_at     timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, user_uuid)
);

-- Name rule. The phone app has its own build of the same rule.
-- name-rule-cases.csv holds the shared test cases. Change both sides together.
--
-- Input: two name keys from NameCleaner. Every word of the shorter name must match a different word
-- of the longer name. Words match if they are equal or differ by 1 letter (2 letters from 7 letters on).
-- Result: 0 for no match, else matched words / words of the longer name, less 0.1 for each word
-- of the shorter name that is not equal, as a share of the shorter name.
CREATE FUNCTION name_score(a text, b text) RETURNS numeric AS $$
DECLARE
    s text[] := string_to_array(a, ' ');
    l text[] := string_to_array(b, ' ');
    n_long int;
    n_short int;
    open_words text[] := '{}';
    w text;
    x text;
    hit int;
    shorter int;
BEGIN
    IF a = '' OR b = '' OR a IS NULL OR b IS NULL THEN RETURN 0; END IF;
    IF array_length(s, 1) > array_length(l, 1) THEN
        SELECT l, s INTO s, l;
    END IF;
    n_short := array_length(s, 1);
    n_long := array_length(l, 1);
    FOREACH w IN ARRAY s LOOP
        hit := array_position(l, w);
        IF hit IS NULL THEN
            open_words := open_words || w;
        ELSE
            l[hit] := NULL;
        END IF;
    END LOOP;
    FOREACH w IN ARRAY open_words LOOP
        hit := NULL;
        FOR i IN 1..n_long LOOP
            x := l[i];
            CONTINUE WHEN x IS NULL;
            shorter := least(length(w), length(x));
            IF shorter >= 4 AND levenshtein(left(w, 200), left(x, 200)) <= (CASE WHEN shorter >= 7 THEN 2 ELSE 1 END) THEN
                hit := i;
                EXIT;
            END IF;
        END LOOP;
        IF hit IS NULL THEN RETURN 0; END IF;
        l[hit] := NULL;
    END LOOP;
    RETURN round(n_short::numeric / n_long
        * (1 - 0.1 * coalesce(array_length(open_words, 1), 0) / n_short), 3);
END;
$$ LANGUAGE plpgsql IMMUTABLE;
