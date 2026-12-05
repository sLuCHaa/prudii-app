(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { describe, it, expect, beforeEach, afterEach, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import i18n from "../../lib/i18n";
import de from "../../locales/de.json";
import en from "../../locales/en.json";
import es from "../../locales/es.json";
import fr from "../../locales/fr.json";
import pt from "../../locales/pt.json";
import ru from "../../locales/ru.json";
import zh from "../../locales/zh.json";
import type { Mail, ScamInfo, ScamReason } from "../../types";
import { ScamBanner } from "./ScamBanner";
import { ScamBadge } from "./ScamBadge";

const getScamInfo = vi.fn();
const allowScamSender = vi.fn();
const listFolders = vi.fn();
const moveMail = vi.fn();

vi.mock("../../lib/tauri", () => ({
  getScamInfo: (id: string) => getScamInfo(id),
  allowScamSender: (id: string) => allowScamSender(id),
  assessPendingScamMails: () => Promise.resolve(0),
  listFolders: (id: string) => listFolders(id),
  moveMail: (id: string, folderId: string) => moveMail(id, folderId),
}));

const locales = { de, en, es, fr, pt, ru, zh };

const allReasons: ScamReason[] = [
  { code: "name_has_other_address", params: { address: "anna.weber@studio-halde.example", domain: "mailer.example" } },
  { code: "auth_fail", params: { failed: "SPF", domain: "studio-halde.example" } },
  { code: "lookalike_domain", params: { domain: "stud1o-halde.example", similar_to: "studio-halde.example" } },
  { code: "link_mismatch", params: { shown: "studio-halde.example", real: "tracker.example" } },
  { code: "name_brand_mismatch", params: { brand: "Studio Halde", domain: "mailer.example" } },
  { code: "reply_to_differs", params: { domain: "studio-halde.example" } },
  { code: "new_address_on_known_domain", params: { domain: "studio-halde.example" } },
  { code: "punycode_domain", params: { domain: "xn--studio-halde-9dg.example" } },
];

function mail(scamLevel: string | null): Mail {
  return {
    id: "m1",
    account_id: "a1",
    folder_id: "f1",
    message_id: "<m1@studio-halde.example>",
    uid: 1,
    subject: "Rechnung",
    from: { name: "Anna Weber", email: "anna.weber@studio-halde.example" },
    to: [],
    cc: [],
    bcc: [],
    date: "2026-11-01T10:00:00Z",
    snippet: "",
    body_text: "",
    body_html: "",
    is_read: false,
    is_starred: false,
    is_flagged: false,
    is_replied: false,
    is_forwarded: false,
    has_attachments: false,
    thread_id: null,
    in_reply_to: null,
    references: "",
    size_bytes: null,
    flags: [],
    list_unsubscribe: null,
    reply_to: [],
    is_pinned: false,
    snoozed_until: null,
    category: null,
    scam_level: scamLevel,
    high_priority: false,
  };
}

function info(partial: Partial<ScamInfo> = {}): ScamInfo {
  return { level: "warning", reasons: allReasons, sender: "anna.weber@studio-halde.example", allowed: false, ...partial };
}

let root: Root;
let host: HTMLDivElement;
let client: QueryClient;

async function render(el: React.ReactElement) {
  await act(async () => {
    root.render(<QueryClientProvider client={client}>{el}</QueryClientProvider>);
  });
  for (let i = 0; i < 5; i++) {
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
  }
}

beforeEach(() => {
  for (const [lng, bundle] of Object.entries(locales)) i18n.addResourceBundle(lng, "translation", bundle, true, true);
  for (const m of [getScamInfo, allowScamSender, listFolders, moveMail]) m.mockReset();
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  host = document.createElement("div");
  document.body.appendChild(host);
  root = createRoot(host);
});

afterEach(async () => {
  act(() => root.unmount());
  host.remove();
  client.clear();
  await i18n.changeLanguage("en");
});

describe.each(Object.keys(locales))("ScamBanner (%s)", (lng) => {
  beforeEach(async () => {
    await i18n.changeLanguage(lng);
  });

  it.each(["caution", "warning"])("renders every reason as translated text for %s", async (level) => {
    getScamInfo.mockResolvedValue(info({ level }));
    await render(<ScamBanner mail={mail(level)} />);
    const alert = host.querySelector('[role="alert"]');
    expect(alert).not.toBeNull();
    const items = host.querySelectorAll("li");
    expect(items).toHaveLength(allReasons.length);
    const text = alert!.textContent ?? "";
    expect(text).not.toMatch(/scam\.(banner|reasons|badge)/);
    expect(text).not.toContain("{{");
    expect(text).toContain(locales[lng as keyof typeof locales].scam.banner[level === "warning" ? "warningTitle" : "cautionTitle"]);
    expect(host.querySelectorAll("button")).toHaveLength(2);
  });
});

describe("ScamBanner content", () => {
  it("fills reason parameters into the text", async () => {
    await i18n.changeLanguage("de");
    getScamInfo.mockResolvedValue(info());
    await render(<ScamBanner mail={mail("warning")} />);
    const text = host.textContent ?? "";
    expect(text).toContain("anna.weber@studio-halde.example");
    expect(text).toContain("tracker.example");
    expect(text).toContain("xn--studio-halde-9dg.example");
  });

  it("shows nothing for scam_level null and does not query", async () => {
    getScamInfo.mockResolvedValue(info());
    await render(<ScamBanner mail={mail(null)} />);
    expect(host.innerHTML).toBe("");
    expect(getScamInfo).not.toHaveBeenCalled();
  });

  it("shows nothing for an unknown level", async () => {
    getScamInfo.mockResolvedValue(info());
    await render(<ScamBanner mail={mail("none")} />);
    expect(host.innerHTML).toBe("");
  });

  it("shows nothing when get_scam_info has no reasons", async () => {
    getScamInfo.mockResolvedValue(info({ reasons: [] }));
    await render(<ScamBanner mail={mail("warning")} />);
    expect(getScamInfo).toHaveBeenCalledWith("m1");
    expect(host.innerHTML).toBe("");
  });

  it("shows nothing when get_scam_info returns null", async () => {
    getScamInfo.mockResolvedValue(null);
    await render(<ScamBanner mail={mail("warning")} />);
    expect(host.innerHTML).toBe("");
  });

  it("hides the allow button for an allowed sender but keeps the banner", async () => {
    await i18n.changeLanguage("en");
    getScamInfo.mockResolvedValue(info({ allowed: true }));
    await render(<ScamBanner mail={mail("warning")} />);
    const labels = Array.from(host.querySelectorAll("button")).map((b) => b.textContent);
    expect(labels).toEqual([en.scam.banner.moveToSpam]);
  });

  it("calls allow_scam_sender when the allow button is clicked", async () => {
    await i18n.changeLanguage("de");
    getScamInfo.mockResolvedValue(info());
    allowScamSender.mockResolvedValue(undefined);
    await render(<ScamBanner mail={mail("warning")} />);
    const button = Array.from(host.querySelectorAll("button")).find((b) => b.textContent === de.scam.banner.allow);
    expect(button).toBeDefined();
    await act(async () => {
      button!.click();
    });
    expect(allowScamSender).toHaveBeenCalledWith("m1");
  });

  it("moves the mail to the spam folder", async () => {
    await i18n.changeLanguage("en");
    getScamInfo.mockResolvedValue(info());
    listFolders.mockResolvedValue([
      { id: "f1", folder_type: "inbox" },
      { id: "f9", folder_type: "spam" },
    ]);
    moveMail.mockResolvedValue(undefined);
    await render(<ScamBanner mail={mail("warning")} />);
    const button = Array.from(host.querySelectorAll("button")).find((b) => b.textContent === en.scam.banner.moveToSpam);
    await act(async () => {
      button!.click();
    });
    expect(moveMail).toHaveBeenCalledWith("m1", "f9");
  });
});

describe.each(Object.keys(locales))("ScamBadge (%s)", (lng) => {
  beforeEach(async () => {
    await i18n.changeLanguage(lng);
  });

  it("renders a translated title for warning", async () => {
    await render(<ScamBadge mail={mail("warning")} />);
    const badge = host.querySelector("span[title]");
    expect(badge).not.toBeNull();
    expect(badge!.getAttribute("title")).toBe(locales[lng as keyof typeof locales].scam.badge);
    expect(badge!.querySelector("svg")).not.toBeNull();
  });
});

describe("ScamBadge visibility", () => {
  it.each([null, "caution", "none"])("shows nothing for %s", async (level) => {
    await render(<ScamBadge mail={mail(level)} />);
    expect(host.innerHTML).toBe("");
  });
});
