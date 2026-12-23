"""Tests für zaehlen.py. Aufruf: python test_zaehlen.py"""

import contextlib
import io
import os
import tempfile
import unittest

import zaehlen


def write(d, name, mid, subject="geheim"):
    head = f"Message-ID: {mid}\r\n" if mid else ""
    with open(os.path.join(d, name), "wb") as f:
        f.write(f"{head}To: a@example.test\r\nSubject: {subject}\r\n\r\nx\r\n".encode())


class CountTest(unittest.TestCase):
    def test_counts_and_duplicates(self):
        with tempfile.TemporaryDirectory() as d:
            write(d, "1.eml", "<a@example.test>")
            write(d, "2.eml", "<b@example.test>")
            write(d, "3.eml", "<a@example.test>")
            write(d, "4.eml", None)
            open(os.path.join(d, "x.part"), "w").close()
            r = zaehlen.count(d)
            self.assertEqual((r["mails"], r["ids"], r["without_id"]), (4, 2, 1))
            self.assertEqual(r["duplicates"], {"<a@example.test>": 2})

    def test_output_has_no_addresses_or_subjects(self):
        with tempfile.TemporaryDirectory() as d:
            write(d, "1.eml", "<a@example.test>")
            write(d, "2.eml", "<a@example.test>")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = zaehlen.main([d])
            self.assertEqual(code, 1)
            self.assertNotIn("geheim", out.getvalue())
            self.assertNotIn("To:", out.getvalue())
            self.assertIn("Mails: 2", out.getvalue())

    def test_clean_run_is_zero(self):
        with tempfile.TemporaryDirectory() as d:
            write(d, "1.eml", "<a@example.test>")
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(zaehlen.main([d]), 0)


if __name__ == "__main__":
    unittest.main()
