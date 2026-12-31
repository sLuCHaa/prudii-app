import type { MouseEvent } from "react";
import { useTranslation } from "react-i18next";
import { seasonBus } from "../../../lib/seasons/bus";
import { useSeasonState } from "../useSeasonState";

const ART = (
  <svg viewBox="0 0 64 70" width={64} height={70} aria-hidden="true">
    <path d="M32 52V30M32 40c-6-2-9-6-10-11M32 35c5-1 9-5 10-9" stroke="#5B7B3A" strokeWidth="2" fill="none" strokeLinecap="round" />
    <g fill="#F4AFC4">
      <circle cx="22" cy="28" r="4" />
      <circle cx="42" cy="25" r="4" />
      <circle cx="32" cy="27" r="4.5" />
      <circle cx="27" cy="20" r="3.5" />
      <circle cx="37" cy="18" r="3.5" />
    </g>
    <g fill="#FFE1EA">
      <circle cx="32" cy="27" r="1.6" />
      <circle cx="22" cy="28" r="1.4" />
      <circle cx="42" cy="25" r="1.4" />
    </g>
    <path d="M20 50h24l-3 16H23z" fill="#C8693F" />
    <rect x="18" y="47" width="28" height="5" rx="2" fill="#B4522E" />
  </svg>
);

export function BlossomPot() {
  const { t } = useTranslation();
  const { reducedMotion } = useSeasonState();

  const onClick = (e: MouseEvent<HTMLButtonElement>) => {
    if (reducedMotion) return;
    const el = e.currentTarget;
    const r = el.getBoundingClientRect();
    seasonBus.emit("burst", { kind: "petal", n: 18, from: { x: r.left, y: r.top, w: r.width, h: r.height } });
    el.classList.remove("seasons-wob");
    void el.offsetWidth;
    el.classList.add("seasons-wob");
  };

  return (
    <button
      type="button"
      aria-label={t("seasons.pot")}
      onClick={onClick}
      className="absolute left-1/2 top-1 -ml-8 block cursor-pointer border-0 bg-transparent p-0 outline-none focus-visible:ring-2 focus-visible:ring-accent"
      style={{ width: 64, height: 70, transformOrigin: "50% 90%" }}
    >
      {ART}
    </button>
  );
}
