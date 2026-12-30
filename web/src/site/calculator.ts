import { COMMISSION_PERCENT, priceSteps } from "@/lib/hosting";
import { formatMoney, moneyInput, parseMoney } from "@/lib/money";
import { region } from "@/lib/region";
import { formatRange, type HourlyRange } from "./pricing";

/**
 * The earnings calculator on the host page (ADR 0029), all in whole minor units of the visitor's currency: hours free a day × your price × what
 * share of those hours are rented × what the host keeps after the platform's fee. It promises nothing: the share
 * rented depends on demand, so it's the person's to choose, and it starts low.
 */

/** What share of the free hours is rented, to start with. Early on it may well be lower. */
export const DEFAULT_OCCUPANCY = 20;
/** The shares to choose from, in percent. */
export const OCCUPANCY_CHOICES = [5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100] as const;
/** A month, for the monthly figure, is 30 days. */
export const DAYS_IN_A_MONTH = 30;
/**
 * What an hour rented takes in electricity, in paise: a laptop's 120 W while a job runs, at ₹8 a unit (ADR 0107). Only in
 * rupees, where we have a price a unit to suggest.
 */
export const PAISE_OF_ELECTRICITY_AN_HOUR = 96;

export interface Earnings {
  /** The price an hour, as a host sets it: in whole steps, ₹0.60 at a time in rupees. */
  pricePerHour: number;
  /** What renters pay on a day, before the platform's fee. */
  paidByRentersPerDay: number;
  /** What the host keeps on a day. */
  hostPerDay: number;
  /** What the platform keeps on a day. */
  feePerDay: number;
  /** A day's earnings over a 30-day month. */
  hostPerMonth: number;
}

export interface Inputs {
  /** What the person typed, an hour ("9", "9.60"). */
  pricePerHour: string;
  /** Hours the machine is free to rent in a day, 1 to 24. */
  hoursFreePerDay: number;
  /** Percent of those hours that are rented, 1 to 100. */
  occupancyPercent: number;
}

/** The price a person typed as one a host may ask, to the nearest step; null if it isn't an amount. */
export function priceToAsk(typed: string): number | null {
  const perHour = parseMoney(typed);
  if (perHour === null) {
    return null;
  }
  const { step, max } = priceSteps(region().currency, perHour);
  return Math.min(max, Math.max(step, Math.round(perHour / step) * step));
}

/** The calculator's answer, or null while an input isn't a usable number. */
export function earnings(inputs: Inputs): Earnings | null {
  const pricePerHour = priceToAsk(inputs.pricePerHour);
  const { hoursFreePerDay: hours, occupancyPercent: occupancy } = inputs;
  if (
    pricePerHour === null ||
    !Number.isInteger(hours) ||
    hours < 1 ||
    hours > 24 ||
    !Number.isInteger(occupancy) ||
    occupancy < 1 ||
    occupancy > 100
  ) {
    return null;
  }
  const paidByRentersPerDay = Math.floor((pricePerHour * hours * occupancy) / 100);
  const hostPerDay = Math.floor((paidByRentersPerDay * (100 - COMMISSION_PERCENT)) / 100);
  return {
    pricePerHour,
    paidByRentersPerDay,
    hostPerDay,
    feePerDay: paidByRentersPerDay - hostPerDay,
    hostPerMonth: hostPerDay * DAYS_IN_A_MONTH,
  };
}

/** The price a host is shown first for a range: its middle, to a step, as the field holds it ("12.00"). */
export function middlePrice(range: HourlyRange): string {
  const { step } = priceSteps(region().currency, range.min);
  return moneyInput(Math.round((range.min + range.max) / 2 / step) * step);
}

/** Under the price: what hosts with this size ask, live, or typically. */
export function priceHint(range: HourlyRange, kind: "live" | "typical"): string {
  return `${kind === "live" ? "Hosts with a GPU this size ask" : "Typical for a GPU this size"}: ${formatRange(range)}`;
}

/** Under the result, the money in one line: what renters pay, less our share and the electricity, is what's left. */
export function earningsDetail(result: Earnings): string {
  const { paidByRentersPerDay: paid, pricePerHour: price, hostPerDay } = result;
  const power = region().currency === "INR" ? Math.round((PAISE_OF_ELECTRICITY_AN_HOUR * paid) / price) : 0;
  const electricity = power ? ` and ${formatMoney(power)} power` : "";
  return `Renters pay ${formatMoney(paid)} a day at ${formatMoney(price)} an hour. Less our ${COMMISSION_PERCENT}%${electricity}: ${formatMoney(hostPerDay - power)} before tax.`;
}
