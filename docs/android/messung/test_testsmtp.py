"""Tests für testsmtp.py (nur Standardbibliothek). Aufruf: python test_testsmtp.py"""

import io
import os
import shutil
import smtplib
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import testsmtp  # noqa: E402


def find_openssl():
    for cand in (shutil.which("openssl"), "/ucrt64/bin/openssl", "C:/msys64/ucrt64/bin/openssl.exe"):
        if cand and os.path.exists(cand):
            return cand
    return None


class FakeConn:
    def __init__(self, lines):
        self.rfile = io.BytesIO(b"".join(l.encode() + b"\r\n" for l in lines))
        self.out = io.BytesIO()

    def makefile(self, *_a, **_k):
        outer = self

        class F:
            def readline(self):
                return outer.rfile.readline()

            def write(self, b):
                outer.out.write(b)

        return F()

    def close(self):
        pass


def run(lines, refuse=False, opts=None):
    c = FakeConn(lines)
    testsmtp.serve_client(c, "test", "test", refuse=refuse, opts=opts)
    return c.out.getvalue().decode()


def b64(s):
    import base64
    return base64.b64encode(s.encode()).decode()


class SmtpLineTest(unittest.TestCase):
    def test_only_loopback_allowed(self):
        with self.assertRaises(SystemExit):
            testsmtp.check_host("0.0.0.0")
        self.assertEqual(testsmtp.check_host("127.0.0.1"), "127.0.0.1")

    def test_auth_plain_ok(self):
        out = run(["EHLO x", "AUTH PLAIN " + b64("\0test\0test"), "QUIT"])
        self.assertIn("235 ", out)

    def test_auth_login_ok(self):
        out = run(["EHLO x", "AUTH LOGIN", b64("test"), b64("test"), "QUIT"])
        self.assertIn("235 ", out)

    def test_wrong_password_535(self):
        out = run(["EHLO x", "AUTH PLAIN " + b64("\0test\0falsch"), "QUIT"])
        self.assertIn("535 ", out)
        self.assertNotIn("235 ", out)
        self.assertNotIn("falsch", out)

    def test_refuse_gives_535_for_correct_password(self):
        out = run(["EHLO x", "AUTH PLAIN " + b64("\0test\0test"), "QUIT"], refuse=True)
        self.assertIn("535 ", out)
        self.assertNotIn("235 ", out)

    def test_mail_from_rejected_even_after_login(self):
        out = run(["EHLO x", "AUTH PLAIN " + b64("\0test\0test"), "MAIL FROM:<a@example.invalid>", "QUIT"])
        self.assertIn("235 ", out)
        self.assertRegex(out.split("235 ", 1)[1], r"\r\n5\d\d ")

    def test_mail_from_rejected_before_login(self):
        out = run(["EHLO x", "MAIL FROM:<a@example.invalid>", "QUIT"])
        self.assertRegex(out, r"\r\n5\d\d ")


AUTH = "AUTH PLAIN " + b64("\0test\0test")
MAIL = ["EHLO x", AUTH, "MAIL FROM:<a@example.test>", "RCPT TO:<b@example.test>", "DATA",
        "Message-ID: <m1@example.test>", "", "..punkt", ".", "QUIT"]


class AcceptTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def files(self):
        return sorted(os.listdir(self.dir))

    def test_default_takes_nothing(self):
        out = run(MAIL)
        self.assertIn("550 ", out)
        self.assertEqual(self.files(), [])

    def test_accept_stores_mail(self):
        out = run(MAIL, opts=testsmtp.Options(self.dir))
        self.assertIn("250 2.0.0 queued", out)
        (name,) = self.files()
        with open(os.path.join(self.dir, name), "rb") as f:
            self.assertEqual(f.read(), b"Message-ID: <m1@example.test>\r\n\r\n.punkt\r\n")

    def test_cut_before_dot_stores_nothing_and_gives_no_answer(self):
        out = run(MAIL, opts=testsmtp.Options(self.dir, cut="before-dot"))
        self.assertEqual(self.files(), [])
        self.assertNotIn("250 2.0.0", out)

    def test_cut_after_dot_stores_but_gives_no_answer(self):
        out = run(MAIL, opts=testsmtp.Options(self.dir, cut="after-dot"))
        self.assertEqual(len(self.files()), 1)
        self.assertNotIn("250 2.0.0", out)

    def test_cut_every_third(self):
        o = testsmtp.Options(self.dir, cut="after-dot", cut_every=3)
        answered = [("250 2.0.0" in run(MAIL, opts=o)) for _ in range(6)]
        self.assertEqual(answered, [True, True, False, True, True, False])

    def test_refuse_rcpt(self):
        lines = MAIL[:3] + ["RCPT TO:<Bad@example.test>", "RCPT TO:<ok@example.test>", "QUIT"]
        out = run(lines, opts=testsmtp.Options(self.dir, refuse_rcpt="bad@example.test"))
        self.assertIn("550 5.1.1", out)
        self.assertEqual(out.count("250 ok"), 2)  # MAIL und das zweite RCPT

    def test_size_announced_and_enforced(self):
        o = testsmtp.Options(self.dir, size=1000)
        out = run(["EHLO x", AUTH, "MAIL FROM:<a@example.test> SIZE=5000", "QUIT"], opts=o)
        self.assertIn("250-SIZE 1000", out)
        self.assertIn("552 ", out)

    def test_cut_needs_accept(self):
        with self.assertRaises(SystemExit):
            testsmtp.Options(None, cut="after-dot")


@unittest.skipUnless(find_openssl(), "openssl fehlt")
class SmtpSocketTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.mkdtemp()
        cls.cert, cls.key = os.path.join(cls.dir, "c.pem"), os.path.join(cls.dir, "k.pem")
        subprocess.run([find_openssl(), "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", cls.key,
                        "-out", cls.cert, "-days", "1", "-subj", "/CN=localhost",
                        "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1"],
                       check=True, capture_output=True)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.dir, ignore_errors=True)

    def start(self, starttls):
        srv = testsmtp.make_server("127.0.0.1", 0, self.cert, self.key, starttls, "test", "test")
        threading.Thread(target=testsmtp.accept_loop, args=(srv,), daemon=True).start()
        self.addCleanup(srv.close)
        return srv.getsockname()[1]

    def test_login_over_tls(self):
        port = self.start(False)
        ctx = ssl.create_default_context(cafile=self.cert)
        with smtplib.SMTP_SSL("127.0.0.1", port, context=ctx, timeout=10) as s:
            self.assertEqual(s.login("test", "test")[0], 235)
            self.assertEqual(s.mail("a@example.invalid")[0], 550)

    def test_bad_login_over_tls(self):
        port = self.start(False)
        ctx = ssl.create_default_context(cafile=self.cert)
        with smtplib.SMTP_SSL("127.0.0.1", port, context=ctx, timeout=10) as s:
            with self.assertRaises(smtplib.SMTPAuthenticationError) as e:
                s.login("test", "falsch")
            self.assertEqual(e.exception.smtp_code, 535)

    def test_login_over_starttls(self):
        port = self.start(True)
        ctx = ssl.create_default_context(cafile=self.cert)
        with smtplib.SMTP("127.0.0.1", port, timeout=10) as s:
            s.ehlo()
            s.starttls(context=ctx)
            s.ehlo()
            self.assertEqual(s.login("test", "test")[0], 235)

    def test_no_auth_before_starttls(self):
        port = self.start(True)
        with smtplib.SMTP("127.0.0.1", port, timeout=10) as s:
            s.ehlo()
            self.assertNotIn("auth", s.esmtp_features)


if __name__ == "__main__":
    unittest.main()
