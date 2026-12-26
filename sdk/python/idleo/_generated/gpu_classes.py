# Generated from api/gpu-classes.json by scripts/generate.py. Do not edit; run it again after the contract changes.
"""The GPU memory classes renters choose between (ADR 0085)."""

#: The classes, in GB, smallest first.
GPU_CLASSES_GB = (4, 6, 8, 12, 16, 24)
#: What a class asks for, for each of its GB.
MB_PER_GB = 1000
