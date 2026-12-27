import { Tile } from "@/components/ui/Tile";
import { paramFields } from "./params";
import { ParamField, type TemplateParam } from "./ParamFields";
import { StepTitle } from "./StepTitle";

/** A basic parameter asked as a plain question ("3. Command"), its field generated from the catalog. */
export function StepParam({
  number,
  param,
  label,
  help,
}: {
  number: number | null;
  param: TemplateParam;
  label: string;
  help: string | null;
}) {
  const [field] = paramFields([param]);
  const id = `param-${param.name}`;
  return (
    <Tile as="section" aria-labelledby={id} className="flex flex-col gap-2">
      <StepTitle
        id={id}
        number={number}
        // One with a default takes it when left alone, so it isn't "optional"; one without is.
        optional={!param.required && param.defaultValue == null}
        help={help}
      >
        {label}
      </StepTitle>
      <ParamField field={field!} asked />
    </Tile>
  );
}
