/** Marks the page while it's being used by mouse or touch, so the focus ring shows for the keyboard alone (styles.css). */
export function keyboardRingOnly(): void {
  const root = document.documentElement;
  addEventListener("pointerdown", () => root.toggleAttribute("data-pointer", true), true);
  addEventListener("keydown", () => root.removeAttribute("data-pointer"), true);
}
