import { dayEnd, midnight } from "./time";

/**
 * The company's books are India's (ADR 0055): its GST returns, months and days are counted in India's time, whoever reads them.
 * A date on the ledger, the money reports or a month is one of these.
 */
const BOOKS = "Asia/Kolkata";

/** When a day of the books starts. */
export const bookDay = (date: string): string | null => midnight(date, BOOKS);

/** When a day of the books is over. */
export const bookDayEnd = (date: string): string | null => dayEnd(date, BOOKS);
