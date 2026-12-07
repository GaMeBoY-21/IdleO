"""Money is whole minor units of a currency everywhere in the SDK; `format_money()` only shows it."""

from __future__ import annotations

import re

# The minus sign the control plane and the web app write (api/money-format.json).
MINUS = "\u2212"

_NO_DIGITS = frozenset(
    [
        "BIF",
        "CLP",
        "DJF",
        "GNF",
        "ISK",
        "JPY",
        "KMF",
        "KRW",
        "PYG",
        "RWF",
        "UGX",
        "UYI",
        "VND",
        "VUV",
        "XAF",
        "XOF",
        "XPF",
    ]
)
_THREE_DIGITS = frozenset(["BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"])
_SIGNS = {
    "INR": "₹",
    "USD": "$",
    "EUR": "€",
    "GBP": "£",
    "JPY": "¥",
    "KRW": "₩",
    "ILS": "₪",
    "PHP": "₱",
    "AUD": "A$",
    "CAD": "CA$",
    "NZD": "NZ$",
    "HKD": "HK$",
    "MXN": "MX$",
    "BRL": "R$",
    "CNY": "CN¥",
}


def fraction_digits(currency: str) -> int:
    """How many digits after the point a currency has (ISO 4217): 2 for nearly all, 0 for yen, 3 for dinars."""
    return 0 if currency in _NO_DIGITS else 3 if currency in _THREE_DIGITS else 2


def format_money(minor_units: int, currency: str = "INR") -> str:
    """`₹1,23,456.78`, `$1,234.56` or `¥500` for whole minor units of a currency; a minus sign for a negative amount."""
    digits = fraction_digits(currency)
    text = str(abs(minor_units)).rjust(digits + 1, "0")
    whole, fraction = (text[:-digits], "." + text[-digits:]) if digits else (text, "")
    sign = MINUS if minor_units < 0 else ""
    return f"{sign}{_SIGNS.get(currency, currency + chr(0xA0))}{_grouped(whole, currency == 'INR')}{fraction}"


def rupees(paise: int) -> str:
    """`₹1,23,456.78` for 12,345,678 paise: `format_money()` in INR."""
    return format_money(paise, "INR")


def _grouped(digits: str, indian: bool) -> str:
    groups = [digits[-3:]]
    rest, size = digits[:-3], 2 if indian else 3
    while rest:
        groups.append(rest[-size:])
        rest = rest[:-size]
    return ",".join(reversed(groups))


_AMOUNT = re.compile(r"(\d+)(?:\.(\d+))?")


def minor_units(text: str, currency: str = "INR") -> int:
    """An amount a person types, exactly: in INR `500`, `12.5` and `₹1,200.05` are 50000, 1250 and 120005."""
    digits = fraction_digits(currency)
    cleaned = text.strip().removeprefix(_SIGNS.get(currency, currency)).replace(",", "").strip()
    found = _AMOUNT.fullmatch(cleaned)
    if not found or len(found.group(2) or "") > digits:
        example = "500 or 12.50" if digits else "500"
        raise ValueError(f"{text!r} isn't an amount in {'rupees' if currency == 'INR' else currency}, like {example}")
    return int(found.group(1) + (found.group(2) or "").ljust(digits, "0"))


def paise(text: str) -> int:
    """Rupees a person types, to paise, exactly: `minor_units()` in INR."""
    return minor_units(text, "INR")
