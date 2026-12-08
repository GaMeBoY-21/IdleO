import { useEffect } from "react";
import { say } from "virtual:words";
import { brand } from "@/brand/brand";

/** The page's title, "Credit · IdleO", so tabs and history say where they are. */
export function useTitle(title: string | null): void {
  useEffect(() => {
    document.title = title ? `${say(title)} · ${brand.name}` : brand.name;
  }, [title]);
}
