"""Tests für testgraph.py (nur Standardbibliothek). Aufruf: python test_testgraph.py"""

import http.client
import json
import os
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest
from urllib.parse import urlsplit

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import testgraph  # noqa: E402

HDR = {"Authorization": "Bearer erfunden", "Prefer": 'IdType="ImmutableId"'}


def find_openssl():
    for cand in (shutil.which("openssl"), "/ucrt64/bin/openssl", "C:/msys64/ucrt64/bin/openssl.exe"):
        if cand and os.path.exists(cand):
            return cand
    return None


class Base(unittest.TestCase):
    count = 12

    def setUp(self):
        self.state = testgraph.GraphState(count=self.count, days=10)
        self.server = testgraph.make_server(self.state, "127.0.0.1", 0)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def call(self, method, path, body=None, headers=None, raw=False):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = dict(HDR if headers is None else headers)
        data = None
        if body is not None:
            data = json.dumps(body)
            h["Content-Type"] = "application/json"
        conn.request(method, path, body=data, headers=h)
        resp = conn.getresponse()
        payload = resp.read()
        conn.close()
        if raw:
            return resp, payload
        return resp.status, (json.loads(payload) if payload else None), resp

    def get(self, path, **kw):
        return self.call("GET", path, **kw)

    def control(self, path):
        st, body, _ = self.call("POST", "/_control/" + path, headers={})
        self.assertEqual(st, 200, body)
        return body

    def follow(self, link, prefer=None):
        u = urlsplit(link)
        self.assertEqual(u.netloc, f"127.0.0.1:{self.port}")
        h = dict(HDR)
        if prefer:
            h["Prefer"] += f", odata.maxpagesize={prefer}"
        return self.get(u.path + "?" + u.query, headers=h)

    def delta_all(self, first, size=5):
        """Alle Seiten; liefert (items, deltaLink, Seitenzahl)."""
        h = dict(HDR)
        h["Prefer"] += f", odata.maxpagesize={size}"
        st, body, _ = self.get(first, headers=h)
        items, pages = [], 0
        while True:
            self.assertEqual(st, 200, body)
            pages += 1
            items += body["value"]
            if "@odata.nextLink" in body:
                st, body, _ = self.follow(body["@odata.nextLink"], size)
            else:
                return items, body["@odata.deltaLink"], pages

    INBOX_DELTA = "/v1.0/me/mailFolders/inbox/messages/delta?%24select=id&%24filter=receivedDateTime%20ge%202000-01-01T00:00:00Z"


class DeltaTests(Base):
    def test_two_pages_then_only_changes(self):
        items, link, pages = self.delta_all(self.INBOX_DELTA, size=7)
        self.assertEqual(pages, 2)
        self.assertEqual(len(items), 12)
        items, link2, pages = self.delta_all(link and urlsplit(link).path + "?" + urlsplit(link).query)
        self.assertEqual((items, pages), ([], 1))
        self.control("deliver")
        items, link3, _ = self.delta_all(urlsplit(link2).path + "?" + urlsplit(link2).query)
        self.assertEqual(len(items), 1)
        self.assertNotIn("@removed", items[0])

    def test_move_gives_removed_and_same_id_elsewhere(self):
        _, inbox_link, _ = self.delta_all(self.INBOX_DELTA)
        arch = "/v1.0/me/mailFolders/archive/messages/delta?%24select=id,parentFolderId"
        _, arch_link, _ = self.delta_all(arch)
        victim = self.state.messages_in("inbox")[0]["id"]
        self.control(f"move?id={victim}&folder=archive")
        items, _, _ = self.delta_all(urlsplit(inbox_link).path + "?" + urlsplit(inbox_link).query)
        self.assertEqual(items, [{"id": victim, "@removed": {"reason": "deleted"}}])
        items, _, _ = self.delta_all(urlsplit(arch_link).path + "?" + urlsplit(arch_link).query)
        self.assertEqual([i["id"] for i in items], [victim])
        self.assertEqual(items[0]["parentFolderId"], "fld-archive")

    def test_api_move_keeps_id(self):
        victim = self.state.messages_in("inbox")[1]["id"]
        st, body, _ = self.call("POST", f"/v1.0/me/messages/{victim}/move", {"destinationId": "fld-archive"})
        self.assertEqual((st, body["id"]), (200, victim))
        st, body, _ = self.get(f"/v1.0/me/messages/{victim}?%24select=parentFolderId,isRead,flag")
        self.assertEqual(body["parentFolderId"], "fld-archive")

    def test_delete_and_read(self):
        _, link, _ = self.delta_all(self.INBOX_DELTA)
        ids = [m["id"] for m in self.state.messages_in("inbox")]
        st, _, _ = self.call("DELETE", f"/v1.0/me/messages/{ids[0]}")
        self.assertEqual(st, 204)
        st, _, _ = self.call("PATCH", f"/v1.0/me/messages/{ids[1]}", {"isRead": True})
        self.assertEqual(st, 200)
        st, _, _ = self.call("PATCH", f"/v1.0/me/messages/{ids[2]}", {"flag": {"flagStatus": "flagged"}})
        self.assertEqual(st, 200)
        items, _, _ = self.delta_all(urlsplit(link).path + "?" + urlsplit(link).query)
        got = {i["id"]: i for i in items}
        self.assertIn("@removed", got[ids[0]])
        self.assertIn(ids[1], got)
        self.assertIn(ids[2], got)

    def test_full_mail_fields_and_older(self):
        sel = "subject,from,toRecipients,ccRecipients,receivedDateTime,isRead,flag,hasAttachments,internetMessageId,body,parentFolderId"
        st, body, _ = self.get(f"/v1.0/me/mailFolders/inbox/messages/delta?%24select={sel}&%24filter=receivedDateTime%20ge%202000-01-01T00:00:00Z&%24orderby=receivedDateTime%20desc")
        self.assertEqual(st, 200)
        m = body["value"][0]
        for k in ("subject", "from", "body", "receivedDateTime", "isRead", "flag", "parentFolderId", "internetMessageId"):
            self.assertIn(k, m)
        self.assertIn("@", m["from"]["emailAddress"]["address"])
        dates = [x["receivedDateTime"] for x in body["value"]]
        self.assertEqual(dates, sorted(dates, reverse=True))
        st, body, _ = self.get("/v1.0/me/mailFolders/inbox/messages?%24select=id&%24filter=receivedDateTime%20le%202099-01-01T00:00:00Z&%24orderby=receivedDateTime%20desc&%24top=5")
        self.assertEqual((st, len(body["value"])), (200, 5))
        self.assertIn("@odata.nextLink", body)


