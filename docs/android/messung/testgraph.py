"""Täuscht eine kleine Microsoft-Graph-Mail-API vor (HTTPS auf 127.0.0.1) für Messungen der Android-App.

Aufruf: python testgraph.py --port 8443 --certfile cert.pem --keyfile key.pem --count 3000 --days 90

Lauscht nur auf 127.0.0.1, alles im Speicher, alle Inhalte erfunden. Nur Standardbibliothek.
Jedes `Authorization: Bearer ...` wird akzeptiert. Mail-IDs bleiben beim Verschieben gleich.

Steuerbefehle (POST, nur von 127.0.0.1):
  /_control/deliver[?folder=inbox]   neue ungelesene Mail
  /_control/move?id=..&folder=..     Mail verschieben
  /_control/read?id=..               als gelesen markieren
  /_control/delete?id=..             löschen
  /_control/gone                     nächste Antwort 410 (syncStateNotFound)
  /_control/throttle?seconds=120     bis zum Ablauf antwortet alles mit 429 + Retry-After
  /_control/drop                     nächste Antwort wird mitten im Body abgebrochen
  /_control/state                    JSON: Zähler je Ordner, dazu "sent" (angenommene Mails)

Senden (nur mit --accept <ordner>; sonst antworten die Schreibwege mit 403):
  POST /me/messages (text/plain, Base64-MIME) legt einen Entwurf an; Anhänge einzeln oder über eine
  Upload-Sitzung; POST .../send nimmt ihn an (202), verschiebt ihn unter derselben ID nach "Sent Items"
  und legt die MIME als .eml (Anhänge als .attN) im Ordner ab.
  --cut before-send|after-send   Verbindung beim /send ohne Antwort schließen, entweder ohne die Mail
                                 anzunehmen oder nach dem Annehmen
  --cut-every <n>                nur jedes n-te /send abbrechen (Vorgabe 1)
"""

import argparse
import base64
import email
import os
import uuid
import json
import math
import re
import socket
import ssl
import threading
import time
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlsplit

ALLOWED_HOST = "127.0.0.1"
FOLDER_PAGE = 4
DEFAULT_PAGE = 10
BATCH_MAX = 20
ROOT_ID = "fld-msgfolderroot"

# Schlüssel, Anzeigename, Elternschlüssel, Well-known?
FOLDERS = [
    ("inbox", "Inbox", None, True),
    ("archive", "Archive", None, True),
    ("deleteditems", "Deleted Items", None, True),
    ("sentitems", "Sent Items", None, True),
    ("drafts", "Drafts", None, True),
    ("junkemail", "Junk Email", None, True),
    ("projekte", "Projekte", None, False),
    ("projekte2024", "Jahr 2024", "projekte", False),
]
WELLKNOWN = {k for k, _, _, w in FOLDERS if w}
SENDERS = [("Anna Beispiel", "anna@example.test"), ("Bernd Muster", "bernd@example.test"),
           ("Clara Probe", "clara@example.test"), ("Dieter Test", "dieter@example.test"),
           ("Emma Erfunden", "emma@example.test")]


def check_host(host):
    """Nur 127.0.0.1 ist erlaubt; alles andere beendet den Start."""
    if host != ALLOWED_HOST:
        raise SystemExit(f"Verweigert: nur {ALLOWED_HOST} ist erlaubt, nicht {host!r}.")
    return host


def iso(dt):
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def parse_iso(text):
    return datetime.fromisoformat(text.replace("Z", "+00:00")).astimezone(timezone.utc)


class Abort(Exception):
    """Die Verbindung wird ohne Antwort geschlossen."""


class ApiError(Exception):
    def __init__(self, status, code, headers=None):
        super().__init__(code)
        self.status, self.code, self.headers = status, code, headers or {}


def encode_token(obj):
    return base64.urlsafe_b64encode(json.dumps(obj).encode()).decode().rstrip("=")


def decode_token(text):
    try:
        return json.loads(base64.urlsafe_b64decode(text + "=" * (-len(text) % 4)))
    except Exception:
        raise ApiError(410, "syncStateNotFound")


