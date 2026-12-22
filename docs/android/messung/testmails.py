"""Verschickt feste Testmails in festem Abstand und schreibt nur number,sentAt in eine CSV.

Aufruf: python testmails.py --smtp-host H --smtp-port 465 --user U --to adressen.txt
        --every 20 --count 24 --out sent.csv

adressen.txt: eine Adresse je Zeile, nicht im Repo. Das Passwort fragt getpass ab.
Die CSV enthält keine Adressen. Nur Standardbibliothek.
"""

import argparse
import getpass
import smtplib
import ssl
import time
from email.message import EmailMessage


def read_addresses(path):
    with open(path, encoding="utf-8") as f:
        return [line.strip() for line in f if line.strip() and not line.startswith("#")]


def build_message(sender, recipients, number):
    msg = EmailMessage()
    msg["From"] = sender
    msg["To"] = ", ".join(recipients)
    msg["Subject"] = "Prudii-Test"
    msg.set_content(f"Prudii-Test {number}")
    return msg


def main(argv=None):
    p = argparse.ArgumentParser(description="Verschickt Testmails für die Messung.")
    p.add_argument("--smtp-host", required=True)
    p.add_argument("--smtp-port", type=int, default=465)
    p.add_argument("--user", required=True)
    p.add_argument("--to", required=True, help="Datei mit Adressen, eine je Zeile")
    p.add_argument("--every", type=float, default=20, help="Abstand in Minuten")
    p.add_argument("--count", type=int, default=24)
    p.add_argument("--out", default="sent.csv")
    args = p.parse_args(argv)

    recipients = read_addresses(args.to)
    if not recipients:
        p.error("Keine Adressen in der Datei.")
    password = getpass.getpass("Passwort: ")

    with open(args.out, "w", encoding="utf-8", newline="") as out:
        out.write("number,sentAt\n")
        out.flush()
        for number in range(1, args.count + 1):
            started = time.monotonic()
            try:
                with smtplib.SMTP_SSL(args.smtp_host, args.smtp_port, context=ssl.create_default_context()) as smtp:
                    smtp.login(args.user, password)
                    sent_at = int(time.time() * 1000)
                    smtp.send_message(build_message(args.user, recipients, number))
                out.write(f"{number},{sent_at}\n")
                out.flush()
                print(f"Mail {number} von {args.count} gesendet.")
            except Exception as exc:  # one failed mail must not end the run
                print(f"Mail {number} fehlgeschlagen ({type(exc).__name__}), fehlt in der Liste.")
            if number < args.count:
                time.sleep(max(0.0, args.every * 60 - (time.monotonic() - started)))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
