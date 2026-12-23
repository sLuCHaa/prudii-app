"""Kleiner SMTP-Testserver (TLS oder STARTTLS), der nur Anmeldungen annimmt. Nur Standardbibliothek.

Aufruf: python testsmtp.py --port 3465 --certfile cert.pem --keyfile key.pem
        [--starttls] [--refuse] [--user test --password test]

Lauscht nur auf 127.0.0.1 und verweigert jede andere Adresse. Es nimmt AUTH PLAIN und AUTH LOGIN an
(235 bei richtigem Benutzer und Passwort, sonst 535) und lehnt MAIL FROM immer ab: Mails werden nie
angenommen. Passwörter werden weder gespeichert noch ausgegeben.
  --starttls  Klartext-Start, TLS erst nach STARTTLS (ohne: TLS von Anfang an)
  --refuse    jede Anmeldung antwortet mit 535, auch mit richtigem Passwort
  --accept <ordner>      angenommene Mails als .eml-Dateien ablegen (Vorgabe: nichts annehmen)
  --cut before-dot|after-dot  Verbindung abbrechen, bevor der Punkt gelesen wurde / nachdem die Mail
                         abgelegt, aber vor der 250-Antwort (nur mit --accept)
  --cut-every <n>        nur jede n-te Mail abbrechen (Vorgabe 1 = jede)
  --refuse-rcpt <adr>    RCPT TO auf diese Adresse mit 550 ablehnen
  --size <bytes>         SIZE melden und größere Mails mit 552 ablehnen
"""

import argparse
import base64
import binascii
import os
import re
import socket
import ssl
import threading
import uuid

ALLOWED_HOSTS = ("127.0.0.1",)


class Options:
    """Einstellungen fürs Annehmen. Ohne accept_dir wird keine Mail angenommen."""

    def __init__(self, accept_dir=None, cut=None, cut_every=1, refuse_rcpt=None, size=None):
        if cut not in (None, "before-dot", "after-dot"):
            raise SystemExit("--cut: before-dot oder after-dot")
        if cut and not accept_dir:
            raise SystemExit("--cut braucht --accept")
        self.accept_dir = accept_dir
        self.cut = cut
        self.cut_every = max(1, cut_every)
        self.refuse_rcpt = refuse_rcpt.lower() if refuse_rcpt else None
        self.size = size
        self.lock = threading.Lock()
        self.count = 0  # Mails, die bis zum Punkt gekommen sind
        self.stored = 0

    def next_cut(self):
        """True, wenn diese Mail abgebrochen werden soll."""
        with self.lock:
            self.count += 1
            return self.cut is not None and self.count % self.cut_every == 0

    def store(self, data):
        with self.lock:
            self.stored += 1
            name = os.path.join(self.accept_dir, f"{self.stored:05d}-{uuid.uuid4().hex[:8]}.eml")
        with open(name, "wb") as out:
            out.write(data)


def check_host(host):
    if host not in ALLOWED_HOSTS:
        raise SystemExit(f"Verweigert: nur 127.0.0.1 ist erlaubt, nicht {host!r}.")
    return host


def decode_b64(text):
    try:
        return base64.b64decode(text.strip().encode(), validate=True).decode("utf-8")
    except (binascii.Error, UnicodeDecodeError, ValueError):
        return None


