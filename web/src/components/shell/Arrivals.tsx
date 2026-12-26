import { say } from "virtual:words";
import { useEffect, useRef, useState } from "react";
import { itemsOf } from "@/api/inbox";

/**
 * Says what has just arrived, once, to a screen reader, and shows nothing: what was waiting when the page opened, and
 * older ones loaded since, aren't news. A page draws a bell for a phone and one for a laptop; the one that's hidden is
 * silent. Ids are in time order (UUIDv7). A chunk of its own, after the first screen (ADR 0049).
 */
export function Arrivals({ inbox }: { inbox: Parameters<typeof itemsOf>[0] }) {
  const newest = useRef<string | null>(null);
  const [news, setNews] = useState<{ id: string; words: string } | null>(null);
  useEffect(() => {
    if (!inbox) {
      return;
    }
    const items = itemsOf(inbox);
    const last = newest.current;
    const latest = items[0]?.id ?? "";
    newest.current = last !== null && last > latest ? last : latest;
    const fresh = last === null ? [] : items.filter((item) => !item.read && item.id > last);
    if (fresh.length > 0) {
      setNews({
        id: latest,
        words:
          fresh.length === 1
            ? say(`New notification: ${fresh[0]!.title}`)
            : say(`${fresh.length} new notifications`),
      });
    }
  }, [inbox]);
  return (
    <span role="status" className="sr-only">
      {news && <span key={news.id}>{news.words}</span>}
    </span>
  );
}
