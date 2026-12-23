import io
import unittest

import testpop3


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


def run(box, lines):
    c = FakeConn(lines)
    testpop3.serve_client(c, box, "test", "test")
    return c.out.getvalue().decode()


class Pop3ServerTest(unittest.TestCase):
    def test_only_loopback_allowed(self):
        with self.assertRaises(SystemExit):
            testpop3.check_host("0.0.0.0")

    def test_login_stat_uidl_and_delete_on_quit(self):
        box = testpop3.Box(3, 1)
        out = run(box, ["USER test", "PASS test", "STAT", "UIDL", "DELE 1", "QUIT"])
        self.assertIn("+OK 3 ", out)
        self.assertIn("1 a00000001", out)
        self.assertEqual(len(box.visible()), 2)

    def test_no_delete_without_quit(self):
        box = testpop3.Box(3, 1)
        run(box, ["USER test", "PASS test", "DELE 1"])
        self.assertEqual(len(box.visible()), 3)

    def test_bad_password(self):
        out = run(testpop3.Box(1, 1), ["USER test", "PASS nope", "STAT"])
        self.assertIn("-ERR bad login", out)
        self.assertIn("-ERR not authenticated", out)

    def test_retr_fail_and_dot_stuffing(self):
        box = testpop3.Box(2, 1)
        box.fail_retr.add(1)
        out = run(box, ["USER test", "PASS test", "RETR 1", "RETR 2"])
        self.assertIn("-ERR cannot read", out)
        self.assertTrue(out.endswith("\r\n.\r\n"))

    def test_uidl_reset_changes_all(self):
        box = testpop3.Box(2, 1)
        box.salt = "b"
        out = run(box, ["USER test", "PASS test", "UIDL"])
        self.assertIn("1 b00000001", out)

    def test_deliver_from_folder_once(self):
        import os, tempfile
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "a.eml"), "wb") as f:
                f.write(b"Message-ID: <x@example.test>\nSubject: s\n\n.punkt\n")
            box = testpop3.Box(0, 1)
            box.folder = d
            out = run(box, ["USER test", "PASS test", "STAT", "RETR 1"])
            self.assertIn("+OK 1 ", out)
            self.assertIn("Message-ID: <x@example.test>\r\n", out)
            self.assertIn("\r\n..punkt\r\n", out)
            out = run(box, ["USER test", "PASS test", "STAT"])
            self.assertIn("+OK 1 ", out)  # nicht noch einmal

    def test_without_folder_nothing_added(self):
        box = testpop3.Box(0, 1)
        self.assertEqual(box.scan(None), 0)


if __name__ == "__main__":
    unittest.main()
