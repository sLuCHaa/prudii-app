import { useState, type MouseEvent } from "react";
import { useTranslation } from "react-i18next";
import { seasonBus } from "../../../lib/seasons/bus";
import { useSeasonState } from "../useSeasonState";

let found = false;

export function EasterEgg() {
  const { t } = useTranslation();
  const { reducedMotion } = useSeasonState();
  const [gone, setGone] = useState(found);
  if (gone) return null;

  const onClick = (e: MouseEvent<HTMLButtonElement>) => {
    if (reducedMotion) return;
    const r = e.currentTarget.getBoundingClientRect();
    seasonBus.emit("burst", { kind: "petal", n: 24, from: { x: r.left, y: r.top, w: r.width, h: r.height } });
    found = true;
    setGone(true);
  };

  return (
    <button
      type="button"
      aria-label={t("seasons.egg")}
      onClick={onClick}
      className="absolute right-3 top-2 block cursor-pointer border-0 bg-transparent p-0 outline-none focus-visible:ring-2 focus-visible:ring-accent"
      style={{ width: 40, height: 44 }}
    >
      <svg viewBox="0 0 64 70" width={40} height={44} aria-hidden="true">
        <ellipse cx="32" cy="46" rx="13" ry="17" fill="#F7D774" />
        <path d="M19 44l5-4 5 4 5-4 5 4 5-4" stroke="#8E6FD8" strokeWidth="2.4" fill="none" />
        <circle cx="26" cy="54" r="2" fill="#E8893A" />
        <circle cx="36" cy="55" r="2" fill="#E8893A" />
      </svg>
    </button>
  );
}
