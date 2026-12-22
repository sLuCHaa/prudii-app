import { describe, expect, it } from "vitest";
import { VISIBLE_ACTIONS, moreActions } from "./readerActions";
import de from "../../locales/de.json";
import en from "../../locales/en.json";
import es from "../../locales/es.json";
import fr from "../../locales/fr.json";
import pt from "../../locales/pt.json";
import ru from "../../locales/ru.json";
import zh from "../../locales/zh.json";

const ALL = ["reply", "replyAll", "forward", "tasks", "print", "archive", "delete", "aiSummary", "aiReply", "unsubscribe"];

describe("reader actions", () => {
  it("keeps the visible order", () => {
    expect(VISIBLE_ACTIONS).toEqual(["reply", "replyAll", "forward", "archive", "delete"]);
  });

  it("orders the More menu", () => {
    expect(moreActions({ aiEnabled: true, offer: "block" })).toEqual(["tasks", "print", "aiSummary", "aiReply", "unsubscribe"]);
  });

  it("covers every action when all options are on", () => {
    const all = [...VISIBLE_ACTIONS, ...moreActions({ aiEnabled: true, offer: "unsubscribe" })];
    expect([...all].sort()).toEqual([...ALL].sort());
  });

  it("drops only the AI entries without AI", () => {
    const ids = moreActions({ aiEnabled: false, offer: "unsubscribe" });
    expect(ids).toEqual(["tasks", "print", "unsubscribe"]);
  });

  it("drops only unsubscribe without an offer", () => {
    const ids = moreActions({ aiEnabled: true, offer: "none" });
    expect(ids).toEqual(["tasks", "print", "aiSummary", "aiReply"]);
  });
});

describe("reader action texts", () => {
  const locales = { de, en, es, fr, pt, ru, zh };
  for (const [name, json] of Object.entries(locales)) {
    it(`${name} has mailDetail.more and mailDetail.archive`, () => {
      const md = (json as { mailDetail: Record<string, unknown> }).mailDetail;
      expect(typeof md.more).toBe("string");
      expect((md.more as string).length).toBeGreaterThan(0);
      expect(typeof md.archive).toBe("string");
      expect((md.archive as string).length).toBeGreaterThan(0);
    });
  }
});
