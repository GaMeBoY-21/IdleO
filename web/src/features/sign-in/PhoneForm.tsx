import { useState } from "react";
import type { PhoneCodeSent } from "@/auth";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Select } from "@/components/ui/Inputs";
import { countryName } from "@/lib/countries";
import { e164, PHONE_MESSAGES, phoneTrouble, type PhoneTrouble } from "./phone-messages";

export interface PhoneCountry {
  country: string;
  callingCode: string;
}

/**
 * A phone number, then the code texted to it (ADR 0068): signing in, or adding the number to an account. Only open
 * countries are offered, the visitor's own first when it's open. What goes wrong is said the same way for every number.
 */
export function PhoneForm({
  countries,
  defaultCountry,
  send,
  submit = "Text me a code",
  onConfirmed,
}: {
  countries: readonly PhoneCountry[];
  defaultCountry: string;
  /** Asks our own limits, then the provider, to text a code. */
  send: (phoneNumber: string) => Promise<PhoneCodeSent>;
  submit?: string;
  onConfirmed?: () => void;
}) {
  const [country, setCountry] = useState(
    countries.some((open) => open.country === defaultCountry)
      ? defaultCountry
      : (countries[0]?.country ?? ""),
  );
  const [typed, setTyped] = useState("");
  const [code, setCode] = useState("");
  const [numberError, setNumberError] = useState<string | undefined>(undefined);
  const [codeError, setCodeError] = useState<string | undefined>(undefined);
  const [trouble, setTrouble] = useState<PhoneTrouble | null>(null);
  const [busy, setBusy] = useState(false);
  const [sent, setSent] = useState<{ to: string; code: PhoneCodeSent } | null>(null);

  const callingCode = countries.find((open) => open.country === country)?.callingCode ?? "";

  const sendCode = async () => {
    setTrouble(null);
    const number = e164(typed, callingCode);
    if (number === null) {
      setNumberError(typed.trim() === "" ? "Enter your phone number." : PHONE_MESSAGES["invalid-phone"]);
      return;
    }
    setNumberError(undefined);
    setBusy(true);
    try {
      setSent({ to: number, code: await send(number) });
      setCode("");
      setCodeError(undefined);
    } catch (error) {
      setTrouble(phoneTrouble(error));
    } finally {
      setBusy(false);
    }
  };

  const confirm = async () => {
    if (sent === null) {
      return;
    }
    if (!/^\d{6}$/.test(code.trim())) {
      setCodeError("Enter the 6-digit code from the text.");
      return;
    }
    setCodeError(undefined);
    setTrouble(null);
    setBusy(true);
    try {
      await sent.code.confirm(code.trim());
      onConfirmed?.();
    } catch (error) {
      const found = phoneTrouble(error);
      if (found === "wrong-code") {
        setCodeError(PHONE_MESSAGES["wrong-code"]);
      } else {
        setTrouble(found);
      }
    } finally {
      setBusy(false);
    }
  };

  if (sent !== null) {
    return (
      <form
        noValidate
        className="flex flex-col gap-2"
        onSubmit={(event) => {
          event.preventDefault();
          void confirm();
        }}
      >
        <p className="text-small text-ink-subtle">
          We texted a code to <strong className="font-semibold text-ink">{sent.to}</strong>.
        </p>
        {trouble && <Banner tone="danger">{PHONE_MESSAGES[trouble]}</Banner>}
        <Field
          label="Code"
          autoComplete="one-time-code"
          inputMode="numeric"
          maxLength={6}
          value={code}
          error={codeError}
          onChange={(event) => setCode(event.target.value.replace(/\D/g, ""))}
        />
        <Button type="submit" large block busy={busy}>
          Confirm
        </Button>
        <Button
          variant="ghost"
          large
          block
          disabled={busy}
          onClick={() => {
            setSent(null);
            setTrouble(null);
          }}
        >
          Use a different number
        </Button>
      </form>
    );
  }

  return (
    <form
      noValidate
      className="flex flex-col gap-2"
      onSubmit={(event) => {
        event.preventDefault();
        void sendCode();
      }}
    >
      {trouble && <Banner tone="danger">{PHONE_MESSAGES[trouble]}</Banner>}
      <Select label="Country" value={country} onChange={(event) => setCountry(event.target.value)}>
        {countries.map((open) => (
          <option key={open.country} value={open.country}>
            {`${countryName(open.country)} (+${open.callingCode})`}
          </option>
        ))}
      </Select>
      <Field
        label="Phone number"
        type="tel"
        autoComplete="tel-national"
        inputMode="tel"
        value={typed}
        error={numberError}
        hint="We text a code to it. Your carrier's rates may apply."
        onChange={(event) => setTyped(event.target.value)}
      />
      <Button type="submit" large block busy={busy}>
        {submit}
      </Button>
    </form>
  );
}
