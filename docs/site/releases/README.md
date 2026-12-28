# The app's releases

One folder a version, which the website draws as `/releases/<version>/` and the release workflow makes the GitHub release
from (ADR 0094). Write `<version>/notes.md` (what changed, in plain words, as a host would care about it) and commit it
before publishing; `scripts/release/publish.sh` writes the rest (`latest.json`, `latest.json.sig`, `SHA256SUMS`,
`released`). Commit and push those, then run the release workflow. Never edit them by hand: the website's build refuses a
manifest whose signature doesn't verify or a list that doesn't hold its hashes.
