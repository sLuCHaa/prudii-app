"""Auswertung des Sync-Protokolls der Testapp.

Aufruf: python auswertung.py sync-log.csv --sent sent.csv --from ISO --to ISO

Gibt je Kontoart eine Markdown-Zeile aus. Zeiten ohne Zeitzone gelten als
Ortszeit des Rechners. Nur Standardbibliothek.
"""

import argparse
import csv
import statistics
import sys
from datetime import datetime
from typing import NamedTuple, Optional

NOT_RUNS = ("event", "manual")
ERROR_WORDS = ("failed", "timeout", "needs-login", "refused")


class Entry(NamedTuple):
    kind: str
    started_at: int
    ended_at: int
    trigger: str
    result: str
    new_mails: Optional[int]


class Summary(NamedTuple):
    median: Optional[float]
    p95: Optional[int]
    max: Optional[int]


def parse_log(text):
    """Reads the app's CSV. Header and damaged lines are skipped; old lines have no newMails, the newest also a cause."""
    entries = []
    for line in text.splitlines():
        fields = line.strip().split(",")
        if len(fields) not in (9, 10, 11):
            continue
        try:
            started, ended = int(fields[2]), int(fields[3])
            new = int(fields[9]) if len(fields) >= 10 and fields[9] else None
        except ValueError:
            continue  # also catches the header line
        entries.append(Entry(fields[0], started, ended, fields[4], fields[8], new))
    return entries


def parse_sent(text):
    """Reads sent.csv (number,sentAt) and returns the send times, oldest first."""
    times = []
    for row in csv.reader(text.splitlines()):
        try:
            times.append(int(row[1]))
        except (ValueError, IndexError):
            continue
    return sorted(times)


def intervals(entries, kind):
    """Gaps in ms between the starts of consecutive ok runs; event and manual rows do not count."""
    starts = sorted(
        e.started_at for e in entries if e.kind == kind and e.result == "ok" and e.trigger not in NOT_RUNS
    )
    return [b - a for a, b in zip(starts, starts[1:])]


def delays(entries, sent, kind):
    """(delays in ms, number of mails never found).

    A run with newMails = n picks up the oldest n open mails sent before its end.
    """
    open_mails = sorted(sent)
    found = []
    runs = sorted(
        (e for e in entries if e.kind == kind and e.result == "ok" and e.trigger != "event" and e.new_mails),
        key=lambda e: e.ended_at,
    )
    for run in runs:
        for _ in range(run.new_mails):
            if not open_mails or open_mails[0] > run.ended_at:
                break
            found.append(run.ended_at - open_mails.pop(0))
    return found, len(open_mails)


def summary(values):
    if not values:
        return Summary(None, None, None)
    ordered = sorted(values)
    rank = (95 * len(ordered) + 99) // 100  # ceil(0.95 * n)
    return Summary(statistics.median(ordered), ordered[rank - 1], ordered[-1])


def _minutes(value):
    return "-" if value is None else f"{value / 60_000:.1f}"


def _cell(s):
    return f"{_minutes(s.median)} / {_minutes(s.p95)} / {_minutes(s.max)}"


def report(entries, sent):
    lines = [
        "| Kontoart | Abstand min (Median / 95 % / Max) | Verzögerung min (Median / 95 % / Max) "
        "| fehlende Mails | idle-lost | bell-off | Fehler |",
        "|---|---|---|---|---|---|---|",
    ]
    for kind in sorted({e.kind for e in entries}):
        mine = [e for e in entries if e.kind == kind]
        late, missing = delays(entries, sent, kind)
        lines.append(
            f"| {kind} | {_cell(summary(intervals(entries, kind)))} | {_cell(summary(late))} | {missing} "
            f"| {sum(e.result == 'idle-lost' for e in mine)} | {sum(e.result == 'bell-off' for e in mine)} "
            f"| {sum(e.result in ERROR_WORDS for e in mine)} |"
        )
    return "\n".join(lines)


def _iso_ms(value):
    return int(datetime.fromisoformat(value).astimezone().timestamp() * 1000)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Wertet das Sync-Protokoll aus.")
    parser.add_argument("log", help="sync-log.csv aus der App")
    parser.add_argument("--sent", required=True, help="sent.csv von testmails.py")
    parser.add_argument("--from", dest="start", required=True, help="Beginn, ISO 8601")
    parser.add_argument("--to", dest="end", required=True, help="Ende, ISO 8601")
    args = parser.parse_args(argv)
    lo, hi = _iso_ms(args.start), _iso_ms(args.end)
    with open(args.log, encoding="utf-8") as f:
        entries = [e for e in parse_log(f.read()) if lo <= e.started_at <= hi]
    with open(args.sent, encoding="utf-8") as f:
        sent = [t for t in parse_sent(f.read()) if lo <= t <= hi]
    print(report(entries, sent))
    return 0


if __name__ == "__main__":
    sys.exit(main())