class GraphState:
    def __init__(self, count=100, days=90, now=None, accept_dir=None, cut=None, cut_every=1):
        if cut not in (None, "before-send", "after-send"):
            raise SystemExit("--cut: before-send oder after-send")
        if cut and not accept_dir:
            raise SystemExit("--cut braucht --accept")
        self.accept_dir, self.cut, self.cut_every = accept_dir, cut, max(1, cut_every)
        self.sends = 0
        self.sent = 0
        self.drafts_made = 0
        self.uploads = {}
        self.lock = threading.RLock()
        self.clock = lambda: now or datetime.now(timezone.utc)
        self.seq = 0
        self.log = []  # (seq, folderkey, id, 'c'|'r')
        self.messages = {}
        self.next_n = 0
        self.gone = False
        self.drop = False
        self.throttle_until = 0.0
        self.folders = {k: {"id": "fld-" + k, "name": n, "parent": p} for k, n, p, _ in FOLDERS}
        step = timedelta(days=days) / max(count, 1)
        start = self.clock()
        for i in range(count):
            self._add("inbox", start - step * i, read=i % 3 != 0, flagged=i % 11 == 0)
        for key, n in (("archive", max(3, count // 10)), ("deleteditems", 2), ("sentitems", 3),
                       ("drafts", 2), ("junkemail", 2), ("projekte2024", 3)):
            for i in range(n):
                self._add(key, start - timedelta(hours=3 * (i + 1)), read=True, flagged=False)
        self.log.clear()

    def _add(self, folder, received, read, flagged):
        n = self.next_n
        self.next_n += 1
        name, addr = SENDERS[n % len(SENDERS)]
        att = []
        if n % 7 == 0:
            att.append({"id": f"att-{n}-1", "name": f"anhang-{n}.pdf", "size": 1000 + n, "isInline": False})
            if n % 14 == 0:
                att.append({"id": f"att-{n}-2", "name": f"bild-{n}.png", "size": 200 + n, "isInline": True})
        html = n % 4 != 3
        content = (f"<html><body><h1>Testmail {n}</h1><p>Erfundener Inhalt, Umlaute: äöüß.</p></body></html>"
                   if html else f"Testmail {n}\nErfundener Text, Umlaute: äöüß.\n")
        mid = f"AAMk-{n:05d}"
        self.messages[mid] = {
            "id": mid, "folder": folder, "received": received, "read": read, "flagged": flagged,
            "subject": f"Testmail {n}", "from": (name, addr), "to": ["test@example.test"],
            "cc": ["cc@example.test"] if n % 5 == 0 else [], "html": html, "content": content,
            "attachments": att, "internetMessageId": f"<testgraph-{n}@example.test>",
            "conversation": f"conv-{n // 3}",
        }
        self._log(folder, mid, "c")
        return mid

    def _log(self, folder, mid, kind):
        self.seq += 1
        self.log.append((self.seq, folder, mid, kind))

    # ---- Abfragen ----

    def messages_in(self, folder):
        with self.lock:
            return sorted((m for m in self.messages.values() if m["folder"] == folder),
                          key=lambda m: m["received"], reverse=True)

    def folder_key(self, name):
        n = unquote(name)
        if n.lower() in WELLKNOWN:
            return n.lower()
        for k, f in self.folders.items():
            if f["id"] == n:
                return k
        raise ApiError(404, "ErrorItemNotFound")

    def folder_json(self, key):
        f = self.folders[key]
        msgs = self.messages_in(key)
        return {"id": f["id"], "displayName": f["name"],
                "parentFolderId": self.folders[f["parent"]]["id"] if f["parent"] else ROOT_ID,
                "totalItemCount": len(msgs), "unreadItemCount": sum(1 for m in msgs if not m["read"]),
                "childFolderCount": sum(1 for g in self.folders.values() if g["parent"] == key)}

    def mail_json(self, m):
        def rec(a):
            return {"emailAddress": {"name": a.split("@")[0], "address": a}}
        return {"id": m["id"], "subject": m["subject"],
                "from": {"emailAddress": {"name": m["from"][0], "address": m["from"][1]}},
                "toRecipients": [rec(a) for a in m["to"]], "ccRecipients": [rec(a) for a in m["cc"]],
                "receivedDateTime": iso(m["received"]), "isRead": m["read"],
                "flag": {"flagStatus": "flagged" if m["flagged"] else "notFlagged"},
                "hasAttachments": bool(m["attachments"]), "internetMessageId": m["internetMessageId"],
                "conversationId": m["conversation"],
                "body": {"contentType": "html" if m["html"] else "text", "content": m["content"]},
                "parentFolderId": self.folders[m["folder"]]["id"], "isDraft": m["folder"] == "drafts",
                "internetMessageHeaders": m.get("headers", [])}

    def get_message(self, mid):
        m = self.messages.get(unquote(mid))
        if m is None:
            raise ApiError(404, "ErrorItemNotFound")
        return m

    # ---- Änderungen ----

    def deliver(self, folder="inbox"):
        with self.lock:
            return self._add(folder, self.clock(), read=False, flagged=False)

    def move(self, mid, folder):
        with self.lock:
            m = self.get_message(mid)
            key = self.folder_key(folder)
            if key != m["folder"]:
                self._log(m["folder"], m["id"], "r")
                m["folder"] = key
                self._log(key, m["id"], "c")
            return m

    def set_read(self, mid, read=True):
        with self.lock:
            m = self.get_message(mid)
            m["read"] = read
            self._log(m["folder"], m["id"], "c")

    def set_flag(self, mid, flagged):
        with self.lock:
            m = self.get_message(mid)
            m["flagged"] = flagged
            self._log(m["folder"], m["id"], "c")

    def delete(self, mid):
        with self.lock:
            m = self.get_message(mid)
            self._log(m["folder"], m["id"], "r")
            del self.messages[m["id"]]

    # ---- Senden ----

    def create_draft(self, mime):
        """Legt einen Entwurf aus MIME-Bytes an. Message-ID und X-Prudii-Id bleiben, wie sie in der MIME stehen."""
        with self.lock:
            msg = email.message_from_bytes(mime)
            self.drafts_made += 1
            mid = f"AAMk-d{self.drafts_made:05d}-{uuid.uuid4().hex[:6]}"
            headers = [{"name": k, "value": str(v)} for k, v in msg.items()]
            self.messages[mid] = {
                "id": mid, "folder": "drafts", "received": self.clock(), "read": True, "flagged": False,
                "subject": "(Entwurf)", "from": ("Test", "test@example.test"), "to": [], "cc": [], "html": False,
                "content": "", "attachments": [], "internetMessageId": (msg.get("Message-ID") or "").strip(),
                "conversation": "conv-send", "mime": bytes(mime), "headers": headers, "files": []}
            self._log("drafts", mid, "c")
            return mid

    def send_draft(self, mid):
        """/send: nimmt den Entwurf an. Gibt zurück, ob die Verbindung ohne Antwort enden soll."""
        with self.lock:
            m = self.get_message(mid)
            if m["folder"] != "drafts" or "mime" not in m:
                raise ApiError(404, "ErrorItemNotFound")
            self.sends += 1
            cut = self.cut is not None and self.sends % self.cut_every == 0
            if cut and self.cut == "before-send":
                raise Abort()
            self._store(m)
            self.move(mid, "sentitems")
            self.sent += 1
            if cut:
                raise Abort()

    def _store(self, m):
        if not self.accept_dir:
            return
        base = os.path.join(self.accept_dir, f"{self.sent + 1:05d}-{uuid.uuid4().hex[:8]}")
        with open(base + ".eml", "wb") as out:
            out.write(m["mime"])
        for i, f in enumerate(m["files"], 1):
            if os.path.exists(f):
                os.replace(f, f"{base}.att{i}")

    def counts(self):
        with self.lock:
            return {"folders": {k: {"total": len(self.messages_in(k)),
                                    "unread": sum(1 for m in self.messages_in(k) if not m["read"])}
                                for k in self.folders},
                    "seq": self.seq, "sent": self.sent}

    # ---- Seiten ----

    def items(self, t):
        """Die Einträge einer Delta- oder Mailliste nach Token t (nach Auswahl noch nicht gekürzt)."""
        f = t["f"]
        if t["k"] == "d":
            last = {}
            for seq, folder, mid, kind in self.log:
                if folder == f and t["from"] < seq <= t["end"]:
                    last[mid] = kind
            out = []
            for mid, kind in last.items():
                m = self.messages.get(mid)
                if kind == "r" and not (m and m["folder"] == f):
                    out.append({"id": mid, "@removed": {"reason": "deleted"}})
                elif m and m["folder"] == f:
                    out.append(m)
            return out
        msgs = self.messages_in(f)
        if t.get("since"):
            msgs = [m for m in msgs if m["received"] >= parse_iso(t["since"])]
        if t.get("before"):
            msgs = [m for m in msgs if m["received"] <= parse_iso(t["before"])]
        return msgs


def select_fields(obj, select):
    if not select:
        return obj
    keep = set(select) | {"id", "@removed"}
    return {k: v for k, v in obj.items() if k in keep}


FILTER_RE = re.compile(r"receivedDateTime\s+(ge|le)\s+(\S+)")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    state = None
    scheme = "https"

    def log_message(self, *args):
        pass

    do_GET = do_POST = do_PATCH = do_DELETE = do_PUT = lambda self: self.dispatch()

    def dispatch(self):
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        u = urlsplit(self.path)
        query = {k: v[0] for k, v in parse_qs(u.query, keep_blank_values=True).items()}
        try:
            if u.path.startswith("/_upload/"):
                status, body, headers = self.upload(u.path[len("/_upload/"):], raw)
            elif u.path.startswith("/_control/"):
                status, body, headers = self.control(u.path[len("/_control/"):], query)
            else:
                status, body, headers = self.api(self.command, u.path, query, raw)
        except ApiError as e:
            status, body, headers = e.status, {"error": {"code": e.code, "message": e.code}}, e.headers
        except Abort:
            self.close_connection = True
            try:
                self.connection.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            return
        self.respond(status, body, headers)

    def respond(self, status, body, headers=None):
        data = b"" if body is None else json.dumps(body).encode()
        cut = False
        with self.state.lock:
            if self.state.drop and data and not self.path.startswith("/_control/"):
                self.state.drop = False
                cut = True
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        for k, v in (headers or {}).items():
            self.send_header(k, str(v))
        self.end_headers()
        if cut:
            self.wfile.write(data[:len(data) // 2])
            self.wfile.flush()
            self.close_connection = True
            try:
                self.connection.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            return
        self.wfile.write(data)

    def base(self):
        return f"{self.scheme}://{self.headers.get('Host') or ALLOWED_HOST}"

    # ---- Steuerung ----

    def control(self, name, q):
        if self.client_address[0] != ALLOWED_HOST:
            raise ApiError(403, "forbidden")
        s = self.state
        if name == "deliver":
            return 200, {"id": s.deliver(q.get("folder", "inbox"))}, {}
        if name == "move":
            return 200, {"id": s.move(q.get("id", ""), q.get("folder", "")).get("id")}, {}
        if name == "read":
            s.set_read(q.get("id", ""))
        elif name == "delete":
            s.delete(q.get("id", ""))
        elif name == "gone":
            s.gone = True
        elif name == "throttle":
            s.throttle_until = time.time() + float(q.get("seconds", "60"))
        elif name == "drop":
            s.drop = True
        elif name == "state":
            return 200, s.counts(), {}
        else:
            raise ApiError(404, "unknownControl")
        return 200, {"ok": True}, {}

    def need_accept(self):
        if not self.state.accept_dir:
            raise ApiError(403, "ErrorAccessDenied")

    def upload(self, sid, raw):
        """PUT einer Upload-Sitzung: 202 bis zum letzten Stück, dann 201."""
        s = self.state
        with s.lock:
            up = s.uploads.get(sid)
            if up is None or self.command != "PUT":
                raise ApiError(404, "ErrorItemNotFound")
            m = re.match(r"bytes (\d+)-(\d+)/(\d+)$", self.headers.get("Content-Range") or "")
            if not m:
                raise ApiError(400, "BadRequest")
            start, end, total = map(int, m.groups())
            if start != up["got"] or end - start + 1 != len(raw):
                raise ApiError(416, "InvalidContentRange")
            os.makedirs(s.accept_dir, exist_ok=True)
            with open(up["path"], "ab") as out:
                out.write(raw)
            up["got"] = end + 1
            if up["got"] >= total:
                return 201, {"id": "att-" + sid}, {}
            return 202, {"nextExpectedRanges": [f"{up['got']}-{total - 1}"]}, {}

    # ---- API ----

    def api(self, method, path, q, raw):
        s = self.state
        if not (self.headers.get("Authorization") or "").startswith("Bearer "):
            raise ApiError(401, "InvalidAuthenticationToken")
        with s.lock:
            left = s.throttle_until - time.time()
            if left > 0:
                raise ApiError(429, "ApplicationThrottled", {"Retry-After": max(1, math.ceil(left))})
            if s.gone:
                s.gone = False
                raise ApiError(410, "syncStateNotFound")
            return self.route(method, path, q, raw, self.headers.get("Prefer") or "")

    def route(self, method, path, q, raw, prefer):
        s = self.state
        seg = [x for x in path.split("/") if x]
        if not seg or seg[0] != "v1.0":
            raise ApiError(404, "ErrorInvalidRequest")
        seg = seg[1:]
        select = [x for x in q.get("$select", "").split(",") if x]
        if seg == ["$batch"] and method == "POST":
            return 200, self.batch(raw), {}
        if seg[:2] == ["me", "mailFolders"]:
            if len(seg) == 2 and method == "GET":
                return 200, self.folder_page(None, q, select), {}
            key = s.folder_key(seg[2])
            if len(seg) == 3 and method == "GET":
                return 200, select_fields(s.folder_json(key), select), {}
            if seg[3:] == ["childFolders"] and method == "GET":
                return 200, self.folder_page(key, q, select), {}
            if seg[3:] == ["messages", "delta"] and method == "GET":
                return 200, self.mail_page(key, q, select, prefer, delta=True), {}
            if seg[3:] == ["messages"] and method == "GET":
                return 200, self.mail_page(key, q, select, prefer, delta=False), {}
        if seg == ["me", "messages"]:
            if method == "POST":
                self.need_accept()
                if not (self.headers.get("Content-Type") or "").startswith("text/plain"):
                    raise ApiError(400, "BadRequest")
                try:
                    mime = base64.b64decode(raw, validate=False)
                except ValueError:
                    raise ApiError(400, "BadRequest")
                mid = s.create_draft(mime)
                return 201, {"id": mid, "isDraft": True}, {}
            if method == "GET":
                f = re.search(r"internetMessageId eq '((?:[^']|'')*)'", q.get("$filter", ""))
                found = [m for m in s.messages.values()
                         if f and m["internetMessageId"] == f.group(1).replace("''", "'")]
                return 200, {"value": [select_fields(s.mail_json(m), select) for m in found[:int(q.get("$top") or 10)]]}, {}
        if seg[:2] == ["me", "messages"] and len(seg) >= 3:
            mid = seg[2]
            if len(seg) == 3:
                if method == "GET":
                    return 200, select_fields(s.mail_json(s.get_message(mid)), select), {}
                if method == "DELETE":
                    s.delete(mid)
                    return 204, None, {}
                if method == "PATCH":
                    body = json.loads(raw or b"{}")
                    if "isRead" in body:
                        s.set_read(mid, bool(body["isRead"]))
                    if "flag" in body:
                        s.set_flag(mid, (body["flag"] or {}).get("flagStatus") == "flagged")
                    return 200, s.mail_json(s.get_message(mid)), {}
            if seg[3:] == ["send"] and method == "POST":
                self.need_accept()
                s.send_draft(mid)
                return 202, None, {}
            if seg[3:] == ["attachments"] and method == "POST":
                self.need_accept()
                m = s.get_message(mid)
                item = json.loads(raw or b"{}")
                path = os.path.join(s.accept_dir, f"att-{uuid.uuid4().hex[:8]}.part")
                os.makedirs(s.accept_dir, exist_ok=True)
                with open(path, "wb") as out:
                    out.write(base64.b64decode(item.get("contentBytes", "")))
                m["files"].append(path)
                return 201, {"id": "att-" + uuid.uuid4().hex[:6]}, {}
            if seg[3:] == ["attachments", "createUploadSession"] and method == "POST":
                self.need_accept()
                m = s.get_message(mid)
                sid = uuid.uuid4().hex
                path = os.path.join(s.accept_dir, f"up-{sid[:8]}.part")
                s.uploads[sid] = {"got": 0, "path": path}
                m["files"].append(path)
                return 200, {"uploadUrl": f"{self.base()}/_upload/{sid}"}, {}
            if seg[3:] == ["move"] and method == "POST":
                dest = json.loads(raw or b"{}").get("destinationId", "")
                return 200, s.mail_json(s.move(mid, dest)), {}
            if seg[3:] == ["attachments"] and method == "GET":
                return 200, {"value": [select_fields(a, select) for a in s.get_message(mid)["attachments"]]}, {}
        raise ApiError(404, "ErrorInvalidRequest")

    def batch(self, raw):
        try:
            reqs = json.loads(raw or b"{}").get("requests", [])
        except ValueError:
            raise ApiError(400, "BadRequest")
        if not isinstance(reqs, list) or len(reqs) > BATCH_MAX:
            raise ApiError(400, "BadRequest")
        out = []
        for r in reqs:
            u = urlsplit(r.get("url", ""))
            q = {k: v[0] for k, v in parse_qs(u.query, keep_blank_values=True).items()}
            try:
                st, body, hdr = self.route(r.get("method", "GET"), "/v1.0" + u.path, q, b"", "")
            except ApiError as e:
                st, body, hdr = e.status, {"error": {"code": e.code, "message": e.code}}, e.headers
            out.append({"id": r.get("id"), "status": st,
                        "headers": {"Content-Type": "application/json", **{k: str(v) for k, v in hdr.items()}},
                        "body": body})
        return {"responses": out}

    def folder_page(self, parent, q, select):
        keys = [k for k, f in self.state.folders.items() if f["parent"] == parent]
        off = int(q.get("$skiptoken", "0") or 0)
        page = keys[off:off + FOLDER_PAGE]
        body = {"value": [select_fields(self.state.folder_json(k), select) for k in page]}
        if off + FOLDER_PAGE < len(keys):
            path = "/v1.0/me/mailFolders" + (f"/{self.state.folders[parent]['id']}/childFolders" if parent else "")
            body["@odata.nextLink"] = f"{self.base()}{path}?$skiptoken={off + FOLDER_PAGE}"
        return body

    def mail_page(self, key, q, select, prefer, delta):
        s = self.state
        m = re.search(r"odata\.maxpagesize=(\d+)", prefer)
        token = q.get("$skiptoken") or q.get("$deltatoken")
        if token:
            t = decode_token(token)
            if t.get("f") != key:
                raise ApiError(410, "syncStateNotFound")
            if "$deltatoken" in q:
                t = dict(t, off=0, end=s.seq)
        elif delta:
            t = {"k": "i", "f": key, "off": 0, "end": s.seq, "from": 0, "sel": select, "sz": DEFAULT_PAGE}
            f = FILTER_RE.search(q.get("$filter", ""))
            if f and f.group(1) == "ge":
                t["since"] = f.group(2)
        else:
            f = FILTER_RE.search(q.get("$filter", ""))
            t = {"k": "o", "f": key, "off": 0, "end": s.seq, "from": 0, "sel": select,
                 "sz": int(q.get("$top") or DEFAULT_PAGE)}
            if f and f.group(1) == "le":
                t["before"] = f.group(2)
        if m:
            t["sz"] = int(m.group(1))
        if "$deltatoken" in q:
            t["k"] = "d"
        # Folgeseiten einer Delta-Runde behalten ihre Art; ein Delta-Token startet eine neue Runde.
        items = s.items(t)
        size = max(1, t["sz"])
        page = items[t["off"]:t["off"] + size]
        value = []
        for it in page:
            value.append(it if "@removed" in it else select_fields(s.mail_json(it), t.get("sel")))
        body = {"value": value}
        path = f"/v1.0/me/mailFolders/{s.folders[key]['id']}/messages" + ("/delta" if delta else "")
        if t["off"] + size < len(items):
            nxt = dict(t, off=t["off"] + size)
            body["@odata.nextLink"] = f"{self.base()}{path}?$skiptoken={encode_token(nxt)}"
        elif delta:
            nxt = {"k": "d", "f": key, "off": 0, "end": t["end"], "from": t["end"], "sel": t.get("sel"), "sz": t["sz"]}
            body["@odata.deltaLink"] = f"{self.base()}{path}?$deltatoken={encode_token(nxt)}"
        return body


def make_server(state, host, port, certfile=None, keyfile=None):
    """Baut den Server (noch ohne serve_forever). Ohne Zertifikat ohne TLS (nur für Tests)."""
    check_host(host)
    handler = type("BoundHandler", (Handler,), {"state": state, "scheme": "https" if certfile else "http"})
    server = ThreadingHTTPServer((host, port), handler)
    server.daemon_threads = True
    if certfile:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(certfile, keyfile)
        server.socket = ctx.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    return server


def main(argv=None):
    p = argparse.ArgumentParser(description="Vorgetäuschte Graph-Mail-API auf 127.0.0.1.")
    p.add_argument("--host", default=ALLOWED_HOST)
    p.add_argument("--port", type=int, default=8443)
    p.add_argument("--certfile")
    p.add_argument("--keyfile")
    p.add_argument("--count", type=int, default=100)
    p.add_argument("--days", type=int, default=90)
    p.add_argument("--accept")
    p.add_argument("--cut")
    p.add_argument("--cut-every", type=int, default=1)
    a = p.parse_args(argv)
    check_host(a.host)
    if a.accept:
        os.makedirs(a.accept, exist_ok=True)
    server = make_server(GraphState(a.count, a.days, accept_dir=a.accept, cut=a.cut, cut_every=a.cut_every), a.host, a.port, a.certfile, a.keyfile or a.certfile)
    print(f"Graph-Testserver auf {a.host}:{server.server_address[1]}, {a.count} Mails im Posteingang", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
