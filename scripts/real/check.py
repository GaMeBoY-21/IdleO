#!/usr/bin/env python3
"""Asks each real service whether the keys ./start.sh --real was given work (docs/runbooks/real-services.md), before anything
starts: one line for each that doesn't, naming the setting to fix, and exit 1. It sends no email and no SMS, makes no
payment, and prints no key. The settings are in the environment, as scripts/lib/real-services.sh put them there."""

import base64
import json
import os
import smtplib
import ssl
import sys
import urllib.error
import urllib.parse
import urllib.request

env = os.environ


def call(url, body=None, headers=None):
    """The status and the JSON answered; a refusal is an answer too."""
    request = urllib.request.Request(url, data=body, headers=headers or {})
    try:
        with urllib.request.urlopen(request, timeout=15) as answer:
            status, text = answer.status, answer.read()
    except urllib.error.HTTPError as refused:
        status, text = refused.code, refused.read()
    try:
        return status, json.loads(text or b"{}")
    except ValueError:
        return status, {}


def sign_in():
    base = "https://identitytoolkit.googleapis.com/v1"
    key = urllib.parse.quote(env["VITE_FIREBASE_API_KEY"])
    status, project = call(f"{base}/projects?key={key}")
    if status != 200:
        return "Firebase doesn't know VITE_FIREBASE_API_KEY (web/.env.local)"
    if "localhost" not in project.get("authorizedDomains", []):
        return "localhost isn't one of the Firebase project's authorised domains"
    # With no number in it this can send nothing. A project with phone sign-in off says so; any other answer means it's on.
    _, phone = call(f"{base}/accounts:sendVerificationCode?key={key}", b"{}", {"Content-Type": "application/json"})
    if "OPERATION_NOT_ALLOWED" not in (phone.get("error") or {}).get("message", ""):
        return "phone sign-in looks on in the Firebase project, and SMS costs money: turn the Phone provider off"
    return None


def razorpay(prefix, path):
    keys = f"{env[prefix + '_KEY_ID']}:{env[prefix + '_KEY_SECRET']}".encode()
    status, answer = call(
        f"https://api.razorpay.com/v1/{path}", headers={"Authorization": "Basic " + base64.b64encode(keys).decode()}
    )
    if status == 200:
        return None
    if status == 401:
        return f"Razorpay refused {prefix}_KEY_ID with {prefix}_KEY_SECRET"
    return f"Razorpay answered {status}: {(answer.get('error') or {}).get('description', 'no reason given')}"


def payouts():
    if not env.get("RAZORPAYX_KEY_ID"):
        return None  # Payouts are off: scripts/lib/real-services.sh lets all of RazorpayX's settings through, or none.
    account = urllib.parse.quote(env["RAZORPAYX_ACCOUNT_NUMBER"])
    problem = razorpay("RAZORPAYX", f"payouts?account_number={account}&count=1")
    return problem and f"{problem} (RAZORPAYX_ACCOUNT_NUMBER is test mode's own, not live's)"


def email():
    try:
        with smtplib.SMTP("smtp.resend.com", 587, timeout=15) as mail:
            mail.starttls(context=ssl.create_default_context())
            mail.login("resend", env["MAIL_PASSWORD"])
    except smtplib.SMTPAuthenticationError:
        return "Resend refused MAIL_PASSWORD, which is its API key"
    return None


def metrics():
    status, _ = call(
        env["OTLP_ENDPOINT"].rstrip("/") + "/v1/metrics",
        b"",
        {"Authorization": env["OTLP_AUTHORIZATION"], "Content-Type": "application/x-protobuf"},
    )
    if status in (401, 403):
        return "Grafana Cloud refused OTLP_AUTHORIZATION"
    return "OTLP_ENDPOINT isn't Grafana Cloud's OTLP address" if status == 404 else None


CHECKS = (
    ("Sign-in", sign_in),
    ("Payments in", lambda: razorpay("RAZORPAY", "payments?count=1")),
    ("Payouts", payouts),
    ("Email", email),
    ("Metrics and logs", metrics),
)


def main():
    failed = False
    for section, check in CHECKS:
        try:
            problem = check()
        except (OSError, smtplib.SMTPException) as unreachable:
            problem = f"it can't be reached: {type(unreachable).__name__}"
        if problem:
            failed = True
            print(f"  {section}: {problem}\n      docs/runbooks/real-services.md#{section.lower().replace(' ', '-')}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
