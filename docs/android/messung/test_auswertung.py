import unittest

from auswertung import Entry, delays, intervals, parse_log, summary

MIN = 60_000


def run(kind, start_min, result="ok", trigger="alarm", new=None, end_min=None):
    end = start_min if end_min is None else end_min
    return Entry(kind, start_min * MIN, end * MIN, trigger, result, new)


class IntervalsTest(unittest.TestCase):
    def test_gap_between_ok_runs(self):
        entries = [run("IMAP", 0), run("IMAP", 5), run("IMAP", 11)]
        self.assertEqual(intervals(entries, "IMAP"), [5 * MIN, 6 * MIN])

    def test_hour_without_ok_is_one_hour_gap(self):
        entries = [run("IMAP", 0), run("IMAP", 20, "failed"), run("IMAP", 40, "timeout"), run("IMAP", 60)]
        self.assertEqual(intervals(entries, "IMAP"), [60 * MIN])

    def test_event_and_manual_do_not_count(self):
        entries = [run("IMAP", 0), run("IMAP", 3, trigger="event"), run("IMAP", 4, trigger="manual"), run("IMAP", 10)]
        self.assertEqual(intervals(entries, "IMAP"), [10 * MIN])

    def test_other_kind_ignored(self):
        entries = [run("IMAP", 0), run("GMAIL", 2), run("IMAP", 5)]
        self.assertEqual(intervals(entries, "IMAP"), [5 * MIN])

    def test_unsorted_input(self):
        entries = [run("IMAP", 10), run("IMAP", 0)]
        self.assertEqual(intervals(entries, "IMAP"), [10 * MIN])

    def test_too_few_runs(self):
        self.assertEqual(intervals([run("IMAP", 0)], "IMAP"), [])


class DelaysTest(unittest.TestCase):
    def test_oldest_open_mails_first(self):
        sent = [0, 20 * MIN]
        entries = [run("IMAP", 25, new=2)]
        self.assertEqual(delays(entries, sent, "IMAP"), ([25 * MIN, 5 * MIN], 0))

    def test_mail_sent_after_run_end_is_not_found(self):
        sent = [0, 30 * MIN]
        entries = [run("IMAP", 25, new=2), run("IMAP", 40, new=1)]
        self.assertEqual(delays(entries, sent, "IMAP"), ([25 * MIN, 10 * MIN], 0))

    def test_never_found_mail_is_missing(self):
        sent = [0, 20 * MIN, 40 * MIN]
        entries = [run("IMAP", 25, new=1)]
        self.assertEqual(delays(entries, sent, "IMAP"), ([25 * MIN], 2))

    def test_runs_without_ok_or_count_find_nothing(self):
        sent = [0]
        entries = [run("IMAP", 5, "failed", new=1), run("IMAP", 6), run("IMAP", 7, trigger="event", new=1)]
        self.assertEqual(delays(entries, sent, "IMAP"), ([], 1))

    def test_other_kind_ignored(self):
        sent = [0]
        entries = [run("GMAIL", 5, new=1)]
        self.assertEqual(delays(entries, sent, "IMAP"), ([], 1))

    def test_delay_measured_to_end_of_run(self):
        sent = [0]
        entries = [run("IMAP", 5, new=1, end_min=6)]
        self.assertEqual(delays(entries, sent, "IMAP"), ([6 * MIN], 0))


class SummaryTest(unittest.TestCase):
    def test_one_to_twenty(self):
        s = summary(list(range(1, 21)))
        self.assertEqual((s.median, s.p95, s.max), (10.5, 19, 20))

    def test_odd_count(self):
        self.assertEqual(summary([3, 1, 2]).median, 2)

    def test_single(self):
        s = summary([7])
        self.assertEqual((s.median, s.p95, s.max), (7, 7, 7))

    def test_empty(self):
        s = summary([])
        self.assertEqual((s.median, s.p95, s.max), (None, None, None))


class ParseTest(unittest.TestCase):
    def test_parse_log_with_header_and_old_lines(self):
        text = (
            "kind,plannedAt,startedAt,endedAt,trigger,doze,bucket,network,result,newMails,cause\n"
            "IMAP,,1000,2000,alarm,false,10,wifi,ok,2\n"
            "GRAPH,,1000,2000,alarm,false,10,wifi,failed,,inbox-graph-gone\n"
            "GMAIL,,1000,2000,alarm,false,10,wifi,ok\n"
            "damaged\n"
        )
        self.assertEqual(
            parse_log(text),
            [Entry("IMAP", 1000, 2000, "alarm", "ok", 2), Entry("GRAPH", 1000, 2000, "alarm", "failed", None), Entry("GMAIL", 1000, 2000, "alarm", "ok", None)],
        )


if __name__ == "__main__":
    unittest.main()
