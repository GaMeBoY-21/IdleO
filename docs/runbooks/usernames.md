# Usernames

Every account has one username (ADR 0077): 3 to 20 characters of `a-z`, `0-9`, `.` and `_`, starting with a letter, never anyone else's, ever. People see each other only as `@username`. Until an account has one, the API answers every call but setting the account up with 403 `username-required`, and the app shows "Choose a username".

## Someone can't get a name they want

- **"taken"**: someone has it, or had it. Names are never reused, even after a rename or a deleted account. Nothing can free one, by design; the person picks another (the app offers free names like it).
- **"kept for IdleO"**: the name has one of the words in `control-plane/src/main/resources/identity/reserved-usernames.txt` (our own and official words, the sites' route words, obscene words). If an ordinary name is refused by mistake, change the rule in that file, add a test for the name to `UsernameRulesTests`, and ship it. Don't hand-write the name into the database.
- **"not allowed"**: the form is wrong, or it looks like contact details (a phone number, an email, a UPI id, a payment or messaging app, 8 digits). The answer says which.
- **"once every 30 days"**: the last choice was under 30 days ago; the Profile says the day it can change.
- **Too many checks**: the availability check allows 20 a minute and 120 an hour per person (429 with Retry-After).

## Make someone choose a new name

For an abusive or impersonating name, Trust & Safety (or the owner) opens the person in the console, Users, and uses **Make them choose a new name** with a reason (`usernames.reset`). The name is retired for good, the person is told and meets "Choose a username" at their next visit, and the audit log keeps who and why. Their history is on the same page. Search the users list by `@name` to find whoever holds or held a name.

## The contract step: making the column required

This release adds `identity.users.username` as nullable (expand, ADR 0046), because accounts made before it have none until their next visit. A later release makes it required. It is safe once no account that can sign in is without a name:

```sql
select count(*) from identity.users where username is null and status not in ('erased');
```

Run it on production (`scripts/go-online/cluster.sh`, docs/runbooks/database.md). While it's above zero, those people haven't been back; they keep their account and meet the step when they do. Wait at least one release after this one, and until the count is zero or the product owner decides what to do with accounts that never come back.

An admin reset makes a name null today, so the same release changes it first: the reset gives the account a generated placeholder (`renamed_` and six letters, claimed and retired like any name) and marks it as having to choose, and the gate reads that mark instead of a null.

The release note for it, and the migration's shape (ADR 0074: a check added `NOT VALID` and validated in the next migration, never `SET NOT NULL` on the table directly):

```sql
-- contract: every account that isn't erased has had a username since <version>; the app has refused calls without one since then
ALTER TABLE identity.users
    ADD CONSTRAINT users_have_a_username CHECK (status = 'erased' OR username IS NOT NULL) NOT VALID;
```

then, in the next migration, `ALTER TABLE identity.users VALIDATE CONSTRAINT users_have_a_username;`. Once it's validated, `username-required` is the refusal for an account with that mark.
