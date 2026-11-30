/** Typing into one HH / MM / SS box of the date/time picker's clock. */

export interface DigitResult {
  /** The box's new value. */
  value: number;
  /** The digits typed into the box so far (the next digit is added to them). */
  buffer: string;
  /** Move on to the next box: two digits typed, or no second digit could still fit under `max`. */
  advance: boolean;
}

/**
 * One digit typed into a box that holds 0..max. The first digit replaces the value; a second one makes a two-digit
 * value when it fits (else it starts over from that digit).
 */
export function typeDigit(buffer: string, digit: number, max: number): DigitResult {
  const joined = Number(buffer + digit);
  const text = buffer.length === 1 && joined <= max ? buffer + digit : String(digit);
  const value = Number(text);
  return { value, buffer: text, advance: text.length === 2 || value * 10 > max };
}

/** A pasted or typed "H:MM", "H:MM:SS" (also with dots or spaces); null if it is not a time of day. */
export function readTime(text: string): { hour: number; minute: number; second: number } | null {
  const match = /^\s*(\d{1,2})[:.\s](\d{1,2})(?:[:.\s](\d{1,2}))?\s*$/.exec(text);
  if (!match) return null;
  const time = { hour: Number(match[1]), minute: Number(match[2]), second: Number(match[3] ?? 0) };
  return time.hour > 23 || time.minute > 59 || time.second > 59 ? null : time;
}
