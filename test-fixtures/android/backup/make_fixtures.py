"""Writes the Android backup fixtures in the desktop format (backup.rs, crypto.rs).

cargo was not available when these were made, so the format is built here from
the documented layout and an independent AES-GCM implementation (`cryptography`).
Run: python make_fixtures.py   (needs `pip install cryptography`)
"""
import base64, hashlib, json, os, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
PASS = "test-passwort-123"
ITER = 1000


def account(i, email, provider, auth, incoming="imap", **kw):
    a = {
        "id": i, "email": email, "display_name": email.split("@")[0].title(), "provider": provider,
        "color": "#336699", "imap_host": "imap.example.test", "imap_port": 993,
        "smtp_host": "smtp.example.test", "smtp_port": 465, "smtp_security": "ssl",
        "auth_type": auth, "signature_id": None, "sync_interval_minutes": 15,
        "signature_on_compose": True, "signature_on_reply": False, "load_external_images": False,
        "created_at": "2026-01-01T00:00:00Z", "updated_at": "2026-01-02T00:00:00Z",
        "incoming_protocol": incoming, "incoming_security": "ssl",
        "pop3_delete_mode": "never", "pop3_delete_after_days": 0, "pop3_delete_with_local": False,
    }
    a.update(kw)
    return a


accounts = [
    account("acc-imap", "anna@studio-halde.example", "custom", "password"),
    account("acc-pop3", "pop@studio-halde.example", "custom", "password", incoming="pop3",
            incoming_security="ssl", imap_port=995, pop3_delete_mode="after_days", pop3_delete_after_days=14,
            pop3_delete_with_local=True),
    account("acc-google", "g@gmail.example", "google", "oauth"),
    account("acc-ms", "m@outlook.example", "microsoft", "oauth"),
]
signatures = [{"id": "sig-1", "name": "Studio", "html": "<div>Anna Weber</div>", "text": "Anna Weber"}]
uidls = [
    {"account_id": "acc-pop3", "uidl": "u1", "mail_id": "mail-1", "fetched_at": "2026-01-03T00:00:00Z",
     "state": "stored", "local_deleted_at": None, "server": "imap.example.test"},
    {"account_id": "acc-pop3", "uidl": "u2", "mail_id": "mail-2", "fetched_at": "2026-01-03T00:00:00Z",
     "state": "stored", "local_deleted_at": None, "server": "imap.example.test"},
]
manifest = {"version": 1, "schema_version": 52, "created_at": "2026-12-01T10:00:00Z",
            "includes": {"app_settings": True, "accounts": True, "folders": True, "mails": True,
                         "attachments": False, "tasks": True, "calendar": False, "credentials": False},
            "stats": {"account_count": 4}}

with zipfile.ZipFile(os.path.join(HERE, "desktop-min.zip"), "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("manifest.json", json.dumps(manifest))
    z.writestr("accounts.json", json.dumps(accounts))
    z.writestr("signatures.json", json.dumps(signatures))
    z.writestr("pop3_uidls.json", json.dumps(uidls))
    z.writestr("mails.json", "[]")
    z.writestr("tasks.json", "[]")
    z.writestr("mail_sources/mail-1.eml", "Subject: Eins\r\n\r\nHallo\r\n")
    z.writestr("mail_sources/mail-2.eml", "Subject: Zwei\r\n\r\nWelt\r\n")

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

secrets = [
    {"account_id": "acc-imap", "email": "anna@studio-halde.example", "secret": "Geheim-IMAP-äö-1"},
    {"account_id": "acc-pop3", "email": "pop@studio-halde.example", "secret": "Geheim-POP3-2"},
    {"account_id": "acc-imap", "email": "anna@studio-halde.example", "secret": "kalender-link", "kind": "calendar"},
]
salt, nonce = bytes(range(16)), bytes(range(100, 112))
key = hashlib.pbkdf2_hmac("sha256", PASS.encode(), salt, ITER, 32)
salt_b64 = base64.b64encode(salt).decode()
aad = f"1|pbkdf2-sha256|{ITER}|{salt_b64}".encode()
ct = AESGCM(key).encrypt(nonce, json.dumps(secrets).encode(), aad)
env = {"v": 1, "kdf": "pbkdf2-sha256", "iterations": ITER, "salt": salt_b64,
       "nonce": base64.b64encode(nonce).decode(), "ciphertext": base64.b64encode(ct).decode()}
open(os.path.join(HERE, "credentials-sample.enc"), "w").write(json.dumps(env))
open(os.path.join(HERE, "credentials-sample.expected.json"), "w", encoding="utf-8").write(json.dumps({"passphrase": PASS, "secrets": secrets}, indent=1, ensure_ascii=False))

# Same, with a non-ASCII passphrase: the desktop feeds the UTF-8 bytes into PBKDF2.
PASS2 = "pässwört-123"
key2 = hashlib.pbkdf2_hmac("sha256", PASS2.encode("utf-8"), salt, ITER, 32)
ct2 = AESGCM(key2).encrypt(nonce, json.dumps(secrets[:1]).encode(), aad)
env2 = dict(env, ciphertext=base64.b64encode(ct2).decode())
open(os.path.join(HERE, "credentials-umlaut.enc"), "w").write(json.dumps(env2))
