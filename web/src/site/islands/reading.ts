import "./copy";

/**
 * "On this page" (web/DESIGN.md "Reading"): marks the section being read, the last whose heading has passed the top of the
 * window, and keeps its line in view in a long list. Links and headings are the page's own; without this they still work.
 */
const siblings = document.querySelector<HTMLElement>(".read-list");
const here = siblings?.querySelector<HTMLElement>("[aria-current]");
if (siblings && here && siblings.scrollWidth > siblings.clientWidth) {
  siblings.scrollLeft = here.offsetLeft - (siblings.clientWidth - here.offsetWidth) / 2;
}

const list = document.querySelector<HTMLElement>("[data-toc]");
const links = [...(list?.querySelectorAll("a") ?? [])];
const headings = links.map((link) => document.getElementById(decodeURIComponent(link.hash.slice(1))));

if (list && links.length) {
  let current = -1;
  let asked = false;
  const mark = () => {
    asked = false;
    if (!list.offsetParent) {
      return;
    }
    const foot = scrollY + innerHeight >= document.documentElement.scrollHeight - 2;
    let at = 0;
    headings.forEach((heading, index) => {
      if (heading && heading.getBoundingClientRect().top < 140) {
        at = index;
      }
    });
    // The last sections of a page that ends before they can reach the top.
    if (foot) {
      at = links.length - 1;
    }
    if (at !== current) {
      links[current]?.removeAttribute("aria-current");
      const link = links[at]!;
      link.setAttribute("aria-current", "true");
      current = at;
      const middle = link.offsetTop - list.clientHeight / 2;
      list.scrollTop = middle;
    }
  };
  const ask = () => {
    if (!asked) {
      asked = true;
      requestAnimationFrame(mark);
    }
  };
  addEventListener("scroll", ask, { passive: true });
  addEventListener("resize", ask, { passive: true });
  ask();
}
