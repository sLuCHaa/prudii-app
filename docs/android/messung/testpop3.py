"""Kleiner POP3-Testserver (TLS) mit erfundenen Mails. Nur Standardbibliothek.

Aufruf: python testpop3.py --port 3995 --certfile cert.pem --keyfile key.pem --count 5000 --days 90
        [--user test --password test] [--control-port 3996] [--deliver-from <ordner>]

  --deliver-from <ordner>  .eml-Dateien (zum Beispiel aus testsmtp.py --accept) liefert der Server als Mails
                           aus; der Ordner wird bei jeder Anmeldung neu gelesen, jede Datei kommt einmal.

Lauscht nur auf 127.0.0.1 und verweigert jede andere Adresse. Alle Inhalte sind erfunden.
Steuerbefehle (eine Zeile pro Verbindung, nur 127.0.0.1) am Steuerport:
  deliver [n]    n neue Mails zustellen (Standard 1)
  uidl-reset     alle UIDL ändern (wie ein neues pop3_uidl_format)
  fail-retr <n>  RETR der Mail Nummer n (fortlaufend, 1 = älteste) antwortet mit -ERR
  drop-next      die nächste Sitzung bricht nach der Anmeldung ab
  stat           Anzahl, gelöschte und UIDL-Salz ausgeben
"""

import argparse
import os
import socket
import ssl
import threading
from datetime import datetime, timedelta, timezone
from email.message import EmailMessage
from email.utils import format_datetime

ALLOWED_HOSTS = ("127.0.0.1",)


def check_host(host):
    if host not in ALLOWED_HOSTS:
        raise SystemExit(f"Verweigert: nur 127.0.0.1 ist erlaubt, nicht {host!r}.")
    return host


def build_mail(n, sent):
    msg = EmailMessage()
    msg["From"] = f"Absender {n % 17} <absender{n % 17}@example.invalid>"
    msg["To"] = "test@localhost"
    msg["Subject"] = f"POP3-Testmail {n}"
    msg["Date"] = format_datetime(sent)
    msg["Message-ID"] = f"<testpop3-{n}@example.invalid>"
    msg.set_content(f"Dies ist erfundene Testmail {n}. Umlaute: äöüß €.\r\nZweite Zeile.\r\n")
    return msg.as_bytes(policy=msg.policy.clone(linesep="\r\n"))


class Box:
    def __init__(self, count, days):
        self.lock = threading.Lock()
        self.mails = {}  # id -> bytes
        self.deleted = set()
        self.salt = "a"
        self.fail_retr = set()
        self.drop_next = False
        self.next_id = 1
        self.scanned = set()
        self.folder = None
        now = datetime.now(timezone.utc)
        for i in range(count):
            self.add(now - timedelta(days=days) + timedelta(seconds=i * days * 86400 / max(count, 1)))

    def add(self, sent=None):
        sent = sent or datetime.now(timezone.utc)
        n = self.next_id
        self.next_id += 1
        self.mails[n] = build_mail(n, sent)

    def scan(self, folder):
        """Neue .eml-Dateien aus dem Ordner als Mails hinzufügen. Gibt die Zahl der neuen zurück."""
        added = 0
        if not folder or not os.path.isdir(folder):
            return 0
        with self.lock:
            for name in sorted(os.listdir(folder)):
                if not name.endswith(".eml") or name in self.scanned:
                    continue
                with open(os.path.join(folder, name), "rb") as f:
                    data = f.read()
                self.scanned.add(name)
                self.mails[self.next_id] = data.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
                self.next_id += 1
                added += 1
        return added

    def visible(self):
        return [i for i in sorted(self.mails) if i not in self.deleted]

    def uidl(self, i):
        return f"{self.salt}{i:08d}"


def stuff(data):
    out = []
    for line in data.split(b"\r\n"):
        out.append(b"." + line if line.startswith(b".") else line)
    return b"\r\n".join(out)


