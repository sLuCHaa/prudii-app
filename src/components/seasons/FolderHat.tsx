import type { ReactNode } from "react";
import { Inbox } from "../icons";
import type { OccasionId, SeasonId } from "../../lib/seasons/types";
import { useSeasonState } from "./useSeasonState";

const HATS: Partial<Record<SeasonId | OccasionId, ReactNode>> = {
  winter: <><path d="M5 13c1-6 4-10 9-10 2 0 4 2 5 4l-3 1c-1-1-2-2-3-2" fill="#C2492F"/><path d="M4 12h15v3H4z" fill="#F4F4F5" stroke="#ccc" stroke-width=".5"/><circle cx="18" cy="8" r="2.3" fill="#F4F4F5" stroke="#ccc" stroke-width=".5"/></>,
  summer: <><g transform="translate(0,9)"><rect x="5" y="0" width="6" height="4" rx="2" fill="#18181B"/><rect x="13" y="0" width="6" height="4" rx="2" fill="#18181B"/><path d="M11 1.5h2" stroke="#18181B" stroke-width="1"/></g></>,
  autumn: <><path d="M14 13c-4 0-6-3-5-7 3 0 6 2 5 7z" fill="#D9772B"/><path d="M14 13l-3-5" stroke="#7a3d12" stroke-width=".7"/></>,
  spring: <><g transform="translate(17,7)" fill="#F4AFC4"><circle cx="0" cy="-2.6" r="2"/><circle cx="2.5" cy="-.8" r="2"/><circle cx="1.6" cy="2" r="2"/><circle cx="-1.6" cy="2" r="2"/><circle cx="-2.5" cy="-.8" r="2"/><circle r="1.3" fill="#F7D774"/></g></>,
  halloween: <><path d="M3 14h18" stroke="#3a2a4a" stroke-width="2.4" stroke-linecap="round"/><path d="M7 13l5-12 2 6 2 6z" fill="#3a2a4a"/><path d="M8 11h8" stroke="#E8893A" stroke-width="1.4"/></>,
  newyear: <><path d="M7 15l5-14 5 14z" fill="#8E6FD8"/><path d="M8.5 11l7-1M10 7l4-.6" stroke="#F7D774" stroke-width="1.2"/><circle cx="12" cy="1.5" r="1.8" fill="#F7D774"/></>,
};

export function FolderHat({ season, occasion }: { season: SeasonId; occasion: OccasionId }) {
  const hat = HATS[occasion] ?? HATS[season];
  return (
    <svg
      viewBox="0 0 24 16"
      aria-hidden="true"
      data-hat={HATS[occasion] ? occasion : season}
      className="absolute pointer-events-none"
      style={{ width: 24, height: 16, left: -4, top: -10 }}
    >
      {hat}
    </svg>
  );
}

export function InboxIcon() {
  const { enabled, season, occasion, settings } = useSeasonState();
  return (
    <span className="relative inline-flex">
      <Inbox className="w-4 h-4" />
      {enabled && settings.seasons_folder_hats && <FolderHat season={season} occasion={occasion} />}
    </span>
  );
}
