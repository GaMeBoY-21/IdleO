"""PyTorch Lightning carrying on after an interruption. Lightning writes its own checkpoint (model, optimizer,
scheduler, how far it got); the random states and the place in the data are added to it, and IdleO's helper keeps it
where it survives the laptop. It makes its own data, and downloads nothing.

    pip install lightning
    python checkpoint_lightning.py
"""

import os
import tempfile
import time
from pathlib import Path

import lightning
import torch
from torch.utils.data import DataLoader, TensorDataset

from idleo import checkpoint, torch_checkpoint

lightning.seed_everything(1, verbose=False)
inputs = torch.randn(640, 16)
dataset = TensorDataset(inputs, (inputs.sum(1, keepdim=True) > 0).float())
data = torch_checkpoint.Sampler(len(dataset), seed=1)
loader = DataLoader(dataset, batch_size=16, sampler=data, generator=torch.Generator())


class Model(lightning.LightningModule):
    def __init__(self):
        super().__init__()
        self.net = torch.nn.Sequential(
            torch.nn.Linear(16, 64), torch.nn.ReLU(), torch.nn.Dropout(0.2), torch.nn.Linear(64, 1)
        )

    def training_step(self, batch, index):
        x, y = batch
        return torch.nn.functional.binary_cross_entropy_with_logits(self.net(x), y)

    def configure_optimizers(self):
        optimizer = torch.optim.AdamW(self.parameters(), lr=1e-2)
        scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=6 * len(loader))
        return {"optimizer": optimizer, "lr_scheduler": {"scheduler": scheduler, "interval": "step"}}


class CarryOn(lightning.Callback):
    """Saves when it's time, with what Lightning doesn't keep itself."""

    def __init__(self):
        self.random = None

    def state_dict(self):
        return {"data": data.state_dict(), "random": torch_checkpoint.random_states()}

    def load_state_dict(self, state):
        data.load_state_dict(state["data"])
        self.random = state["random"]

    def on_train_start(self, trainer, module):
        if self.random:
            torch_checkpoint.set_random_states(self.random)

    def on_train_batch_end(self, trainer, module, outputs, batch, index):
        data.advance(len(batch[0]))
        print(f"step {trainer.global_step} loss {outputs['loss'].item():.8f}", flush=True)
        time.sleep(float(os.environ.get("STEP_SECONDS", "0")))  # stands in for a model that takes longer
        if checkpoint.every():
            with tempfile.TemporaryDirectory() as work:
                trainer.save_checkpoint(Path(work) / "last.ckpt")
                checkpoint.save(work, step=trainer.global_step)
        if checkpoint.should_stop():
            # Lightning hears SIGTERM too, and leaves as soon as this returns: what's said after `fit` may not be.
            print("stopped after saving", flush=True)
            trainer.should_stop = True

    def on_train_epoch_end(self, trainer, module):
        if not trainer.should_stop:
            data.next_epoch()


start = checkpoint.latest()
if start:
    print(f"carrying on from {start}", flush=True)
trainer = lightning.Trainer(
    max_epochs=6,
    callbacks=[CarryOn()],
    accelerator="auto",
    devices=1,
    logger=False,
    enable_checkpointing=False,
    enable_progress_bar=False,
    enable_model_summary=False,
)
trainer.fit(Model(), loader, ckpt_path=str(start / "last.ckpt") if start else None)
print("done", flush=True)