def serve_client(conn, box, user, password):
    f = conn.makefile("rwb", buffering=0)

    def send(line):
        f.write(line.encode() + b"\r\n")

    send("+OK testpop3 ready")
    authed_user = None
    authed = False
    snapshot = []
    marked = set()
    try:
        while True:
            raw = f.readline()
            if not raw:
                return
            parts = raw.decode("latin-1").strip().split(" ")
            cmd = parts[0].upper()
            if cmd == "CAPA":
                send("+OK")
                send("USER")
                send("UIDL")
                send("TOP")
                send(".")
            elif cmd == "USER" and not authed:
                authed_user = parts[1] if len(parts) > 1 else ""
                send("+OK")
            elif cmd == "PASS" and not authed:
                if authed_user == user and " ".join(parts[1:]) == password:
                    authed = True
                    box.scan(box.folder)
                    with box.lock:
                        snapshot = box.visible()
                        drop = box.drop_next
                        box.drop_next = False
                    if drop:
                        return
                    send("+OK logged in")
                else:
                    send("-ERR bad login")
            elif cmd == "QUIT":
                if authed:
                    with box.lock:
                        box.deleted |= marked
                send("+OK bye")
                return
            elif not authed:
                send("-ERR not authenticated")
            elif cmd == "STAT":
                live = [i for i in snapshot if i not in marked]
                send(f"+OK {len(live)} {sum(len(box.mails[i]) for i in live)}")
            elif cmd in ("LIST", "UIDL"):
                num = {i: k + 1 for k, i in enumerate(snapshot)}
                value = (lambda i: str(len(box.mails[i]))) if cmd == "LIST" else box.uidl
                if len(parts) > 1:
                    k = int(parts[1])
                    if 1 <= k <= len(snapshot) and snapshot[k - 1] not in marked:
                        send(f"+OK {k} {value(snapshot[k - 1])}")
                    else:
                        send("-ERR no such message")
                else:
                    send("+OK")
                    for i in snapshot:
                        if i not in marked:
                            send(f"{num[i]} {value(i)}")
                    send(".")
            elif cmd in ("RETR", "TOP", "DELE"):
                try:
                    k = int(parts[1])
                    if k < 1:
                        raise IndexError
                    i = snapshot[k - 1]
                    if i in marked:
                        raise IndexError
                except (ValueError, IndexError):
                    send("-ERR no such message")
                    continue
                if cmd == "DELE":
                    marked.add(i)
                    send("+OK deleted")
                    continue
                if cmd == "RETR" and k in box.fail_retr:
                    send("-ERR cannot read this message")
                    continue
                data = box.mails[i]
                if cmd == "TOP":
                    head, _, body = data.partition(b"\r\n\r\n")
                    lines = int(parts[2]) if len(parts) > 2 else 0
                    data = head + b"\r\n\r\n" + b"\r\n".join(body.split(b"\r\n")[:lines])
                send("+OK")
                f.write(stuff(data) + b"\r\n.\r\n")
            elif cmd == "RSET":
                marked.clear()
                send("+OK")
            elif cmd == "NOOP":
                send("+OK")
            else:
                send("-ERR unknown command")
    except (OSError, ssl.SSLError):
        pass
    finally:
        try:
            conn.close()
        except OSError:
            pass


def serve_control(sock, box):
    while True:
        conn, _ = sock.accept()
        with conn:
            line = conn.makefile("rb").readline().decode().strip().split()
            reply = "ok"
            with box.lock:
                if line and line[0] == "deliver":
                    for _ in range(int(line[1]) if len(line) > 1 else 1):
                        box.add()
                elif line and line[0] == "uidl-reset":
                    box.salt = chr(ord(box.salt) + 1)
                elif line and line[0] == "fail-retr" and len(line) > 1:
                    box.fail_retr.add(int(line[1]))
                elif line and line[0] == "drop-next":
                    box.drop_next = True
                elif line and line[0] == "stat":
                    reply = f"total={len(box.mails)} deleted={len(box.deleted)} salt={box.salt}"
                else:
                    reply = "unknown"
            conn.sendall((reply + "\n").encode())


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=3995)
    p.add_argument("--control-port", type=int, default=0)
    p.add_argument("--certfile", required=True)
    p.add_argument("--keyfile", required=True)
    p.add_argument("--count", type=int, default=200)
    p.add_argument("--days", type=int, default=30)
    p.add_argument("--deliver-from")
    p.add_argument("--user", default="test")
    p.add_argument("--password", default="test")
    a = p.parse_args(argv)
    check_host(a.host)
    box = Box(a.count, a.days)
    box.folder = a.deliver_from
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(a.certfile, a.keyfile)
    if a.control_port:
        cs = socket.create_server((a.host, a.control_port))
        threading.Thread(target=serve_control, args=(cs, box), daemon=True).start()
    srv = socket.create_server((a.host, a.port))
    print(f"POP3 auf {a.host}:{a.port}, {a.count} Mails", flush=True)
    while True:
        raw, _ = srv.accept()
        try:
            conn = ctx.wrap_socket(raw, server_side=True)
        except (OSError, ssl.SSLError):
            raw.close()
            continue
        threading.Thread(target=serve_client, args=(conn, box, a.user, a.password), daemon=True).start()


if __name__ == "__main__":
    main()
