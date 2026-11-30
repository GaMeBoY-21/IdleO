import { formatPaise } from "@/lib/money";

/**
 * The product panels come alive once seen (web/DESIGN.md "Marketing expression"): their bars grow and their log streams
 * (motion.css, keyed on `data-seen`), and their money counts up to the figure the page shows, then ticks on a little at
 * a time, as a running session's cost or a host's week would. Started by the motion entry unless motion is reduced; the
 * page's own figures are the final ones, so nothing is lost without it.
 */
export function alive(): void {
  const seen = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting) {
          seen.unobserve(entry.target);
          entry.target.setAttribute("data-seen", "");
          if (entry.target instanceof HTMLElement && entry.target.dataset.tick) {
            tick(entry.target);
          }
        }
      }
    },
    { threshold: 0.3 },
  );
  for (const element of document.querySelectorAll("[data-alive], [data-tick]")) {
    seen.observe(element);
  }
}

function tick(element: HTMLElement): void {
  const target = Number(element.dataset.tick);
  const from = Math.round(target * 0.82);
  const start = performance.now();
  const write = (paise: number) => (element.textContent = formatPaise(Math.round(paise)));
  const rise = (now: number) => {
    const t = Math.min(1, (now - start) / 1600);
    write(from + (target - from) * (1 - 2 ** (-10 * t)));
    if (t < 1) {
      requestAnimationFrame(rise);
      return;
    }
    // Then on, a little about every two seconds.
    let paise = target;
    const step = Math.max(1, Math.round(target / 900));
    setInterval(() => {
      paise += step;
      write(paise);
    }, 2200);
  };
  requestAnimationFrame(rise);
}
