import { Conversion } from "@/components/ui/Conversion";
import { zodResolver } from "@hookform/resolvers/zod";
import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useMemo, useState, type ReactNode } from "react";
import { FormProvider, useForm, useWatch, type FieldErrors } from "react-hook-form";
import { useLocation } from "wouter";
import { ApiError, type FieldError } from "@/api/errors";
import { keys, type Template } from "@/api/queries";
import { useAfterPaint } from "@/lib/after-first-screen";
import { gpuKeys, type Gpu } from "@/api/gpus";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import type { ToRun } from "@/lib/gpu-links";
import { formatEstimate, formatMoney } from "@/lib/money";
import { Advanced } from "./Advanced";
import { Budget } from "./Budget";
import { forgetDraft, keptUploads, saveDraft } from "./draft";
import { FlowGroup } from "./FlowGroup";
import { bookableUpload, bookSchema, inputGiven, toRequest, vramToAsk, type BookValues } from "./form";
import { IfLost } from "./IfLost";
import { ModelLine } from "./ModelLine";
import { fieldOf } from "./params";
import { OtherGpus } from "./OtherGpus";
import { PickedGpu } from "./PickedGpu";
import { RentButton, type Blocked } from "./RentButton";
import { RentHeader } from "./RentHeader";
import { RentLayout } from "./RentLayout";
import { StepImage } from "./StepImage";
import { StepInput } from "./StepInput";
import { StepPreset } from "./StepPreset";
import { StepParam } from "./StepQuestion";
import { advancedParams, chosenOption, stepsOf } from "./steps";
import { takeDrop } from "./dropped";
import { QUOTE_EVERY_MS, useQuote } from "./useQuote";
import { classGigabytes } from "./vram";
import { gigabytes } from "@/lib/gpu";
import { useRequest } from "./useRequest";
import { isBusy, useUploads, type InputUpload } from "@/features/upload/useUploads";
import { BeforeYouSend } from "./BeforeYouSend";
import { Summary } from "./Summary";

export interface RentFormProps {
  template: Template;
  /** The GPU picked, as it was read last. */
  gpu: Gpu;
  /** It has gone offline since. */
  offline: boolean;
  toRun: ToRun;
  title: string;
  initial: BookValues;
  initialUploads: Record<string, InputUpload | null>;
  laptop: boolean;
  /** What to run, of what the GPU can. */
  choice: ReactNode;
}

const asSentence = (detail: string) => {
  const text = detail.charAt(0).toUpperCase() + detail.slice(1);
  return text.endsWith(".") ? text : `${text}.`;
};

/** Whether a form field lives behind Advanced. */
const inAdvanced = (template: Template, field: string) =>
  ["runtimeHours", "runtimeMinutes", "sites", "secrets"].includes(field) ||
  advancedParams(template).some((param) => field === `params.${param.name}`);

/** Refused because the files aren't far enough up yet. */
const notReady = (error: unknown) => error instanceof ApiError && error.type === "/problems/upload-not-ready";

/** The GPU went, or its price changed, between two readings of it. */
const changedUnderUs = (error: ApiError) =>
  ["/problems/gpu-gone", "/problems/gpu-price-changed"].includes(error.type ?? "");

/** The fields a form check found wrong, as their names: `params.epochs`, `budget`. */
const fieldsOf = (errors: FieldErrors<BookValues>): string[] =>
  Object.keys(errors).flatMap((key) =>
    key === "params" ? Object.keys(errors.params ?? {}).map((name) => `params.${name}`) : [key],
  );

/**
 * What to run on the picked GPU, built from its template in the catalog (ADR 0022): what to run, its files, the budget and
 * what to do if the laptop goes away, with the GPU and its price always in view. The renter rents exactly this GPU at the
 * price they saw (ADR 0087): one that went or got dearer is said plainly, with others to choose, and nothing is ever put in
 * its place. What's answered is kept per template in this tab until it's rented.
 */
