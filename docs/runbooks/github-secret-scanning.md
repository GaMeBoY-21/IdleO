# GitHub's secret scanning partner programme

GitHub looks through what's pushed to public repositories for the keys of the companies in its programme, and reports each one it
finds to the company that made it. Joining means a renter's API key pushed by mistake is revoked in minutes. It's free. **Not joined yet:**
Nikki sends the first email; the part that receives reports is built once GitHub answers.

Source: [Secret scanning partner program](https://docs.github.com/en/code-security/secret-scanning/secret-scanning-partnership-program/secret-scanning-partner-program),
read on 28 December 2026.

## What our key looks like

`idleo_` and 52 characters of `a` to `z` and `2` to `7`: 256 random bits (`ApiKeys`, ADR 0025).

| | |
| --- | --- |
| Type | `idleo_api_key` |
| Pattern | `idleo_[a-z2-7]{52}` |
| Address for reports | to be agreed; `https://api.<our domain>/webhooks/github/secret-scanning` is suggested |

GitHub also suggests a checksum in the key, to tell a real one from a lookalike. Ours has none: a report is looked up by the key's
hash, and one that matches nothing is simply not ours.

## 1. Nikki: send the email

To **secret-scanning@github.com**, from an address on our own domain:

> We're IdleO, a marketplace for renting GPUs by the minute. We'd like to join the secret scanning partner programme, so that
> API keys our users push to public repositories by mistake are reported to us and revoked.
>
> Type: idleo_api_key
> Pattern: idleo_[a-z2-7]{52}
>
> Please send us the programme's details and terms. We'll give you the address for reports and a test account for examples once
> we've agreed them.

GitHub replies with its terms of participation. Accepting them is Nikki's to do.

## 2. Then we build what receives reports

GitHub POSTs a JSON list, each item with `token`, `type`, `url` (which can be empty) and `source`. For each request:

1. Read `Github-Public-Key-Identifier` and `Github-Public-Key-Signature`.
2. Fetch the public keys from `https://api.github.com/meta/public_keys/secret_scanning`, keep them, and check the signature
   (ECDSA-NIST-P256V1-SHA256) over the body **exactly as it arrived**, before parsing it. Refuse anything else.
3. For each token, find the key by its hash, revoke it, and email its owner with the `url` it was found at. Never log the token.
4. Answer quickly, with a large list too. GitHub may be told, per token, `true_positive` or `false_positive`.

## 3. Check it

Push a key of a test account to a public repository made for this. It must be revoked, and its owner told, within minutes. Delete the
repository afterwards.

## Until then

Our own repository is covered: gitleaks runs on every push. A renter who tells us of a leaked key revokes it in one press at Account,
API keys, or with `idleo keys revoke`.
