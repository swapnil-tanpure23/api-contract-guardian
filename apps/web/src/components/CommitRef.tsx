/** A commit SHA shortened to 7 characters, with the full value available on hover. */
export function CommitRef({ sha, fallback }: { sha?: string; fallback: string }) {
  if (!sha) return <code>{fallback}</code>;
  return <code title={sha}>{sha.length > 7 ? sha.slice(0, 7) : sha}</code>;
}
