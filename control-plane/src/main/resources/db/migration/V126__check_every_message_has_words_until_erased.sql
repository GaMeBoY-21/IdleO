-- The rule V125 added NOT VALID, checked against the rows already there (ADR 0074): validating takes a lock that lets
-- writes go on.
ALTER TABLE messaging.messages VALIDATE CONSTRAINT messages_have_words_until_erased_sealed;
