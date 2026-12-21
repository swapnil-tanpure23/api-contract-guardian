import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import type { Citation, Explanation, Explanations } from '../api/types';

const shortSha = (sha?: string) => (sha ? sha.slice(0, 7) : undefined);

/** Human-readable label for a context citation: a document section or a spec location at a commit. */
export function citationLabel(c: Citation): string {
  const s = c.source ?? {};
  if (s.documentTitle) return s.section ? `${s.documentTitle} › ${s.section}` : s.documentTitle;
  const where = [s.path ?? 'specification', s.line ? `line ${s.line}` : undefined].filter(Boolean).join(' ');
  const at = shortSha(s.commitSha);
  return [where, s.pointer, at ? `@ ${at}` : undefined].filter(Boolean).join(' ');
}

/**
 * One explanation, shown under its finding. AI text is advisory and rendered as plain text; the
 * evidence line says honestly whether indexed sources support it or only the finding does.
 */
export function ExplanationBlock({ explanation }: { explanation: Explanation }) {
  const context = explanation.citations.filter((c) => c.kind === 'CONTEXT');
  const finding = explanation.citations.find((c) => c.kind === 'FINDING');
  const grounded = explanation.evidenceStatus === 'GROUNDED' && context.length > 0;
  const byModel = explanation.generatedBy === 'MODEL';
  return (
    <section className="explanation" aria-label={byModel ? 'AI explanation' : 'Explanation from the finding'}>
      <header className="explanation-head">
        <strong>{byModel ? 'AI explanation' : 'Explanation (built from the finding)'}</strong>
        <span className={`badge ${grounded ? 'evidence-grounded' : 'evidence-insufficient'}`}>
          {grounded ? 'Cites sources' : 'Insufficient evidence'}
        </span>
      </header>
      <p>{explanation.summary}</p>
      {explanation.consumerImpact && <p>{explanation.consumerImpact}</p>}
      {explanation.suggestedTests.length > 0 && (
        <>
          <p className="small muted">Suggested tests</p>
          <ul className="small">
            {explanation.suggestedTests.map((t) => (
              <li key={t}>{t}</li>
            ))}
          </ul>
        </>
      )}
      <p className="small muted">Evidence</p>
      <ul className="plain-list small">
        {finding && (
          <li>
            Finding <code>{finding.ruleId ?? finding.id}</code>
            {finding.pointer && (
              <>
                {' '}
                at <code className="pointer">{finding.pointer}</code>
              </>
            )}
          </li>
        )}
        {context.map((c) => (
          <li key={c.id}>{citationLabel(c)}</li>
        ))}
        {!grounded && (
          <li className="muted">
            No indexed specification or policy text describes this element, so only the deterministic finding supports
            this explanation.
          </li>
        )}
      </ul>
    </section>
  );
}

const STATUS_TEXT: Record<string, string> = {
  PENDING: 'AI explanations are queued; this page updates automatically.',
  RUNNING: 'AI explanations are being generated; this page updates automatically.',
  FAILED: 'AI explanations could not be generated. The deterministic findings below are complete without them.',
  FALLBACK:
    'The AI model was unavailable, so explanations were built from the findings alone. They contain no AI-generated text.',
};

/** Status of the advisory AI stage, with a way to regenerate (e.g. after adding a policy document). */
export function ExplanationStatus({
  analysisId,
  data,
  canRequest,
}: {
  analysisId: string;
  data: Explanations;
  canRequest: boolean;
}) {
  const queryClient = useQueryClient();
  const regenerate = useMutation({
    mutationFn: () => api.requestExplanations(analysisId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['explanations', analysisId] }),
  });
  if (!data.aiEnabled && data.aiStatus === 'NOT_REQUESTED') return null;
  const busy = data.aiStatus === 'PENDING' || data.aiStatus === 'RUNNING';
  const text =
    STATUS_TEXT[data.aiStatus] ??
    (data.aiStatus === 'COMPLETED'
      ? `${data.explanations.filter((e) => e.evidenceStatus === 'GROUNDED').length} of ${data.explanations.length} explanations cite indexed sources.`
      : 'AI explanations have not been requested for this analysis.');
  return (
    <div
      className={`banner ${data.aiStatus === 'FAILED' || data.aiStatus === 'FALLBACK' ? 'banner-warn' : ''}`}
      role="status"
      aria-live="polite"
    >
      <strong>AI explanations</strong> — {text}{' '}
      <span className="muted small">
        Advisory only: they never change the result.
        {data.model ? ` Model ${data.model}, prompt ${data.promptVersion}.` : ''}
      </span>
      {canRequest && data.aiEnabled && !busy && (
        <div>
          <button
            type="button"
            className="button"
            onClick={() => regenerate.mutate()}
            disabled={regenerate.isPending}
          >
            {regenerate.isPending ? 'Requesting…' : 'Regenerate explanations'}
          </button>
          {regenerate.isError && (
            <span role="alert" className="small">
              {' '}
              Could not request explanations: {regenerate.error.message}
            </span>
          )}
        </div>
      )}
    </div>
  );
}
