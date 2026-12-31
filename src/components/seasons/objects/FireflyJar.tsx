import type { MouseEvent } from "react";
import { useTranslation } from "react-i18next";
import { seasonBus } from "../../../lib/seasons/bus";
import { useSeasonState } from "../useSeasonState";

const ART = (
  <svg viewBox="0 0 64 70" width={64} height={70} aria-hidden="true">
    <rect x="20" y="12" width="24" height="6" rx="2" fill="#8A6B4A" />
    <path d="M18 20h28v40a6 6 0 0 1-6 6H24a6 6 0 0 1-6-6z" fill="rgba(170,200,230,.22)" stroke="rgba(150,180,210,.8)" strokeWidth="1.5" />
    <g fill="#E8F07A">
      <circle cx="27" cy="40" r="1.6" />
      <circle cx="37" cy="48" r="1.6" />
      <circle cx="33" cy="33" r="1.4" />
      <circle cx="26" cy="55" r="1.4" />
    </g>
    <path d="M22 26v28" stroke="rgba(255,255,255,.6)" strokeWidth="2" strokeLinecap="round" />
  </svg>
);

export function FireflyJar() {
  const { t } = useTranslation();
  const { reducedMotion, dark } = useSeasonState();

  const onClick = (e: MouseEvent<HTMLButtonElement>) => {
    if (reducedMotion) return;
    const el = e.currentTarget;
    const r = el.getBoundingClientRect();
    const from = { x: r.left, y: r.top, w: r.width, h: r.height };
    seasonBus.emit("burst", dark ? { kind: "firefly", n: 8, from } : { kind: "bubble", n: 6, from });
    el.classList.remove("seasons-wob");
    void el.offsetWidth;
    el.classList.add("seasons-wob");
  };

  return (
    <button
      type="button"
      aria-label={dark ? t("seasons.jarFireflies") : t("seasons.jarBubbles")}
      onClick={onClick}
      className="absolute left-1/2 top-1 -ml-8 block cursor-pointer border-0 bg-transparent p-0 outline-none focus-visible:ring-2 focus-visible:ring-accent"
      style={{ width: 64, height: 70, transformOrigin: "50% 90%" }}
    >
      {ART}
    </button>
  );
}