class FolderTests(Base):
    def test_folders_two_pages_and_children(self):
        names, link = [], "/v1.0/me/mailFolders?%24top=100"
        pages = 0
        while link:
            st, body, _ = self.get(link)
            self.assertEqual(st, 200)
            pages += 1
            names += [(f["id"], f["childFolderCount"]) for f in body["value"]]
            nxt = body.get("@odata.nextLink")
            link = urlsplit(nxt).path + "?" + urlsplit(nxt).query if nxt else None
        self.assertEqual(pages, 2)
        parent = [i for i, c in names if c > 0]
        self.assertEqual(len(parent), 1)
        st, body, _ = self.get(f"/v1.0/me/mailFolders/{parent[0]}/childFolders?%24top=100")
        self.assertEqual((st, len(body["value"])), (200, 1))

    def test_wellknown(self):
        for n in ("inbox", "archive", "deleteditems", "sentitems", "drafts", "junkemail"):
            st, body, _ = self.get(f"/v1.0/me/mailFolders/{n}?%24select=id")
            self.assertEqual(st, 200)
            self.assertEqual(body["id"], "fld-" + n)
        st, _, _ = self.get("/v1.0/me/mailFolders/nichtda?%24select=id")
        self.assertEqual(st, 404)


class ErrorTests(Base):
    def test_no_token_401(self):
        st, _, _ = self.get("/v1.0/me/mailFolders", headers={})
        self.assertEqual(st, 401)

    def test_gone_once(self):
        self.control("gone")
        st, body, _ = self.get(self.INBOX_DELTA)
        self.assertEqual(st, 410)
        self.assertEqual(body["error"]["code"], "syncStateNotFound")
        st, _, _ = self.get(self.INBOX_DELTA)
        self.assertEqual(st, 200)

    def test_throttle(self):
        self.control("throttle?seconds=120")
        for _ in range(3):
            st, _, resp = self.get(self.INBOX_DELTA)
            self.assertEqual(st, 429)
            self.assertTrue(0 < int(resp.getheader("Retry-After")) <= 120)
        self.state.throttle_until = 0
        st, _, _ = self.get(self.INBOX_DELTA)
        self.assertEqual(st, 200)

    def test_drop_cuts_body(self):
        self.control("drop")
        with self.assertRaises((http.client.IncompleteRead, http.client.HTTPException, ConnectionError)):
            self.get(self.INBOX_DELTA)
        st, _, _ = self.get(self.INBOX_DELTA)
        self.assertEqual(st, 200)

    def test_state(self):
        st = self.control("state")
        self.assertEqual(st["folders"]["inbox"]["total"], 12)


