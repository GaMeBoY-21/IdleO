# 0104. Uploads are stored in pieces, and rented and copied while they arrive

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

A job's files went up to storage whole, and only then came down to the laptop (ADR 0019, ADR 0097). A renter and a host each on 100 Mb/s with a 14 GB model waited for both: about 19 minutes up and 19 down, one after the other, before the job could start, and nothing could be rented until the upload had finished. A multipart object can't be read until it's completed, so the two couldn't overlap as storage was laid out. Uploads already out (browser, CLI, SDK) and apps already installed have to keep working, and the bucket's browser rules allow only the `content-type` header (docs/runbooks/object-storage.md).

## Decision

**A new upload keeps each file as pieces**: separate objects of 16 MiB of the file (`sessions.uploads.piece-size`), at `uploads/{id}/pieces/{path}/{number}`, each readable the moment it lands. They're under the upload's own prefix, so read grants, the bucket's retention rule and erasure by prefix cover them as before. The caller asks for it (`layout: "pieces"` on `POST /v1/uploads`); one that doesn't, and every appeal file, is stored whole as before. One class, `UploadBytes`, turns an upload into bytes for every reader, whichever way it's stored.

**Each piece is described by its sender**: its number, how many bytes of the file it holds, how long its object is, the SHA-256 of those bytes of the file, and how the object holds them (`plain`, so far: the columns leave room for compression without another change to storage). The control plane signs each `PUT` for exactly that length, so storage refuses any other.

**The laptop checks the hash, not storage.** The hash is told to our API, so nothing changes in the bucket's rules. A piece whose bytes or length don't match is fetched again and never reaches the job; after three tries the attempt fails `input_damaged`.

**The laptop copies pieces as they land.** `StartSession` names every file with its full size and lists the pieces there; `InputPieces` sends the rest in batches. A file takes its name once it's whole, and the job starts once every file has. An app says in `Hello` that it can do this (`takes_input_pieces`); one that doesn't is never offered such a session, and its missing app says why in its own words.

**Renting opens when the rest should take 15 minutes or less** (`rent-when-left`) at the speed the server has seen pieces arrive, never at a speed a page claims (`UploadPace`, the one answer). The speed is what arrived after the first pieces sent together, over the time it took, once that's six pieces' worth: counted from the upload's start it read a third of the line's at first, and said 41 minutes for a wait of 4. Until there's enough to go by, no figure is said. A zip whose contents must be checked waits until it's all there. The browser says when it'll open ("You can rent in about 6 min"), takes a press before then, and rents that GPU at the price shown once it does, if it's still free.

**Two counts say whose line stopped** (`UploadStalls`):

- Pieces missing and nothing new in storage for 2 minutes: the renter's upload stopped. The session ends `upload_stalled`, nothing is charged, the laptop is free and unmarked, and the pieces stay so the upload can carry on. On a line so slow that the pieces in flight take longer than a minute, it's twice what they take.
- Storage has pieces the laptop hasn't, and it has fetched nothing for 5 minutes (`staging-stall-timeout`): it's a lost laptop as any other, and the session moves, starting from what storage has.
- A session booked before its upload finished that still isn't running after 45 minutes (`preparing-at-most`) ends.

While files are still arriving, or a laptop is still copying them, the start timeout (ADR 0097) doesn't apply: how long that takes is the renter's line, not the laptop's.

**A removed upload's folder is emptied again** after the last link signed for it has expired (`sessions.upload_purges`), so a piece sent late stays nowhere.

**The clients**: the browser hashes each piece in a worker and holds one piece in memory for each of the three it sends at once; all clients record pieces in batches, at most one call every few seconds, to stay inside the API's request limit (the command line and the SDK record their first piece at once). A browser keeps a rented session's upload going after the renter leaves the booking screen, and asks before the tab is closed. The CLI and SDK send pieces too, and still book once the upload is ready.

## Alternatives considered

- **Reading multipart parts before completion.** Storage doesn't allow it.
- **A checksum header storage checks on `PUT`.** It needs a change to the bucket's browser rules in Cloudflare, and the laptop would still have to check what it reads.
- **One object per file, the laptop reading ranges as it grows.** An object doesn't grow: it appears whole when its `PUT` ends.
- **Relaying bytes through the control plane.** Every byte would cross our server, which ADR 0019 exists to avoid.
- **Bigger pieces** would let the laptop start later and lose more to each retry; **smaller ones** cost more writes and more rows. 16 MiB is what downloads already use (ADR 0097): 10 GB is 640 pieces, 40 GB 2,560.
- **Starting the job before all files are there.** Out of scope: it needs jobs written for it.

## Consequences

- With both lines equal, the upload and the copy overlap almost entirely. Measured on the local stack (`scripts/e2e/timed-upload.sh`, 1.4 GB at 10 Mb/s each way, a tenth of 14 GB at 100): renting opened at 2:42 and every file was on the laptop, the job starting, 21:24 after the upload started, against 37:22 stored whole.
- Storing an upload costs four times the writes it did (16 MiB pieces for 64 MiB parts): 640 for 10 GB.
- Renting early means a session can end because the renter's upload stopped. It costs them nothing, and the laptop's owner a wait.
- The web app, CLI and SDK ask for pieces from this release on, so a laptop whose app can't copy them isn't offered what's uploaded from now. The app release has to reach hosts before any of them is relied on; none is yet (no real laptop has run).
- The template's image is still pulled before the files are copied, not alongside.
- Open question: what a real laptop's Wi-Fi does to 2,560 small downloads (docs/windows-laptop-test.md).