export function RentForm({
  template,
  gpu,
  offline,
  toRun,
  title,
  initial,
  initialUploads,
  laptop,
  choice,
}: RentFormProps) {
  const [, navigate] = useLocation();
  const client = useQueryClient();
  // Made once per template: every render checks the answers against it.
  const schema = useMemo(() => bookSchema(template), [template]);
  const form = useForm<BookValues>({
    resolver: zodResolver(schema),
    defaultValues: initial,
    mode: "onTouched",
  });
  const { uploads, choose, retry, pick, remove, keep } = useUploads(initialUploads);
  // What was dropped on Home becomes the first upload step, once (web/DESIGN.md "Overview").
  const [dropped] = useState(takeDrop);
  useEffect(() => {
    const first = template.inputs[0];
    if (dropped && first && !initialUploads[first.name]) {
      choose(first.name, dropped);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, when the screen opens
  }, []);
  const values = useWatch({ control: form.control }) as BookValues;
  const painted = useAfterPaint();
  const [advanced, setAdvanced] = useState(false);
  const [missing, setMissing] = useState<string[]>([]);

  useEffect(
    () => saveDraft(template.id, { values, uploads: keptUploads(uploads) }),
    [template.id, values, uploads],
  );
  // A finished upload is in My files now.
  const ready = Object.values(uploads)
    .map((upload) => (upload?.progress.phase === "ready" ? upload.progress.uploadId : null))
    .join();
  useEffect(() => void client.invalidateQueries({ queryKey: keys.uploads }), [client, ready]);

  // The price this renter has seen and is renting at. A lower one is simply theirs; a higher one needs their yes first.
  const [agreed, setAgreed] = useState({ gpu: gpu.id, price: gpu.pricePerHour });
  if (agreed.gpu !== gpu.id || gpu.pricePerHour < agreed.price) {
    setAgreed({ gpu: gpu.id, price: gpu.pricePerHour });
  }
  const dearer = gpu.pricePerHour > agreed.price;
  const gone = offline || gpu.state !== "free";
  const needs = vramToAsk(template, values, uploads);
  const big = needs > gpu.gpuMemoryMb;
  const blocked: Blocked = gone ? "gone" : dearer ? "price" : big ? "too-big" : null;

  const request = toRequest(template, values, uploads, { id: gpu.id, pricePerHour: agreed.price });
  // Answers the form can see are wrong aren't quoted: the questions say what's needed.
  const quotable = schema.safeParse(values).success;
  const quote = useQuote(quotable && blocked === null ? request : null, painted);
  // Booked at the rates it was quoted, or refused and quoted again (ADR 0066).
  const conversion = quote.kind === "quoted" ? quote.quote.conversion : null;
  const asked = conversion ? { ...request, fxQuoteId: conversion.fxQuoteId } : request;
  const book = useRequest(asked, (session) => {
    keep(new Set(Object.values(asked.inputs ?? {}).flatMap((input) => input.uploadId ?? [])));
    forgetDraft(template.id);
    navigate(`/session/?id=${session.id}`);
  });
  // Uploads that must finish before this can be booked; one going up in pieces is booked as it is (ADR 0104).
  const going = Object.values(uploads).filter(
    (upload) => upload !== null && isBusy(upload) && bookableUpload(upload) === null,
  );
  const arriving = quote.kind === "quoted" ? (quote.quote.arriving ?? null) : null;
  // Pressed before renting opened: it's booked once it does, at the price seen then, while the GPU is still free. A
  // lower price is theirs; a higher one, or the GPU gone, is another decision.
  const [pressedAt, setPressedAt] = useState<{ gpu: string; price: number } | null>(null);
  // After a booking was refused as too early, the next quote is waited for before trying again.
  const [tooEarly, setTooEarly] = useState(false);
  const queued = pressedAt !== null && pressedAt.gpu === gpu.id && agreed.price <= pressedAt.price;
  if (
    pressedAt !== null &&
    (!queued || blocked !== null || (quote.kind === "quoted" && !quote.quote.enoughCredit))
  ) {
    setPressedAt(null);
  }
  const total = going.reduce((sum, upload) => sum + upload!.size, 0);
  const uploading =
    going.length === 0
      ? null
      : Math.min(
          99,
          Math.floor((going.reduce((sum, u) => sum + u!.progress.sentBytes, 0) / Math.max(1, total)) * 100),
        );
  const preset = template.questions.find((question) => question.kind === "preset");
  const minutes = preset?.name
    ? chosenOption(template, preset.name, values.presets[preset.name])?.minutes
    : null;
  const typicalMinutes =
    minutes ?? (template.typicalRuntimeSeconds == null ? null : template.typicalRuntimeSeconds / 60);

  /** Puts the server's words on each field it refused. */
  const markRefused = (errors: FieldError[]) => {
    for (const error of errors) {
      const field = fieldOf(error.field);
      if (field) {
        form.setError(field as keyof BookValues, { message: asSentence(error.detail) });
      }
    }
  };
  // Advanced opens by itself while something in it needs fixing.
  const advancedOpen =
    advanced || fieldsOf(form.formState.errors).some((field) => inAdvanced(template, field));
  const quoteError = quote.kind === "error" ? quote.error : null;
  useEffect(() => {
    if (quoteError instanceof ApiError && changedUnderUs(quoteError)) {
      void client.invalidateQueries({ queryKey: gpuKeys.one(gpu.id) });
    }
    if (
      quoteError instanceof ApiError &&
      ["/problems/validation-failed", "/problems/input-not-usable", "/problems/token-in-parameter"].includes(
        quoteError.type ?? "",
      )
    ) {
      markRefused(quoteError.errors);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once per refusal
  }, [quoteError]);

  const needed = template.inputs
    .filter((input) => input.required && !inputGiven(values, uploads, input.name))
    .map((input) => input.name);
  const pointAt = (names: string[]) => {
    setMissing(names);
    document.getElementById(`input-${names[0] ?? ""}`)?.scrollIntoView({ block: "center" });
  };
  const onRequest = () =>
    void form.handleSubmit(
      () => {
        if (needed.length > 0) {
          setPressedAt(null);
          pointAt(needed);
          return;
        }
        if (arriving !== null && arriving.opensInSeconds !== 0) {
          setPressedAt({ gpu: gpu.id, price: agreed.price });
          return;
        }
        setPressedAt(null);
        book.mutate(undefined, {
          onError: (error) => {
            if (notReady(error)) {
              // The server's figure moved since the quote: it's waited for, as if just pressed.
              setPressedAt({ gpu: gpu.id, price: agreed.price });
              setTooEarly(true);
              setTimeout(() => setTooEarly(false), QUOTE_EVERY_MS);
              void client.invalidateQueries({ queryKey: ["quote"] });
            } else if (error instanceof ApiError && error.errors.length > 0) {
              markRefused(error.errors);
            } else {
              // It went or its price changed in the last seconds: the GPU is read again, and the card says which.
              void client.invalidateQueries({ queryKey: gpuKeys.one(gpu.id) });
              void client.invalidateQueries({ queryKey: ["quote"] });
            }
          },
        });
      },
      () => {
        setPressedAt(null);
        if (needed.length > 0) {
          pointAt(needed);
        }
      },
    )();
  const opened =
    queued &&
    !tooEarly &&
    !book.isPending &&
    quote.kind === "quoted" &&
    (arriving === null || arriving.opensInSeconds === 0);
  useEffect(() => {
    if (opened) {
      onRequest();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, when it opens
  }, [opened]);

  const estimate =
    typicalMinutes === null
      ? null
      : formatEstimate(agreed.price * typicalMinutes, agreed.price * typicalMinutes, 60, gpu.currency);
  const picked = (
    <div className="flex flex-col gap-2">
      <PickedGpu gpu={gpu} price={agreed.price} toRun={toRun} offline={offline} estimate={estimate} />
      {conversion && <Conversion {...conversion} />}
      {!big && <ModelLine template={template} values={values} uploads={uploads} />}
      {gone ? (
        <>
          <Banner tone="warning" testId="gpu-gone">
            {offline
              ? "This GPU went offline."
              : gpu.state === "in-use"
                ? "Someone else just rented this GPU."
                : "Its owner has paused this GPU."}
          </Banner>
          <OtherGpus template={template} minMb={needs} not={gpu.id} toRun={toRun} />
        </>
      ) : dearer ? (
        <Banner
          tone="warning"
          testId="price-changed"
          action={
            <Button variant="secondary" onClick={() => setAgreed({ gpu: gpu.id, price: gpu.pricePerHour })}>
              OK
            </Button>
          }
        >
          It&apos;s {formatMoney(gpu.pricePerHour, gpu.currency)} an hour now, not{" "}
          {formatMoney(agreed.price, gpu.currency)}.
        </Banner>
      ) : big ? (
        <>
          <Banner tone="warning" testId="too-big">
            Your model needs about {classGigabytes(needs)} of GPU memory. This one has{" "}
            {gigabytes(gpu.gpuMemoryMb)}.
          </Banner>
          <OtherGpus template={template} minMb={needs} not={gpu.id} toRun={toRun} />
        </>
      ) : null}
    </div>
  );
  const button = (
    <RentButton
      quote={quotable ? quote : null}
      uploadingPercent={uploading}
      blocked={blocked}
      busy={book.isPending}
      error={notReady(book.error) ? null : book.error}
      onRent={onRequest}
      queued={queued}
      onUnqueue={() => setPressedAt(null)}
      laptop={laptop}
    />
  );
  const summary = (
    <Summary
      template={template}
      values={values}
      uploads={uploads}
      gpu={picked}
      button={button}
      laptop={laptop}
    />
  );
  // The three steps (web/DESIGN.md "Workspace"): what to run (the template's choice and plain questions), your files (its
  // inputs), then budget and confirm. A template with no files has two. Each is done once everything in it is given.
  const steps = stepsOf(template);
  const files = steps.filter((step) => step.kind === "input");
  const what = steps.filter((step) => step.kind !== "input");
  const renderStep = (step: (typeof steps)[number]) => {
    switch (step.kind) {
      case "image":
        return <StepImage key="image" number={null} />;
      case "input":
        return (
          <StepInput
            key={step.input.name}
            number={null}
            input={step.input}
            upload={uploads[step.input.name] ?? null}
            missing={missing.includes(step.input.name) && needed.includes(step.input.name)}
            onChoose={(chosen) => choose(step.input.name, chosen)}
            onPick={(picked) => pick(step.input.name, picked)}
            onRemove={() => void remove(step.input.name)}
            onRetry={() => retry(step.input.name)}
          />
        );
      case "preset":
        return <StepPreset key={step.name} {...step} number={null} pricePerHour={agreed.price} />;
      case "param":
        return <StepParam key={step.param.name} {...step} number={null} />;
    }
  };
  const filesGiven = needed.length === 0 && uploading === null;
  const confirmed = quote.kind === "quoted" && quote.quote.enoughCredit && blocked === null;
  const groups = [
    ...(what.length > 0 || choice
      ? [
          {
            id: "step-what",
            title: "What to run",
            done: quotable || needed.length > 0,
            body: (
              <>
                <BeforeYouSend />
                {choice}
                {what.map(renderStep)}
              </>
            ),
          },
        ]
      : []),
    ...(files.length > 0
      ? [{ id: "step-files", title: "Your files", done: filesGiven, body: <>{files.map(renderStep)}</> }]
      : []),
    {
      id: "step-budget",
      title: "Budget and confirm",
      done: confirmed && filesGiven,
      body: (
        <>
          <Budget chips={template.budgetChips} />
          <IfLost template={template} />
          <Advanced template={template} open={advancedOpen} onToggle={() => setAdvanced(!advancedOpen)} />
        </>
      ),
    },
  ];
  const left = (
    <>
      <RentHeader title={title} toRun={toRun} />
      {groups.map((group, index) => (
        <FlowGroup
          key={group.id}
          id={group.id}
          number={index + 1}
          title={group.title}
          done={group.done}
          foot={!laptop && group.id === "step-budget" && summary}
        >
          {group.body}
        </FlowGroup>
      ))}
    </>
  );

  return (
    <FormProvider {...form}>
      <RentLayout laptop={laptop} left={left} right={laptop ? summary : null} />
    </FormProvider>
  );
}
