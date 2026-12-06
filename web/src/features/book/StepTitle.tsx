import type { ReactNode } from "react";

/**
 * A question's heading on a service's booking screen, under its step (FlowGroup): "Your model", with "(optional)" when
 * it is, and the catalog's help under it.
 */
export function StepTitle({
  id,
  number,
  optional = false,
  help,
  children,
}: {
  id: string;
  number: number | null;
  optional?: boolean;
  help?: string | null | undefined;
  children: ReactNode;
}) {
  return (
    <div className="flex flex-col gap-1">
      <h3 id={id} className="text-card font-semibold">
        {number !== null && <span className="tabular">{number}. </span>}
        {children}
        {optional && <span className="font-normal text-ink-subtle"> (optional)</span>}
      </h3>
      {help && <p className="text-small text-ink-muted">{help}</p>}
    </div>
  );
}
