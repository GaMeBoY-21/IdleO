# The GPU-check image (agent/distro/README.md), our own programs for the GPU, run in the same sandbox as a job: the self-test's
# look at what a container is given (`nvidia-smi`, which the NVIDIA container toolkit puts there with the driver's libraries), and
# `idleo-gpu-scrub`, which clears the GPU's memory between sessions (ADR 0081). From the same pinned Ubuntu base as the
# distribution, so both find the glibc they need. Baked into the distribution at /opt/idleo/images/gpu-check.tar.

# rust:1.99.0-bookworm, the same digest as the distribution's Dockerfile: here for its C compiler only.
FROM rust:1.99.0-bookworm@sha256:114c7a4425406451c2866b6aafe69fe29b1b298832db1277d411ac73c82d04d6 AS scrub
COPY gpu-scrub/scrub.c /scrub.c
RUN gcc -std=c11 -O2 -Wall -Wextra -Werror -D_FORTIFY_SOURCE=2 -fstack-protector-strong -pie -fPIE -Wl,-z,relro,-z,now \
    -o /idleo-gpu-scrub /scrub.c -ldl

# ubuntu:24.04 (the multi-architecture index), 2026-09-30: the same digest as the distribution's Dockerfile.
FROM ubuntu:24.04@sha256:68ee22004a9109b44973313b02ff7b1de250f1de0f5ecb628d73f579aaff33ac
LABEL org.opencontainers.image.title="idleo-gpu-check"
COPY --from=scrub /idleo-gpu-scrub /usr/local/bin/idleo-gpu-scrub
ENTRYPOINT ["nvidia-smi", "--query-gpu=name,memory.total", "--format=csv,noheader"]
