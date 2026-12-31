-- Time of the next check for a double dose on a merged link. Null: no check is due.
ALTER TABLE link ADD COLUMN recheck_at timestamptz;
CREATE INDEX idx_link_recheck ON link (recheck_at) WHERE status = 'MERGED';
