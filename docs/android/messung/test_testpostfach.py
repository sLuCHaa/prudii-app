import unittest
from datetime import datetime, timezone

import testpostfach as t


class TestPostfach(unittest.TestCase):
    def test_refuses_foreign_host(self):
        with self.assertRaises(SystemExit):
            t.check_host("imap.example.com")
        self.assertEqual(t.check_host("localhost"), "localhost")

    def test_main_refuses_foreign_host_before_connecting(self):
        with self.assertRaises(SystemExit):
            t.main(["--host", "mail.example.com", "--user", "u", "--password", "p"])

    def test_dates_spread_over_days(self):
        now = datetime(2026, 12, 22, tzinfo=timezone.utc)
        d = t.dates(10, 90, now=now)
        self.assertEqual(len(d), 10)
        self.assertEqual(d[0], now)
        self.assertLess((now - d[-1]).days, 90)
        self.assertEqual(sorted(d, reverse=True), d)

    def test_message_has_umlauts_html_attachment(self):
        m = t.build_message(21, datetime(2026, 12, 1, tzinfo=timezone.utc), html=True, attachment=True)
        raw = m.as_bytes().decode("utf-8", "replace")
        self.assertIn("multipart", m.get_content_type())
        self.assertIn("text/html", raw)
        self.assertIn("anhang-21.pdf", raw)
        self.assertIn("testpostfach-21@example.invalid", m["Message-ID"])


if __name__ == "__main__":
    unittest.main()
