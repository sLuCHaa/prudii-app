import { describe, it, expect } from "vitest";
import { sendErrorMessage } from "./sendError";

const t = ((key: string) => key) as never;

describe("sendErrorMessage", () => {
  it("maps connection failures", () => {
    expect(sendErrorMessage(t, "Failed to connect to SMTP server: mail.example").text).toBe("compose.sendError.connect");
  });
  it("maps oversized messages", () => {
    expect(sendErrorMessage(t, "552 message size exceeds limit").text).toBe("compose.sendError.tooLarge");
  });
  it("maps rejected senders", () => {
    expect(sendErrorMessage(t, "550 sender address rejected").text).toBe("compose.sendError.rejected");
  });
  it("falls back to a generic sentence and keeps the raw text as detail", () => {
    const r = sendErrorMessage(t, "weird failure");
    expect(r.text).toBe("compose.sendError.generic");
    expect(r.detail).toBe("weird failure");
  });
});
