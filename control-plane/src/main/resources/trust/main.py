"""Multiplies large matrices on the GPU and keeps the rows whose hash is small."""

import os
import sys
import time

import torch

SEED = @SEED@
SIZE = @SIZE@
BLOCKS = @BLOCKS@
THRESHOLD = @THRESHOLD@

DEVICE = "cuda"
MODULUS = 61  # Values under 61: a sum of SIZE products stays under 2**24, so 32-bit floats hold it exactly.


def signed(value):
    value &= (1 << 64) - 1
    return value - (1 << 64) if value >> 63 else value


STEP = signed(0x9E3779B97F4A7C15)
FIRST = signed(0xBF58476D1CE4E5B9)
SECOND = signed(0x94D049BB133111EB)


def shifted(x, bits):
    return (x >> bits) & ((1 << (64 - bits)) - 1)


def mixed(x):
    x = (x ^ shifted(x, 30)) * FIRST
    x = (x ^ shifted(x, 27)) * SECOND
    return x ^ shifted(x, 31)


def matrix(steps, number):
    start = signed(SEED + number * 0xD1B54A32D192ED03)
    return (shifted(mixed(steps + start), 33) % MODULUS).to(torch.float32).view(SIZE, SIZE)


def main():
    if DEVICE == "cuda" and not torch.cuda.is_available():
        sys.exit("No CUDA GPU was found.")
    torch.backends.cuda.matmul.allow_tf32 = False
    steps = torch.arange(SIZE * SIZE, dtype=torch.int64, device=DEVICE) * STEP
    columns = torch.arange(SIZE, dtype=torch.int64, device=DEVICE) << 24
    fixed = matrix(steps, 0)
    found = []
    said = time.monotonic()
    for block in range(BLOCKS):
        product = (matrix(steps, block + 1) @ fixed).to(torch.int64) + columns
        product = product * FIRST
        product = (product ^ shifted(product, 32)) * SECOND
        rows = mixed(product.sum(dim=1))
        small = torch.nonzero(shifted(rows, 1) < THRESHOLD).flatten()
        found.append((block, small))
        if block % 32 == 31 or block == BLOCKS - 1:
            found = [(b, rows.tolist() if torch.is_tensor(rows) else rows) for b, rows in found]
            if time.monotonic() - said > 5 or block == BLOCKS - 1:
                said = time.monotonic()
                print(f"{block + 1} of {BLOCKS}", flush=True)
    folder = os.environ.get("SESSION_OUTPUT_DIR", "outputs")
    os.makedirs(folder, exist_ok=True)
    with open(os.path.join(folder, "rows.txt"), "w") as out:
        for block, rows in found:
            for row in rows:
                out.write(f"{block} {row}\n")


main()
