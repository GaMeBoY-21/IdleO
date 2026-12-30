import { useId, useState } from "react";
import { api, data } from "@/api/client";
import { oneFile } from "@/features/upload/chosen-files";
import { Upload } from "@/features/upload/upload";
import { uploadApi } from "@/features/upload/useUploads";
import { Button } from "@/components/ui/Button";

export interface Attached {
  id: string;
  name: string;
  log: boolean;
}

const PICTURES = ["image/png", "image/jpeg"];
const MOST_PICTURES = 3;
const PICTURE_BYTES = 5 * 1024 * 1024;
const LOG_BYTES = 1024 * 1024;

/** The upload path every file takes, marked as support's: the server reads and writes each one anew (ADR 0106). */
const supportUploads = {
  ...uploadApi,
  create: (name: string, files: { path: string; sizeBytes: number }[], key: string) =>
    data(
      api.POST("/v1/uploads", {
        params: { header: { "Idempotency-Key": key } },
        body: { name, files, purpose: "support" },
      }),
    ),
};

/** Why a file can't be added, or null when it can. The server has the last word: it reads what's in it. */
function refusal(file: File, attached: Attached[]): string | null {
  const picture = PICTURES.includes(file.type);
  if (!picture && !/\.(log|txt)$/i.test(file.name)) {
    return `${file.name} wasn't added: we take PNG, JPEG and text.`;
  }
  if (file.size > (picture ? PICTURE_BYTES : LOG_BYTES)) {
    return `${file.name} is too big: a picture may be 5 MB, a log 1 MB.`;
  }
  const most = picture ? MOST_PICTURES : 1;
  if (attached.filter((each) => each.log !== picture).length >= most) {
    return `${file.name} wasn't added: up to 3 pictures and 1 log.`;
  }
  return null;
}

/** Up to 3 screenshots and a log with a message: each is uploaded as it's chosen, and sent by its id. */
export function Attach({
  attached,
  onChange,
  error,
}: {
  attached: Attached[];
  onChange: (next: Attached[]) => void;
  /** Why the server refused a file, when the message was sent. */
  error?: string | undefined;
}) {
  const id = useId();
  const [adding, setAdding] = useState<string | null>(null);
  const [refused, setRefused] = useState<string | null>(null);

  const add = async (files: File[]) => {
    let now = attached;
    setRefused(null);
    for (const file of files) {
      const why = refusal(file, now);
      if (why) {
        setRefused(why);
        continue;
      }
      setAdding(file.name);
      try {
        const uploaded = await new Upload(oneFile(file), { api: supportUploads }, () => undefined).start();
        now = [...now, { id: uploaded, name: file.name, log: !PICTURES.includes(file.type) }];
        onChange(now);
      } catch {
        setRefused(`${file.name} couldn't be uploaded. Try again.`);
      }
      setAdding(null);
    }
  };

  const problem = refused ?? error;
  return (
    <div className="field">
      <label htmlFor={id} className="text-small font-medium">
        Screenshots or a log, if they help
      </label>
      <input
        id={id}
        type="file"
        multiple
        accept="image/png,image/jpeg,.log,.txt"
        disabled={adding !== null}
        className="max-w-full text-small pointer-coarse:min-h-touch"
        onChange={(event) => {
          void add(Array.from(event.target.files ?? []));
          event.target.value = "";
        }}
      />
      <p role="status" className={problem ? "text-caption text-danger" : "text-caption text-ink-subtle"}>
        {adding ? `Adding ${adding}…` : (problem ?? "Up to 3 pictures (PNG or JPEG) and 1 text log.")}
      </p>
      {attached.length > 0 && (
        <ul className="flex flex-col text-small" data-testid="attached">
          {attached.map((file) => (
            <li key={file.id} className="flex items-center justify-between gap-2">
              <span className="min-w-0 break-all">{file.name}</span>
              <Button
                type="button"
                variant="ghost"
                aria-label={`Remove ${file.name}`}
                onClick={() => onChange(attached.filter((each) => each.id !== file.id))}
              >
                Remove
              </Button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
