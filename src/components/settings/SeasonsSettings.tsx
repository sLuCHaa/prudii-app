import { useTranslation } from "react-i18next";
import { Leaf } from "../icons";
import { Select } from "../ui/Select";
import { SegmentedControl } from "../ui/SegmentedControl";
import { Switch } from "../ui/Switch";
import { SettingsBlock, SettingsGroup, SettingsRow } from "./SettingsGroup";
import { resolveSeason } from "../../lib/seasons/calendar";
import type { Intensity, SeasonMode } from "../../lib/seasons/types";
import type { AppSettings } from "../../types";

export const SEASON_EXTRA_ROWS: { key: keyof AppSettings; titleKey: string; descKey?: string }[] = [
  { key: "seasons_send_plane", titleKey: "settings.seasons.plane", descKey: "settings.seasons.planeDesc" },
  { key: "seasons_empty_scene", titleKey: "settings.seasons.emptyScene", descKey: "settings.seasons.emptySceneDesc" },
  { key: "seasons_occasions", titleKey: "settings.seasons.occasions", descKey: "settings.seasons.occasionsDesc" },
  { key: "seasons_folder_hats", titleKey: "settings.seasons.hats", descKey: "settings.seasons.hatsDesc" },
];

const MODES: SeasonMode[] = ["auto", "spring", "summer", "autumn", "winter"];
const INTENSITIES: Intensity[] = ["subtle", "normal", "lots"];

export function SeasonsSettings({ settings, onChange }: {
  settings: AppSettings;
  onChange: (key: keyof AppSettings, value: unknown) => void;
}) {
  const { t } = useTranslation();
  const off = !settings.seasons_enabled;
  const today = t(`settings.seasons.${resolveSeason("auto", new Date())}`);
  const modeOptions = MODES.map((m) => ({
    value: m,
    label: t(m === "auto" ? "settings.seasons.modeAuto" : `settings.seasons.${m}`),
  }));

  return (
    <SettingsGroup title={t("settings.seasons.title")} icon={<Leaf className="w-4 h-4" />}>
      <SettingsRow
        title={t("settings.seasons.enabled")}
        description={t("settings.seasons.enabledDesc")}
        control={<Switch checked={settings.seasons_enabled} onChange={(v) => onChange("seasons_enabled", v)} />}
      />
      <SettingsRow
        as="div"
        disabled={off}
        title={t("settings.seasons.mode")}
        description={settings.seasons_mode === "auto" ? t("settings.seasons.modeAutoToday", { season: today }) : undefined}
        control={
          <div className="w-44 shrink-0">
            <Select
              ariaLabel={t("settings.seasons.mode")}
              value={settings.seasons_mode}
              options={modeOptions}
              onChange={(v) => !off && onChange("seasons_mode", v)}
            />
          </div>
        }
      />
      <SettingsRow
        as="div"
        disabled={off}
        title={t("settings.seasons.intensity")}
        control={
          <SegmentedControl
            aria-label={t("settings.seasons.intensity")}
            value={settings.seasons_intensity}
            onChange={(v) => !off && onChange("seasons_intensity", v)}
            options={INTENSITIES.map((i) => ({ value: i, label: t(`settings.seasons.${i}`) }))}
          />
        }
      />
      <SettingsRow
        disabled={off}
        title={t("settings.seasons.pointer")}
        description={t("settings.seasons.pointerDesc")}
        control={<Switch disabled={off} checked={settings.seasons_pointer} onChange={(v) => onChange("seasons_pointer", v)} />}
      />
      <SettingsRow
        disabled={off}
        title={t("settings.seasons.sidebarObject")}
        description={t("settings.seasons.sidebarObjectDesc")}
        control={<Switch disabled={off} checked={settings.seasons_sidebar_object} onChange={(v) => onChange("seasons_sidebar_object", v)} />}
      />
      {SEASON_EXTRA_ROWS.map((row) => (
        <SettingsRow
          key={row.key}
          disabled={off}
          title={t(row.titleKey)}
          description={row.descKey ? t(row.descKey) : undefined}
          control={<Switch disabled={off} checked={Boolean(settings[row.key])} onChange={(v) => onChange(row.key, v)} />}
        />
      ))}
      <SettingsBlock description={t("settings.seasons.hint")} />
    </SettingsGroup>
  );
}
