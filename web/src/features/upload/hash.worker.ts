/** SHA-256 of one piece of a file, off the page's thread: the laptop checks each piece against it (ADR 0104). */
self.onmessage = async (event: MessageEvent<{ id: number; piece: Blob }>) => {
  const { id, piece } = event.data;
  try {
    const digest = await crypto.subtle.digest("SHA-256", await piece.arrayBuffer());
    const hex = Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
    self.postMessage({ id, hex });
  } catch {
    // The file changed or went away since it was chosen.
    self.postMessage({ id, hex: null });
  }
};
