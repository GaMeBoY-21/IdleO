"""Hugging Face's Trainer carrying on after an interruption. The Trainer writes its own checkpoint (model, optimizer,
scheduler, random states, place in the data); IdleO's helper keeps it where it survives the laptop. It makes its own
data and a tiny model, and downloads nothing.

    python checkpoint_trainer.py
"""

import os
import shutil
import time
from pathlib import Path

import torch
from transformers import BertConfig, BertForSequenceClassification, Trainer, TrainerCallback, TrainingArguments
from transformers.trainer_callback import PrinterCallback

from idleo import checkpoint

torch.manual_seed(1)
tokens = torch.randint(0, 100, (640, 12))
labels = (tokens.sum(1) % 2).long()


class Examples(torch.utils.data.Dataset):
    def __len__(self):
        return len(tokens)

    def __getitem__(self, i):
        return {"input_ids": tokens[i], "labels": labels[i]}


class SaveWhenAsked(TrainerCallback):
    def on_step_end(self, args, state, control, **kwargs):
        time.sleep(float(os.environ.get("STEP_SECONDS", "0")))  # stands in for a model that takes longer
        if checkpoint.every():
            control.should_save = True
        if checkpoint.should_stop():
            control.should_training_stop = True

    def on_save(self, args, state, control, **kwargs):
        written = Path(args.output_dir) / f"checkpoint-{state.global_step}"
        checkpoint.save(written, step=state.global_step)
        shutil.rmtree(written)

    def on_log(self, args, state, control, logs=None, **kwargs):
        if logs and "loss" in logs:
            print(f"step {state.global_step} loss {logs['loss']:.8f}", flush=True)


model = BertForSequenceClassification(
    BertConfig(vocab_size=100, hidden_size=32, num_hidden_layers=1, num_attention_heads=2, intermediate_size=64)
)
trainer = Trainer(
    model=model,
    args=TrainingArguments(
        output_dir=str(Path(os.environ.get("HOME", ".")) / "trainer"),
        num_train_epochs=6,
        per_device_train_batch_size=16,
        learning_rate=1e-3,
        logging_steps=1,
        save_strategy="no",
        report_to=[],
        disable_tqdm=True,
        use_cpu=not torch.cuda.is_available(),
        seed=1,
    ),
    train_dataset=Examples(),
    callbacks=[SaveWhenAsked()],
)
trainer.remove_callback(PrinterCallback)

start = checkpoint.latest()
if start:
    print(f"carrying on from {start}", flush=True)
trainer.train(resume_from_checkpoint=str(start) if start else None)
print("stopped after saving" if checkpoint.should_stop() else "done", flush=True)
