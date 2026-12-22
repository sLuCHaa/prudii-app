export type ReaderActionId =
  | "reply"
  | "replyAll"
  | "forward"
  | "archive"
  | "delete"
  | "tasks"
  | "print"
  | "aiSummary"
  | "aiReply"
  | "unsubscribe";

export const VISIBLE_ACTIONS: ReaderActionId[] = ["reply", "replyAll", "forward", "archive", "delete"];

export function moreActions(opts: { aiEnabled: boolean; offer: "none" | "unsubscribe" | "block" }): ReaderActionId[] {
  const ids: ReaderActionId[] = ["tasks", "print"];
  if (opts.aiEnabled) ids.push("aiSummary", "aiReply");
  if (opts.offer !== "none") ids.push("unsubscribe");
  return ids;
}
