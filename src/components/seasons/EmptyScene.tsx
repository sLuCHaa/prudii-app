import type { ReactNode } from "react";
import { motion } from "motion/react";
import { useTranslation } from "react-i18next";
import { SPRING_BOUNCY, prefersReducedMotion } from "../motion/tokens";
import type { OccasionId, SeasonId } from "../../lib/seasons/types";

const STEP = 0.15;
const FLOWERS = ["#F4AFC4", "#F7D774", "#B79BF0", "#F2A65A", "#EE96B0"];

const WINTER: ReactNode[] = [
  <ellipse key="g" cx="85" cy="122" rx="70" ry="8" fill="#DCE6F2" />,
  <circle key="b" cx="85" cy="98" r="24" fill="#F7FAFD" stroke="#B3C3DA" />,
  <g key="h">
    <circle cx="85" cy="62" r="17" fill="#F7FAFD" stroke="#B3C3DA" />
    <circle cx="79" cy="58" r="1.8" fill="#18181B" />
    <circle cx="91" cy="58" r="1.8" fill="#18181B" />
    <path d="M85 63l12 3-12 1z" fill="#E8893A" />
    <path d="M70 72c8 5 22 5 30 0l2 5c-10 4-24 4-34 0z" fill="#C2492F" />
  </g>,
  <g key="t">
    <rect x="72" y="38" width="26" height="6" rx="2" fill="#2B2B30" />
    <rect x="77" y="22" width="16" height="18" rx="2" fill="#2B2B30" />
  </g>,
  <path key="a" d="M62 92l-20-12M108 92l20-14" stroke="#7A4A2A" strokeWidth="2.5" strokeLinecap="round" />,
];

const SUMMER: ReactNode[] = [
  <ellipse key="g" cx="85" cy="122" rx="78" ry="9" fill="#F1DDAE" />,
  <g key="w">
    <path d="M40 120V84h90v36z" fill="#E9C98A" />
    <path d="M40 84h12v-6h10v6h12v-6h10v6h12v-6h10v6h14" fill="none" stroke="#D9B26E" strokeWidth="3" />
  </g>,
  <g key="k">
    <path d="M60 84V56h50v28z" fill="#E3BF7E" />
    <path d="M60 56v-6h8v6h8v-6h8v6h8v-6h8v6h10v-6" fill="none" stroke="#D4AE68" strokeWidth="3" />
    <path d="M80 84v-12a5 5 0 0 1 10 0v12z" fill="#B98F4F" />
  </g>,
  <g key="f">
    <path d="M85 50V22" stroke="#7A4A2A" strokeWidth="2" />
    <path d="M86 22l16 6-16 6z" fill="#E0764C" />
  </g>,
  <circle key="s" cx="138" cy="30" r="12" fill="#F7D774" />,
];

const FACE = (
  <path
    data-part="face"
    d="M70 90l7-6 4 7zM100 90l-7-6-4 7zM68 104c8 8 26 8 34 0l-6 2-4-3-4 3-4-3-4 3-4-3-4 3z"
    fill="#5C2610"
  />
);

function autumn(halloween: boolean): ReactNode[] {
  return [
    <ellipse key="g" cx="85" cy="122" rx="70" ry="8" fill="#E9D3BC" />,
    <g key="p">
      <ellipse cx="85" cy="96" rx="40" ry="27" fill="#E8893A" />
      <ellipse cx="85" cy="96" rx="22" ry="27" fill="#F09A48" />
      <ellipse cx="85" cy="96" rx="8" ry="27" fill="#E8893A" />
    </g>,
    <g key="s">
      <path d="M85 70c0-8 2-12 6-15" stroke="#5B7B3A" strokeWidth="4" fill="none" strokeLinecap="round" />
      <path d="M91 60c8-6 16-2 18 4-8 2-14 0-18-4z" fill="#6E9645" />
    </g>,
    <g key="f">{halloween && FACE}</g>,
    <path key="l" d="M30 118c-4 0-6-3-5-7 3 0 6 2 5 7zM140 116c-4 0-6-3-5-7 3 0 6 2 5 7z" fill="#C2492F" />,
  ];
}

const SPRING: ReactNode[] = [
  <path key="b" d="M15 122h140v-10c-30-6-110-6-140 0z" fill="#8B6A4A" />,
  ...[30, 58, 86, 114, 142].map((x, i) => {
    const y = 74 + (i % 2) * 10;
    return (
      <g key={x}>
        <path d={`M${x} 112V${y + 4}`} stroke="#5B7B3A" strokeWidth="2.5" />
        <path d={`M${x} 100c-8-2-10-8-10-8 6 0 10 4 10 8z`} fill="#6E9645" />
        <circle cx={x} cy={y} r="9" fill={FLOWERS[i]} />
        <circle cx={x} cy={y} r="3.5" fill="#FFF6D6" />
      </g>
    );
  }),
];

const LABEL: Record<SeasonId, string> = {
  winter: "labelWinter",
  summer: "labelSummer",
  autumn: "labelAutumn",
  spring: "labelSpring",
};

export function EmptyScene({ season, occasion }: { season: SeasonId; occasion: OccasionId }) {
  const { t } = useTranslation();
  const halloween = occasion === "halloween";
  const parts = season === "winter" ? WINTER : season === "summer" ? SUMMER : season === "spring" ? SPRING : autumn(halloween);
  const scene = halloween ? "autumn" : season;
  const still = prefersReducedMotion();

  return (
    <>
      <svg
        viewBox="0 0 170 130"
        data-scene={scene}
        role="img"
        aria-label={t(`seasons.empty.${LABEL[scene]}`)}
        className="w-44 h-auto mb-3"
      >
        {parts.map((part, i) =>
          still ? (
            <g key={i}>{part}</g>
          ) : (
            <motion.g
              key={i}
              initial={{ scale: 0, opacity: 0 }}
              animate={{ scale: 1, opacity: 1 }}
              transition={{ ...SPRING_BOUNCY, delay: i * STEP }}
              style={{ transformBox: "fill-box", transformOrigin: "50% 100%" }}
            >
              {part}
            </motion.g>
          ),
        )}
      </svg>
      <h2 className="text-xl font-heading font-bold">{t("seasons.empty.title")}</h2>
      <p className="text-sm text-text-secondary mt-2">{t(`seasons.empty.${halloween ? "halloween" : scene}`)}</p>
    </>
  );
}
