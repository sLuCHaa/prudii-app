"""Füllt ein Postfach auf localhost über IMAP APPEND mit erfundenen Mails.

Aufruf: python testpostfach.py --port 3993 --user test --password test --count 3000 --days 90
        [--cafile ca.pem] [--folder INBOX] [--offset-days 0]

Verweigert jeden anderen Server als localhost. Alle Inhalte sind erfunden. Nur Standardbibliothek.
"""

import argparse
import imaplib
import ssl
import time
from email.message import EmailMessage
from email.utils import format_datetime
from datetime import datetime, timedelta, timezone

ALLOWED_HOSTS = ("localhost", "127.0.0.1", "::1")

SUBJECTS = [
    "Grüße aus Köln", "Rechnung Nr. {n}", "Übung für Größe {n}", "Einladung zum Fest",
    "Bericht {n}", "Ärger mit dem Zähler", "Wöchentliche Zusammenfassung", "Hallo {n}",
]


def check_host(host):
    if host not in ALLOWED_HOSTS:
        raise SystemExit(f"Verweigert: nur localhost ist erlaubt, nicht {host!r}.")
    return host


def build_message(n, sent, html=False, attachment=False):
    msg = EmailMessage()
    msg["From"] = f"Absender {n % 17} <absender{n % 17}@example.invalid>"
    msg["To"] = "test@localhost"
    msg["Subject"] = SUBJECTS[n % len(SUBJECTS)].format(n=n)
    msg["Date"] = format_datetime(sent)
    msg["Message-ID"] = f"<testpostfach-{n}@example.invalid>"
    body = f"Dies ist erfundene Testmail {n}. Umlaute: äöüß ÄÖÜ €.\n"
    msg.set_content(body)
    if html:
        msg.add_alternative(f"<html><body><h1>Mail {n}</h1><p>Umlaute: äöüß</p></body></html>", subtype="html")
    if attachment:
        msg.add_attachment(b"%PDF-1.4 erfunden " + bytes(n % 251), maintype="application",
                           subtype="pdf", filename=f"anhang-{n}.pdf")
    return msg


def dates(count, days, now=None, offset_days=0):
    """Gleichmäßig über `days` Tage verteilt, die neueste zuerst bei `offset_days`."""
    now = now or datetime.now(timezone.utc)
    step = timedelta(days=days) / max(count, 1)
    return [now - timedelta(days=offset_days) - step * i for i in range(count)]


def main(argv=None):
    p = argparse.ArgumentParser(description="Füllt ein lokales Test-Postfach.")
    p.add_argument("--host", default="localhost")
    p.add_argument("--port", type=int, default=3993)
    p.add_argument("--user", required=True)
    p.add_argument("--password", required=True)
    p.add_argument("--count", type=int, default=100)
    p.add_argument("--days", type=int, default=90)
    p.add_argument("--offset-days", type=int, default=0)
    p.add_argument("--start", type=int, default=0, help="Nummer der ersten Mail")
    p.add_argument("--folder", default="INBOX")
    p.add_argument("--cafile")
    a = p.parse_args(argv)
    check_host(a.host)
    ctx = ssl.create_default_context(cafile=a.cafile) if a.cafile else ssl.create_default_context()
    imap = imaplib.IMAP4_SSL(a.host, a.port, ssl_context=ctx)
    imap.login(a.user, a.password)
    if a.folder != "INBOX":
        imap.create(a.folder)
    for i, sent in enumerate(dates(a.count, a.days, offset_days=a.offset_days)):
        n = a.start + i
        msg = build_message(n, sent, html=n % 3 == 0, attachment=n % 7 == 0)
        imap.append(a.folder, None, imaplib.Time2Internaldate(sent), msg.as_bytes())
    imap.logout()
    print(f"{a.count} Mails in {a.folder}")


if __name__ == "__main__":
    main()
