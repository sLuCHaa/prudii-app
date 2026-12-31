import { useEffect, useRef } from "react";
import { Inbox, Sprout, Flame, Search } from "../icons";
import gsap from "gsap";
import { useTranslation } from "react-i18next";
import { motion } from "motion/react";
import { useQuery } from "@tanstack/react-query";
import { NumberTween } from "../motion/NumberTween";
import { SPRING_BOUNCY, ENTRANCE, prefersReducedMotion } from "../motion/tokens";
import { getArchivedToday, getInboxZeroStreak } from "../../lib/achievements";
import { DaylightSky, useAtmosphereLine } from "../motion/DaylightSky";
import { countSearchableMails } from "../../lib/tauri";
import { EmptyScene } from "../seasons/EmptyScene";
import { useSeasonState } from "../seasons/useSeasonState";

interface EmptyStateProps {
  icon?: React.ReactNode;
  title: string;
  description?: string;
  action?: React.ReactNode;
  className?: string;
  /** Time-of-day sky behind the text, like the inbox-zero state. */
  atmosphere?: boolean;
}

export function EmptyState({ icon, title, description, action, className = "", atmosphere = false }: EmptyStateProps) {
  const iconRef = useRef<HTMLDivElement>(null);
  const titleRef = useRef<HTMLHeadingElement>(null);
  const descRef = useRef<HTMLParagraphElement>(null);

  useEffect(() => {
    const els = [iconRef.current, titleRef.current, descRef.current].filter(Boolean) as HTMLElement[];

    if (prefersReducedMotion()) {
      els.forEach((el) => gsap.set(el, { opacity: 1 }));
      return;
    }
    gsap.fromTo(els,
      { opacity: 0, y: ENTRANCE.y },
      { opacity: 1, y: 0, duration: ENTRANCE.duration, stagger: ENTRANCE.stagger, ease: ENTRANCE.ease }
    );

    return () => {
      els.forEach((el) => gsap.killTweensOf(el));
    };
  }, []);

  const content = (
    <div className={`flex flex-col items-center justify-center h-full text-center px-6 py-12 max-w-sm mx-auto ${className}`}>
      <div ref={iconRef} className="mb-4 w-12 h-12 rounded-full bg-bg-secondary/70 backdrop-blur-sm flex items-center justify-center text-text-tertiary" style={{ opacity: 0 }}>
        {icon || <Inbox className="w-6 h-6" />}
      </div>
      <h3 ref={titleRef} className="font-heading text-lg font-semibold text-text mb-1" style={{ opacity: 0 }}>{title}</h3>
      {description && (
        <p ref={descRef} className="text-sm text-text-secondary leading-relaxed mb-4" style={{ opacity: 0 }}>{description}</p>
      )}
      {action && <div className="mt-2">{action}</div>}
    </div>
  );

  if (!atmosphere) return content;
  return (
    <div className="relative flex-1 min-h-[320px] overflow-hidden">
      <DaylightSky />
      <div className="relative z-10 h-full">{content}</div>
    </div>
  );
}

export function InboxZeroState() {
  const { t } = useTranslation();
  const archived = getArchivedToday();
  const streak = getInboxZeroStreak();
  const line = useAtmosphereLine("inboxZero");
  const st = useSeasonState();
  const scene = st.enabled && st.settings.seasons_empty_scene;

  return (
    <div className="relative flex-1 min-h-[320px] overflow-hidden">
      <DaylightSky />
      <div className="relative z-10 flex flex-col items-center justify-center text-center h-full py-16 px-6">
        {scene ? (
          <EmptyScene season={st.season} occasion={st.occasion} />
        ) : (
          <>
            <motion.div
              initial={{ scale: 0.6, opacity: 0 }}
              animate={{ scale: 1, opacity: 1 }}
              transition={SPRING_BOUNCY}
              className="mb-4 w-16 h-16 rounded-full bg-success/10 text-success flex items-center justify-center"
            >
              <Sprout className="w-8 h-8" />
            </motion.div>
            <h2 className="text-xl font-heading font-bold">{t("emptyState.inboxZeroTitle")}</h2>
            <p className="text-sm text-text-secondary mt-2">{line ?? t("emptyState.inboxZeroDesc")}</p>
          </>
        )}
        {archived > 0 && (
          <div className="mt-6 inline-flex items-center gap-2 px-4 py-2 rounded-full bg-success/10 text-success">
            <span className="text-lg font-bold">
              <NumberTween from={0} to={archived} duration={500} />
            </span>
            <span className="text-xs">{t("emptyState.archivedToday")}</span>
          </div>
        )}
        {streak > 1 && (
          <div className="mt-3 inline-flex items-center gap-1 text-xs text-warning font-semibold">
            <Flame className="w-3.5 h-3.5" /> {t("emptyState.streak", { days: streak })}
          </div>
        )}
      </div>
    </div>
  );
}

export function NoSearchResultsState({ query }: { query: string }) {
  const { t, i18n } = useTranslation();
  const { data: total } = useQuery({
    queryKey: ["searchable-mail-count"],
    queryFn: () => countSearchableMails(),
    staleTime: 60_000,
  });

  // Only show the count line when it reads naturally (>= 2 mails); while
  // loading or on error, fall back to the existing generic description.
  const description =
    total !== undefined && total >= 2
      ? t("emptyState.noResultsSearchedCount", { formatted: total.toLocaleString(i18n.language) })
      : t("emptyState.noResultsDesc");

  return (
    <EmptyState
      icon={<Search className="w-6 h-6" />}
      title={t("emptyState.noResultsTitle", { query })}
      description={description}
    />
  );
}