def serve_client(conn, user, password, ctx=None, refuse=False, opts=None):
    """ctx gesetzt: STARTTLS wird angeboten und AUTH erst danach. Sonst ist die Verbindung schon sicher."""
    f = conn.makefile("rwb", buffering=0)
    secure = ctx is None

    def send(line):
        f.write(line.encode() + b"\r\n")

    def read():
        raw = f.readline()
        return None if not raw else raw.decode("latin-1").rstrip("\r\n")

    opts = opts or Options()

    def read_data():
        """Liest bis zur Zeile mit dem Punkt. Gibt die Bytes ohne Punktzeile zurück, None bei Abbruch."""
        buf = bytearray()
        while True:
            raw = f.readline()
            if not raw:
                return None
            if raw == b".\r\n":
                return bytes(buf)
            buf += raw[1:] if raw.startswith(b"..") else raw

    def check(u, p):
        return (not refuse) and u == user and p == password

    send("220 testsmtp ready")
    authed = False
    rcpts = 0
    try:
        while True:
            line = read()
            if line is None:
                return
            parts = line.split(" ")
            cmd = parts[0].upper()
            if cmd in ("EHLO", "HELO"):
                send("250-testsmtp")
                if secure:
                    send("250-AUTH PLAIN LOGIN")
                else:
                    send("250-STARTTLS")
                if opts.size:
                    send(f"250-SIZE {opts.size}")
                send("250 8BITMIME")
            elif cmd == "STARTTLS" and not secure:
                send("220 go ahead")
                conn = ctx.wrap_socket(conn, server_side=True)
                f = conn.makefile("rwb", buffering=0)
                secure = True
                authed = False
            elif cmd == "AUTH" and secure and not authed:
                mech = parts[1].upper() if len(parts) > 1 else ""
                if mech == "PLAIN":
                    data = parts[2] if len(parts) > 2 else None
                    if data is None:
                        send("334 ")
                        data = read() or ""
                    decoded = decode_b64(data)
                    fields = decoded.split("\0") if decoded is not None else []
                    ok = len(fields) == 3 and check(fields[1], fields[2])
                elif mech == "LOGIN":
                    send("334 " + base64.b64encode(b"Username:").decode())
                    u = decode_b64(read() or "")
                    send("334 " + base64.b64encode(b"Password:").decode())
                    p = decode_b64(read() or "")
                    ok = u is not None and p is not None and check(u, p)
                else:
                    send("504 unknown mechanism")
                    continue
                if ok:
                    authed = True
                    send("235 2.7.0 authenticated")
                else:
                    send("535 5.7.8 authentication failed")
            elif cmd == "MAIL":
                if not opts.accept_dir or not authed:
                    send("550 5.7.1 this server takes no mail")
                    continue
                m = re.search(r"SIZE=(\d+)", line, re.I)
                if opts.size and m and int(m.group(1)) > opts.size:
                    send("552 5.3.4 message too big")
                    continue
                rcpts = 0
                send("250 ok")
            elif cmd == "RCPT" and opts.accept_dir and authed:
                m = re.search(r"<([^>]*)>", line)
                if opts.refuse_rcpt and m and m.group(1).lower() == opts.refuse_rcpt:
                    send("550 5.1.1 no such user")
                else:
                    rcpts += 1
                    send("250 ok")
            elif cmd == "DATA" and opts.accept_dir and authed:
                if rcpts == 0:
                    send("554 5.5.1 no valid recipients")
                    continue
                send("354 go on")
                cut = opts.next_cut()
                if cut and opts.cut == "before-dot":
                    return  # Verbindung ohne Antwort schließen, nichts ablegen
                data = read_data()
                if data is None:
                    return
                opts.store(data)
                if cut:
                    return  # abgelegt, aber keine 250-Antwort
                send("250 2.0.0 queued")
            elif cmd == "RSET" or cmd == "NOOP":
                send("250 ok")
            elif cmd == "QUIT":
                send("221 bye")
                return
            else:
                send("502 command not implemented")
    except (OSError, ssl.SSLError):
        pass
    finally:
        try:
            conn.close()
        except OSError:
            pass


class Server:
    def __init__(self, sock):
        self.sock = sock
        self.settings = None

    def getsockname(self):
        return self.sock.getsockname()

    def accept(self):
        return self.sock.accept()

    def close(self):
        self.sock.close()


def make_server(host, port, certfile, keyfile, starttls, user, password, refuse=False, opts=None):
    """Gibt den lauschenden Socket zurück; die Einstellungen hängen am Objekt."""
    check_host(host)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(certfile, keyfile)
    srv = Server(socket.create_server((host, port)))
    srv.settings = (ctx, starttls, user, password, refuse, opts or Options())
    return srv


def accept_loop(srv):
    ctx, starttls, user, password, refuse, opts = srv.settings
    while True:
        try:
            raw, _ = srv.accept()
        except OSError:
            return
        if starttls:
            threading.Thread(target=serve_client, args=(raw, user, password, ctx, refuse, opts), daemon=True).start()
        else:
            try:
                conn = ctx.wrap_socket(raw, server_side=True)
            except (OSError, ssl.SSLError):
                raw.close()
                continue
            threading.Thread(target=serve_client, args=(conn, user, password, None, refuse, opts), daemon=True).start()


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=3465)
    p.add_argument("--certfile", required=True)
    p.add_argument("--keyfile", required=True)
    p.add_argument("--starttls", action="store_true")
    p.add_argument("--refuse", action="store_true")
    p.add_argument("--accept")
    p.add_argument("--cut")
    p.add_argument("--cut-every", type=int, default=1)
    p.add_argument("--refuse-rcpt")
    p.add_argument("--size", type=int)
    p.add_argument("--user", default="test")
    p.add_argument("--password", default="test")
    a = p.parse_args(argv)
    if a.accept:
        os.makedirs(a.accept, exist_ok=True)
    opts = Options(a.accept, a.cut, a.cut_every, a.refuse_rcpt, a.size)
    srv = make_server(a.host, a.port, a.certfile, a.keyfile, a.starttls, a.user, a.password, a.refuse, opts)
    print(f"SMTP auf {a.host}:{a.port} ({'STARTTLS' if a.starttls else 'TLS'}), nur Anmeldungen", flush=True)
    accept_loop(srv)


if __name__ == "__main__":
    main()
