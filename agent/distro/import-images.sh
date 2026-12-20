#!/bin/sh
# Imports the images baked into the distribution into containerd, once (idleo-images.service, after containerd starts
# on the distribution's first boot), where the runner's own images are: only the GPU-check image for now, which the self-test
# looks at a container with and the runner clears the GPU with.
set -eu
name=docker.io/idleo/gpu-check:local
if ctr --namespace idleo images ls --quiet | grep -qx "$name"; then
  exit 0
fi
ctr --namespace idleo images import --platform "linux/$(dpkg --print-architecture)" /opt/idleo/images/gpu-check.tar
