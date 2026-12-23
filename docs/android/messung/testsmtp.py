"""Kleiner SMTP-Testserver (TLS oder STARTTLS), der nur Anmeldungen annimmt. Nur Standardbibliothek.

Aufruf: python testsmtp.py --port 3465 --certfile cert.pem --keyfile key.pem
        [--starttls] [--refuse] [--user test --password test]

Lauscht nur auf 127.0.0.1 und verweigert jede andere Adresse. Es nimmt AUTH PLAIN und AUTH LOGIN an
(235 bei richtigem Benutzer und Passwort, sonst 535) und lehnt MAIL FROM immer ab: Mails werden nie
angenommen. Passwörter werden weder gespeichert noch ausgegeben.
  --starttls  Klartext-Start, TLS erst nach STARTTLS (ohne: TLS von Anfang an)
  --refuse    jede Anmeldung antwortet mit 535, auch mit richtigem Passwort
"""

import argparse
import base64
import binascii
import socket
import ssl
import threading

ALLOWED_HOSTS = ("127.0.0.1",)


def check_host(host):
    if host not in ALLOWED_HOSTS:
        raise SystemExit(f"Verweigert: nur 127.0.0.1 ist erlaubt, nicht {host!r}.")
    return host


def decode_b64(text):
    try:
        return base64.b64decode(text.strip().encode(), validate=True).decode("utf-8")
    except (binascii.Error, UnicodeDecodeError, ValueError):
        return None


def serve_client(conn, user, password, ctx=None, refuse=False):
    """ctx gesetzt: STARTTLS wird angeboten und AUTH erst danach. Sonst ist die Verbindung schon sicher."""
    f = conn.makefile("rwb", buffering=0)
    secure = ctx is None

    def send(line):
        f.write(line.encode() + b"\r\n")

    def read():
        raw = f.readline()
        return None if not raw else raw.decode("latin-1").rstrip("\r\n")

    def check(u, p):
        return (not refuse) and u == user and p == password

    send("220 testsmtp ready")
    authed = False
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
                send("550 5.7.1 this server takes no mail")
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


def make_server(host, port, certfile, keyfile, starttls, user, password, refuse=False):
    """Gibt den lauschenden Socket zurück; die Einstellungen hängen am Objekt."""
    check_host(host)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(certfile, keyfile)
    srv = Server(socket.create_server((host, port)))
    srv.settings = (ctx, starttls, user, password, refuse)
    return srv


def accept_loop(srv):
    ctx, starttls, user, password, refuse = srv.settings
    while True:
        try:
            raw, _ = srv.accept()
        except OSError:
            return
        if starttls:
            threading.Thread(target=serve_client, args=(raw, user, password, ctx, refuse), daemon=True).start()
        else:
            try:
                conn = ctx.wrap_socket(raw, server_side=True)
            except (OSError, ssl.SSLError):
                raw.close()
                continue
            threading.Thread(target=serve_client, args=(conn, user, password, None, refuse), daemon=True).start()


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=3465)
    p.add_argument("--certfile", required=True)
    p.add_argument("--keyfile", required=True)
    p.add_argument("--starttls", action="store_true")
    p.add_argument("--refuse", action="store_true")
    p.add_argument("--user", default="test")
    p.add_argument("--password", default="test")
    a = p.parse_args(argv)
    srv = make_server(a.host, a.port, a.certfile, a.keyfile, a.starttls, a.user, a.password, a.refuse)
    print(f"SMTP auf {a.host}:{a.port} ({'STARTTLS' if a.starttls else 'TLS'}), nur Anmeldungen", flush=True)
    accept_loop(srv)


if __name__ == "__main__":
    main()
