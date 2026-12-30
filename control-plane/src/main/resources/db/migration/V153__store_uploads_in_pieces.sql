-- An upload can be kept as pieces (ADR 0104): each file as objects of piece_bytes of the original, under
-- uploads/{upload_id}/pieces/{stored_path}/{number}, each readable the moment it lands. Null for an upload that keeps one
-- object per file, which every upload before this and every caller that doesn't ask is.
ALTER TABLE sessions.uploads ADD COLUMN piece_bytes bigint;

-- A piece that storage has. original_bytes are the file's from (number - 1) * piece_bytes, stored_bytes the object's, and
-- sha256 the original bytes'. encoding says how the object holds them: 'plain' only, so far.
CREATE TABLE sessions.upload_pieces (
    upload_id      uuid        NOT NULL,
    stored_path    text        NOT NULL,
    number         integer     NOT NULL CHECK (number >= 1),
    original_bytes bigint      NOT NULL CHECK (original_bytes > 0),
    stored_bytes   bigint      NOT NULL CHECK (stored_bytes > 0),
    sha256         bytea       NOT NULL CHECK (octet_length(sha256) = 32),
    encoding       text        NOT NULL,
    arrived_at     timestamptz NOT NULL,
    PRIMARY KEY (upload_id, stored_path, number),
    FOREIGN KEY (upload_id, stored_path) REFERENCES sessions.upload_files (upload_id, stored_path) ON DELETE CASCADE
);
GRANT SELECT, INSERT, UPDATE, DELETE ON sessions.upload_pieces TO idleo_application;

-- A piece's link is good for a while after its upload is deleted or erased, and could still put an object there. The
-- upload's folder is emptied again once every link signed for it has expired.
CREATE TABLE sessions.upload_purges (
    upload_id   uuid        PRIMARY KEY,
    purge_after timestamptz NOT NULL
);
GRANT SELECT, INSERT, UPDATE, DELETE ON sessions.upload_purges TO idleo_application;

-- Whether the laptop's app copies files while they're uploaded: an older one is never sent a job that reads an upload kept
-- in pieces.
ALTER TABLE hosts.machines ADD COLUMN takes_pieces boolean NOT NULL DEFAULT false;