class BatchTests(Base):
    def test_batch_mixed(self):
        ids = [m["id"] for m in self.state.messages_in("inbox")][:2]
        reqs = [
            {"id": "0", "method": "GET", "url": f"/me/messages/{ids[0]}?$select=parentFolderId,isRead,flag", "headers": {"Prefer": "x"}},
            {"id": "1", "method": "GET", "url": "/me/messages/gibtsnicht?$select=parentFolderId,isRead,flag"},
            {"id": "2", "method": "GET", "url": f"/me/messages/{ids[1]}/attachments?$select=name,size,isInline"},
        ]
        st, body, _ = self.call("POST", "/v1.0/$batch", {"requests": reqs})
        self.assertEqual(st, 200)
        by = {r["id"]: r for r in body["responses"]}
        self.assertEqual(by["0"]["status"], 200)
        self.assertEqual(by["0"]["body"]["parentFolderId"], "fld-inbox")
        self.assertEqual(by["1"]["status"], 404)
        self.assertEqual(by["2"]["status"], 200)
        self.assertIn("value", by["2"]["body"])

    def test_batch_too_many(self):
        reqs = [{"id": str(i), "method": "GET", "url": "/me/messages/x"} for i in range(21)]
        st, _, _ = self.call("POST", "/v1.0/$batch", {"requests": reqs})
        self.assertEqual(st, 400)

    def test_attachments_exist(self):
        found = [m for m in self.state.messages_in("inbox") if m["attachments"]]
        self.assertTrue(found)
        st, body, _ = self.get(f"/v1.0/me/messages/{found[0]['id']}/attachments?%24select=name,size,isInline")
        self.assertTrue(body["value"][0]["name"])


class HostTests(unittest.TestCase):
    def test_only_loopback(self):
        self.assertEqual(testgraph.check_host("127.0.0.1"), "127.0.0.1")
        for h in ("0.0.0.0", "localhost", "::1", "192.168.1.5", "", "::", "example.test"):
            with self.assertRaises(SystemExit):
                testgraph.check_host(h)

    def test_main_rejects_host(self):
        with self.assertRaises(SystemExit):
            testgraph.main(["--host", "0.0.0.0", "--port", "0"])


@unittest.skipUnless(find_openssl(), "openssl fehlt")
class HttpsTest(unittest.TestCase):
    def test_https(self):
        with tempfile.TemporaryDirectory() as d:
            cert, key = os.path.join(d, "c.pem"), os.path.join(d, "k.pem")
            subprocess.run([find_openssl(), "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key,
                            "-out", cert, "-days", "1", "-subj", "/CN=127.0.0.1",
                            "-addext", "subjectAltName=IP:127.0.0.1"], check=True, capture_output=True)
            state = testgraph.GraphState(count=3, days=2)
            server = testgraph.make_server(state, "127.0.0.1", 0, cert, key)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                ctx = ssl.create_default_context(cafile=cert)
                conn = http.client.HTTPSConnection("127.0.0.1", server.server_address[1], context=ctx, timeout=10)
                conn.request("GET", "/v1.0/me/mailFolders/inbox?%24select=id", headers=HDR)
                r = conn.getresponse()
                self.assertEqual(r.status, 200)
                self.assertEqual(json.loads(r.read())["id"], "fld-inbox")
                conn.request("GET", "/v1.0/me/mailFolders/inbox/messages/delta?%24select=id", headers=HDR)
                r = conn.getresponse()
                body = json.loads(r.read())
                self.assertTrue(body["@odata.deltaLink"].startswith("https://127.0.0.1:"))
                conn.close()
            finally:
                server.shutdown()
                server.server_close()


MIME = (b"Message-ID: <abc@example.test>\r\nX-Prudii-Id: abc\r\nSubject: x\r\n\r\nHallo\r\n")


