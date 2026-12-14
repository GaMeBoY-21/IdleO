-- Messages encrypted at rest (ADR 0079): each message's words are sealed (AES-256-GCM under messaging.seal-key, the
-- thread and the message as associated data) into body_sealed, and body is left empty. This release writes only sealed
-- words, and MessageSealing seals the plain words of rows written before it, and any the release before writes during
-- the canary; a later release drops body once none is left.
--
-- A message has words, sealed or plain, until its sender's account is erased: then it has neither. The release before
-- writes plain words, or '' for an erased line, which the new rule allows as well.
-- contract: body's NOT NULL and the check that tied an erased line to an empty body go, replaced by the rule below that allows sealed words; the release before writes only rows both rules allow, safe since a272fa9c
ALTER TABLE messaging.messages ADD COLUMN body_sealed bytea;
ALTER TABLE messaging.messages ALTER COLUMN body DROP NOT NULL;
ALTER TABLE messaging.messages DROP CONSTRAINT messages_have_words_until_erased;
ALTER TABLE messaging.messages ADD CONSTRAINT messages_have_words_until_erased_sealed
    CHECK ((kind = 'erased') = (body_sealed IS NULL AND coalesce(body, '') = '')) NOT VALID;
