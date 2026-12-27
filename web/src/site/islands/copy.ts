import { say } from "virtual:words";

/** The copy buttons: each copies the text of the element it names, or of the code block it's in, and says so. */
document.addEventListener("click", (event) => {
  const button = (event.target as Element).closest<HTMLButtonElement>("button[data-copy]");
  const source = button && (document.getElementById(button.dataset.copy!) ?? button.nextElementSibling);
  if (!button || !source) {
    return;
  }
  const label = button.getAttribute("aria-label");
  const tell = (words: string, name: string | null) => {
    button.textContent = say(words);
    button.setAttribute("aria-label", name ?? say(words));
  };
  navigator.clipboard.writeText(source.textContent.trim()).then(
    () => {
      tell("Copied", null);
      setTimeout(() => tell("Copy", label), 1600);
    },
    () => tell("Select and copy", null),
  );
});
