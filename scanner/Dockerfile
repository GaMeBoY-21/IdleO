# The image scanner's container (ADR 0042): Trivy, pinned by digest, and our idleo-scanner beside it. It runs as a user of
# its own (10001), on a read-only root, with every capability dropped; its only writable places are its scratch disk
# (/scratch, a volume of its own, which bounds what a check can download) and Trivy's database cache (/cache). It holds no
# database address, no storage keys and no secret but its own token for the control plane's internal API.
#
#   docker build -t idleo-scanner scanner/
#
# It serves nothing, so there's no HEALTHCHECK: a scanner that stops taking checks shows as checks the control plane
# times out (ADR 0042), which is what its alert watches.

# The builder: the toolchain rust-toolchain.toml pins, on Alpine for the same libc as Trivy's image.
FROM rust:1.99.0-alpine3.24@sha256:0cce0a5e0e8ba67b455257a3a02a1d99005f382748789d6464460028810f1627 AS build
RUN apk add --no-cache musl-dev
WORKDIR /src
COPY Cargo.toml Cargo.lock rust-toolchain.toml ./
COPY src src
RUN cargo build --release --locked --bin idleo-scanner

# Trivy 0.76.1 built from its release tag's own commit, as its release builds it, but with go-jose raised to 4.1.6
# (CVE-2026-116587, HIGH: a crafted JWK set exhausts the parser), golang.org/x/net to 0.64.0 (CVE-2026-78661,
# CVE-2026-97044 and CVE-2026-97047, HIGH), containerd to 2.4.2 (CVE-2026-95839, HIGH) and klauspost/compress to 1.20.2
# (CVE-2026-116591, HIGH), which 0.76.1 doesn't carry: nothing found in our own images is ever accepted (ADR 0048). The
# base below still supplies everything else. Trivy 0.77.0 carries all four: moving the scanner to it drops this stage
# and takes that release's image.
# Go 1.27.5, for its standard library's fixes (CVE-2026-97044, -97047, -97048, -97049 and -97053, HIGH).
FROM golang:1.27.5-alpine3.24@sha256:73ccbb50bd7aee45389a12248d61e76f144a841429551fd6208201b535b09868 AS trivy
RUN apk add --no-cache git
WORKDIR /src
RUN git init -q && git remote add origin https://github.com/aquasecurity/trivy.git \
    && git fetch -q --depth 1 origin tag v0.76.1 \
    && test "$(git rev-parse 'v0.76.1^{commit}')" = e713f67f7d54decdcd9b3132c9751833dcced698 && git checkout -q v0.76.1
# The raise is committed on top of the tag, at a fixed time, so Go stamps the binary with what it is (a pseudo-version
# just after v0.76.1, which is how Trivy's own scan of it knows its fixes are in) and the build is the same every time.
# Fetching and building get tries of their own: a stream error from Go's proxy mid-download fails a build with nothing
# wrong in it, and Go doesn't try again by itself. What's fetched already stays in the module cache.
RUN tries() { for try in 1 2 3 4 5; do "$@" && return 0; [ "$try" = 5 ] || sleep $((try * 5)); done; return 1; } \
    && tries go get github.com/go-jose/go-jose/v4@v4.1.6 golang.org/x/net@v0.64.0 github.com/containerd/containerd/v2@v2.4.2 \
      github.com/klauspost/compress@v1.20.2 \
    && git add go.mod go.sum && GIT_AUTHOR_DATE=2026-10-31T00:00:00Z GIT_COMMITTER_DATE=2026-10-31T00:00:00Z \
      git -c user.name=idleo -c user.email=idleo@users.noreply.github.com commit -q -m "raise go-jose to 4.1.6, x/net to 0.64.0, containerd to 2.4.2 and compress to 1.20.2" \
    && export CGO_ENABLED=0 && tries go build -trimpath -ldflags "-s -w -X github.com/aquasecurity/trivy/pkg/version/app.ver=0.76.1" \
      -o /trivy ./cmd/trivy && go version -m /trivy | grep -E 'mod.*aquasecurity/trivy|go-jose/v4|golang.org/x/net|containerd/containerd/v2|klauspost/compress'

# Trivy 0.76.1 (aquasec/trivy:0.76.1), its multi-platform index.
FROM aquasec/trivy:0.76.1@sha256:790fd66d1697395d8693d1acaa1ea702406a20f109b6fc7bac8db623eca6c06c
ARG VERSION=development
ARG REVISION=unknown
LABEL org.opencontainers.image.title="idleo-scanner" \
      org.opencontainers.image.description="IdleO's checker for renters' own images" \
      org.opencontainers.image.source="https://github.com/GaMeBoY-21/IdleO" \
      org.opencontainers.image.licenses="LicenseRef-IdleO-All-Rights-Reserved" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}"
# Alpine's packages as patched today, not as the base was built.
RUN apk upgrade --no-cache && addgroup -g 10001 scanner && adduser -D -H -u 10001 -G scanner -s /sbin/nologin scanner \
    && mkdir -p /scratch /cache/trivy && chown 10001:10001 /scratch /cache/trivy
COPY --from=trivy /trivy /usr/local/bin/trivy
COPY --from=build /src/target/release/idleo-scanner /usr/local/bin/idleo-scanner
USER 10001:10001
ENV SCANNER_SCRATCH=/scratch SCANNER_TRIVY=/usr/local/bin/trivy SCANNER_TRIVY_CACHE=/cache/trivy HOME=/scratch
VOLUME ["/scratch", "/cache"]
ENTRYPOINT ["/usr/local/bin/idleo-scanner"]
CMD ["work"]
