"""Zählt die Mails in einem Ordner (.eml-Dateien, zum Beispiel von testsmtp.py --accept).

Aufruf: python zaehlen.py <ordner>

Ausgabe: Zahl der Mails, Zahl verschiedener Message-IDs, Liste der doppelten Message-IDs mit ihrer
Anzahl. Es erscheinen keine Adressen und keine Betreffs. Exit-Code 1, wenn es doppelte gibt.
"""

import collections
import email
import email.policy
import os
import sys


def count(folder):
    ids = collections.Counter()
    missing = 0
    mails = 0
    for name in sorted(os.listdir(folder)):
        if not name.endswith(".eml"):
            continue
        mails += 1
        with open(os.path.join(folder, name), "rb") as f:
            msg = email.message_from_binary_file(f, policy=email.policy.compat32)
        mid = (msg.get("Message-ID") or "").strip()
        if mid:
            ids[mid] += 1
        else:
            missing += 1
    dupes = {k: v for k, v in sorted(ids.items()) if v > 1}
    return {"mails": mails, "ids": len(ids), "without_id": missing, "duplicates": dupes}


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    if len(argv) != 1 or not os.path.isdir(argv[0]):
        print("Aufruf: python zaehlen.py <ordner>", file=sys.stderr)
        return 2
    r = count(argv[0])
    print(f"Mails: {r['mails']}")
    print(f"Message-IDs: {r['ids']}")
    if r["without_id"]:
        print(f"Ohne Message-ID: {r['without_id']}")
    print(f"Doppelte: {len(r['duplicates'])}")
    for k, v in r["duplicates"].items():
        print(f"  {k} x{v}")
    return 1 if r["duplicates"] else 0


if __name__ == "__main__":
    sys.exit(main())