class SendTest(unittest.TestCase):
    def start(self, **kw):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.state = testgraph.GraphState(count=3, days=1, accept_dir=self.dir, **kw)
        self.server = testgraph.make_server(self.state, "127.0.0.1", 0)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def req(self, method, path, body=b"", headers=None):
        import base64
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = {"Authorization": "Bearer erfunden", **(headers or {})}
        conn.request(method, path, body=body, headers=h)
        try:
            r = conn.getresponse()
            data = r.read()
        except (http.client.HTTPException, OSError):
            return None, None
        finally:
            conn.close()
        return r.status, (json.loads(data) if data else None)

    def draft(self, mime=MIME):
        import base64
        st, body = self.req("POST", "/v1.0/me/messages", base64.b64encode(mime), {"Content-Type": "text/plain"})
        self.assertEqual(st, 201)
        return body["id"]

    def emls(self):
        return [f for f in os.listdir(self.dir) if f.endswith(".eml")]

    def test_without_accept_writes_are_refused(self):
        state = testgraph.GraphState(count=3, days=1)
        server = testgraph.make_server(state, "127.0.0.1", 0)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        conn = http.client.HTTPConnection("127.0.0.1", server.server_address[1], timeout=10)
        conn.request("POST", "/v1.0/me/messages", body=b"", headers={"Authorization": "Bearer x", "Content-Type": "text/plain"})
        self.assertEqual(conn.getresponse().status, 403)

    def test_draft_send_moves_to_sent_with_same_id_and_stores_file(self):
        self.start()
        mid = self.draft()
        st, body = self.req("GET", f"/v1.0/me/messages/{mid}?$select=isDraft,parentFolderId")
        self.assertTrue(body["isDraft"])
        self.assertEqual(self.req("POST", f"/v1.0/me/messages/{mid}/send")[0], 202)
        st, body = self.req("GET", f"/v1.0/me/messages/{mid}?$select=isDraft")
        self.assertFalse(body["isDraft"])
        self.assertEqual(len(self.emls()), 1)
        with open(os.path.join(self.dir, self.emls()[0]), "rb") as f:
            self.assertEqual(f.read(), MIME)

    def test_find_by_message_id_and_own_header(self):
        self.start()
        mid = self.draft()
        st, body = self.req("GET", "/v1.0/me/messages?$filter=internetMessageId%20eq%20'%3Cabc@example.test%3E'&$select=id,isDraft")
        self.assertEqual([m["id"] for m in body["value"]], [mid])
        self.req("POST", f"/v1.0/me/messages/{mid}/send")
        st, body = self.req("GET", "/v1.0/me/mailFolders/sentitems/messages?$select=id,internetMessageHeaders&$top=50")
        found = [m for m in body["value"] if m["id"] == mid]
        self.assertIn("abc", [h["value"] for h in found[0]["internetMessageHeaders"]])

    def test_cut_before_send_accepts_nothing(self):
        self.start(cut="before-send")
        mid = self.draft()
        self.assertEqual(self.req("POST", f"/v1.0/me/messages/{mid}/send"), (None, None))
        self.assertEqual(self.emls(), [])
        self.assertTrue(self.req("GET", f"/v1.0/me/messages/{mid}?$select=isDraft")[1]["isDraft"])

    def test_cut_after_send_accepts_but_gives_no_answer(self):
        self.start(cut="after-send")
        mid = self.draft()
        self.assertEqual(self.req("POST", f"/v1.0/me/messages/{mid}/send"), (None, None))
        self.assertEqual(len(self.emls()), 1)
        self.assertFalse(self.req("GET", f"/v1.0/me/messages/{mid}?$select=isDraft")[1]["isDraft"])

    def test_cut_every_second(self):
        self.start(cut="after-send", cut_every=2)
        answers = []
        for _ in range(4):
            mid = self.draft()
            answers.append(self.req("POST", f"/v1.0/me/messages/{mid}/send")[0])
        self.assertEqual(answers, [202, None, 202, None])

    def test_upload_session_and_attachment_are_stored(self):
        self.start()
        mid = self.draft()
        import base64
        st, _ = self.req("POST", f"/v1.0/me/messages/{mid}/attachments",
                         json.dumps({"contentBytes": base64.b64encode(b"klein").decode()}).encode(),
                         {"Content-Type": "application/json"})
        self.assertEqual(st, 201)
        st, body = self.req("POST", f"/v1.0/me/messages/{mid}/attachments/createUploadSession", b"{}",
                            {"Content-Type": "application/json"})
        self.assertEqual(st, 200)
        path = body["uploadUrl"].split(str(self.port))[1]
        st, _ = self.req("PUT", path, b"x" * 10, {"Content-Range": "bytes 0-9/20"})
        self.assertEqual(st, 202)
        self.assertEqual(self.req("PUT", path, b"x" * 10, {"Content-Range": "bytes 0-9/20"})[0], 416)
        st, _ = self.req("PUT", path, b"y" * 10, {"Content-Range": "bytes 10-19/20"})
        self.assertEqual(st, 201)
        self.req("POST", f"/v1.0/me/messages/{mid}/send")
        atts = sorted(f for f in os.listdir(self.dir) if ".att" in f)
        self.assertEqual(len(atts), 2)
        sizes = sorted(os.path.getsize(os.path.join(self.dir, a)) for a in atts)
        self.assertEqual(sizes, [5, 20])


if __name__ == "__main__":
    unittest.main()
