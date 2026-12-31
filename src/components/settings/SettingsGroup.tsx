import type { ReactNode } from "react";

const cn = (...parts: (string | undefined)[]) => parts.filter(Boolean).join(" ");

export function SettingsGroup({ title, icon, action, children, className }: {
  title: ReactNode;
  icon?: ReactNode;
  action?: ReactNode;
  children?: ReactNode;
  className?: string;
}) {
  return (
    <section className={cn("settings-group", className)}>
      <div className="settings-group-label">
        {icon}
        <h3>{title}</h3>
        {action}
      </div>
      <div className="settings-group-card">{children}</div>
    </section>
  );
}

export function SettingsBlock({ description, children, className }: {
  description?: ReactNode;
  children?: ReactNode;
  className?: string;
}) {
  return (
    <div className={cn("settings-block", className)}>
      {description && <p className="settings-block-desc">{description}</p>}
      {children}
    </div>
  );
}

export function SettingsRow({ title, description, icon, control, as, onClick, titleId, className, disabled, children }: {
  title: ReactNode;
  description?: ReactNode;
  icon?: ReactNode;
  control?: ReactNode;
  as?: "label" | "div";
  onClick?: () => void;
  titleId?: string;
  className?: string;
  disabled?: boolean;
  children?: ReactNode;
}) {
  const body = (
    <>
      {icon}
      <div className="settings-row-text">
        <div id={titleId} className="settings-row-title">{title}</div>
        {description && <div className="settings-row-desc">{description}</div>}
        {children}
      </div>
      {control}
    </>
  );
  const rowClass = cn("settings-row", disabled ? "opacity-50" : undefined, className);
  const ariaDisabled = disabled ? true : undefined;
  if (control && as !== "div") return <label className={rowClass} aria-disabled={ariaDisabled}>{body}</label>;
  return (
    <div
      className={rowClass}
      aria-disabled={ariaDisabled}
      data-clickable={onClick ? "" : undefined}
      onClick={onClick}
      role={onClick ? "button" : undefined}
      tabIndex={onClick ? 0 : undefined}
      aria-labelledby={onClick ? titleId : undefined}
      onKeyDown={onClick ? (e) => {
        if (e.target !== e.currentTarget || (e.key !== "Enter" && e.key !== " ")) return;
        e.preventDefault();
        onClick();
      } : undefined}
    >
      {body}
    </div>
  );
}
