import { useSyncExternalStore } from "react";

/**
 * The two choices this browser makes for itself (ADR 0082), both off until turned on: a browser notification while the
 * tab is in the background, and a sound. Kept in local storage, never on the server: another device chooses its own.
 */
export type DeviceChoice = "notify" | "sound";

const KEYS: Record<DeviceChoice, string> = {
  notify: "idleo-message-notify",
  sound: "idleo-message-sound",
};
const listeners = new Set<() => void>();
const held: Partial<Record<DeviceChoice, boolean>> = {};

export function chosen(choice: DeviceChoice): boolean {
  try {
    return localStorage.getItem(KEYS[choice]) === "on";
  } catch {
    return held[choice] ?? false;
  }
}

export function choose(choice: DeviceChoice, on: boolean): void {
  held[choice] = on;
  try {
    localStorage.setItem(KEYS[choice], on ? "on" : "off");
  } catch {
    // Storage is blocked: the choice lasts until the page is closed.
  }
  listeners.forEach((listener) => listener());
}

export function useDeviceChoice(choice: DeviceChoice): boolean {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => chosen(choice),
    () => false,
  );
}

let audio: AudioContext | undefined;

/** A short, quiet two-note sound, made here: no file to fetch. */
export function chime(): void {
  try {
    audio ??= new AudioContext();
    const now = audio.currentTime;
    const gain = audio.createGain();
    gain.gain.setValueAtTime(0.0001, now);
    gain.gain.exponentialRampToValueAtTime(0.08, now + 0.02);
    gain.gain.exponentialRampToValueAtTime(0.0001, now + 0.35);
    gain.connect(audio.destination);
    for (const [at, hertz] of [
      [0, 660],
      [0.12, 880],
    ] as const) {
      const tone = audio.createOscillator();
      tone.frequency.value = hertz;
      tone.connect(gain);
      tone.start(now + at);
      tone.stop(now + at + 0.2);
    }
  } catch {
    // A browser without sound, or one that won't play before the person has touched the page.
  }
}
