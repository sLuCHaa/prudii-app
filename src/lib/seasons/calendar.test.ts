import { describe, expect, it } from "vitest";
import { autoOccasion, autoSeason, easterSunday, fireworksWindow, resolveSeason } from "./calendar";

describe("calendar", () => {
  it("computes easter sunday", () => {
    expect(easterSunday(2026)).toEqual(new Date(2026, 3, 5));
    expect(easterSunday(2027)).toEqual(new Date(2027, 2, 28));
    expect(easterSunday(2030)).toEqual(new Date(2030, 3, 21));
  });

  it("picks the season by month", () => {
    expect(autoSeason(new Date(2026, 11, 31))).toBe("winter");
    expect(autoSeason(new Date(2027, 1, 28))).toBe("winter");
    expect(autoSeason(new Date(2027, 2, 1))).toBe("spring");
    expect(autoSeason(new Date(2027, 5, 1))).toBe("summer");
    expect(autoSeason(new Date(2027, 8, 1))).toBe("autumn");
  });

  it("detects occasions at their date borders", () => {
    expect(autoOccasion(new Date(2026, 11, 31, 23, 59))).toBe("newyear");
    expect(autoOccasion(new Date(2027, 0, 1))).toBe("newyear");
    expect(autoOccasion(new Date(2027, 0, 2))).toBe("none");
    expect(autoOccasion(new Date(2026, 9, 23))).toBe("none");
    expect(autoOccasion(new Date(2026, 9, 24))).toBe("halloween");
    expect(autoOccasion(new Date(2026, 9, 31))).toBe("halloween");
    expect(autoOccasion(new Date(2026, 3, 3))).toBe("easter");
    expect(autoOccasion(new Date(2026, 3, 6))).toBe("easter");
    expect(autoOccasion(new Date(2026, 3, 7))).toBe("none");
  });

  it("resolves a fixed mode and auto", () => {
    expect(resolveSeason("summer", new Date(2026, 11, 31))).toBe("summer");
    expect(resolveSeason("auto", new Date(2026, 11, 31))).toBe("winter");
  });
});

describe("fireworksWindow", () => {
  it("runs from 31 Dec 18:00 to 1 Jan 12:00", () => {
    expect(fireworksWindow(new Date(2026, 11, 31, 17, 59))).toBe(false);
    expect(fireworksWindow(new Date(2026, 11, 31, 18, 0))).toBe(true);
    expect(fireworksWindow(new Date(2027, 0, 1, 11, 59))).toBe(true);
    expect(fireworksWindow(new Date(2027, 0, 1, 12, 0))).toBe(false);
    expect(fireworksWindow(new Date(2026, 5, 15, 20, 0))).toBe(false);
  });
});
