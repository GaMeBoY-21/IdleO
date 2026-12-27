/** What the renter means to run, kept in the address from the list of GPUs to renting one (ADR 0087). */
export interface ToRun {
  service?: string | null;
  template?: string | null;
  /** An earlier session to start from (Run again). */
  from?: string | null;
}

const query = (given: Record<string, string | null | undefined>) => {
  const search = new URLSearchParams();
  for (const [name, value] of Object.entries(given)) {
    if (value) {
      search.set(name, value);
    }
  }
  const text = search.toString();
  return text ? `?${text}` : "";
};

const running = ({ service, template, from }: ToRun) => ({ service, template, from });

/** The GPUs that can run it: the way into renting from a service, or every GPU. */
export const gpusHref = (toRun: ToRun = {}) => `/browse/${query(running(toRun))}`;
/** One GPU's own page. */
export const gpuHref = (id: string, toRun: ToRun = {}) => `/browse/${query({ id, ...running(toRun) })}`;
/** Renting this one. */
export const rentHref = (gpu: string, toRun: ToRun = {}) => `/start/${query({ gpu, ...running(toRun) })}`;
