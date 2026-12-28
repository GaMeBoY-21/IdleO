"""Training in plain PyTorch that carries on after an interruption, with IdleO's checkpoint helpers. It runs anywhere
with PyTorch and `idleo`, makes its own data, and downloads nothing.

    python checkpoint_pytorch.py
"""

import os
import time

import torch
from torch.utils.data import DataLoader, TensorDataset

from idleo import checkpoint, torch_checkpoint

EPOCHS = 6

torch.manual_seed(1)
inputs = torch.randn(640, 16)
dataset = TensorDataset(inputs, (inputs.sum(1, keepdim=True) > 0).float())
# Dropout draws random numbers in every step, so a resumed run only matches if the random states come back too.
model = torch.nn.Sequential(torch.nn.Linear(16, 64), torch.nn.ReLU(), torch.nn.Dropout(0.2), torch.nn.Linear(64, 1))
data = torch_checkpoint.Sampler(len(dataset), seed=1)
# A generator of its own, so that starting to read draws nothing from the random state the training uses.
loader = DataLoader(dataset, batch_size=16, sampler=data, generator=torch.Generator())
optimizer = torch.optim.AdamW(model.parameters(), lr=1e-2)
scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=EPOCHS * len(loader))

step = torch_checkpoint.restore(model, optimizer, scheduler, data=data)
if step:
    print(f"carrying on from step {step}", flush=True)

while data.epoch < EPOCHS:
    for batch, targets in loader:
        loss = torch.nn.functional.binary_cross_entropy_with_logits(model(batch), targets)
        optimizer.zero_grad()
        loss.backward()
        optimizer.step()
        scheduler.step()
        step += 1
        data.advance(len(batch))
        print(f"step {step} loss {loss.item():.8f}", flush=True)
        time.sleep(float(os.environ.get("STEP_SECONDS", "0")))  # stands in for a model that takes longer
        if checkpoint.every():
            torch_checkpoint.save(model, optimizer, scheduler, data=data, step=step)
        if checkpoint.should_stop():
            print("stopped after saving", flush=True)
            raise SystemExit(0)
    data.next_epoch()
print("done", flush=True)
