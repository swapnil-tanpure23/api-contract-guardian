import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Impact } from '../api/types';
import { ConsumerImpact } from '../components/ConsumerImpact';

const evidence = (over: Partial<Impact['consumers'][number]['findings'][number]['dependency']> = {}) => ({
  id: 'd1',
  scope: 'OPERATION' as const,
  uses: 'DELETE /payments/{id}',
  verification: 'CONFIRMED' as const,
  source: 'MANUAL' as const,
  evidenceReference: 'checkout-web/src/api/payments.ts#L88',
  lastObservedAt: '2026-12-20T10:00:00Z',
  lastObservedRevision: 'a1b2c3d',
  ...over,
});

const finding = (id: string, title: string) => ({
  findingId: id,
  ruleId: 'CG-OP-001',
  compatibility: 'BREAKING' as const,
  title,
  operation: 'DELETE /payments/{paymentId}',
  location: '',
});

function renderImpact(impact: Impact) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response(JSON.stringify(impact), { status: 200, headers: { 'Content-Type': 'application/json' } })),
  );
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <ConsumerImpact analysisId="a1" />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const empty: Omit<Impact, 'status'> = {
  analysisId: 'a1',
  specificationId: 's1',
  registeredConsumers: 0,
  relevantFindings: 2,
  findingsTruncated: false,
  consumers: [],
  transitive: [],
  findingsWithoutKnownConsumers: [],
};

describe('ConsumerImpact', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('says impact is unknown when no consumer is registered', async () => {
    renderImpact({ ...empty, status: 'NO_CONSUMERS_REGISTERED' });
    expect(await screen.findByText('Affected consumers are unknown.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Register consumers' })).toHaveAttribute('href', '/consumers');
  });

  it('lists confirmed, inferred and transitive consumers apart, with evidence', async () => {
    renderImpact({
      ...empty,
      status: 'IMPACT_FOUND',
      registeredConsumers: 3,
      consumers: [
        {
          consumer: { consumerId: 'c1', name: 'Checkout web', serviceIdentifier: 'checkout-web' },
          confidence: 'CONFIRMED',
          matchedFindings: 1,
          breakingFindings: 1,
          findings: [
            { finding: finding('f1', 'Operation removed'), confidence: 'CONFIRMED', reason: 'calls DELETE /payments/{id}', dependency: evidence() },
          ],
        },
        {
          consumer: { consumerId: 'c2', name: 'Mobile app', serviceIdentifier: 'mobile-app' },
          confidence: 'INFERRED',
          matchedFindings: 1,
          breakingFindings: 0,
          findings: [
            {
              finding: { ...finding('f2', 'Response enum value added'), compatibility: 'POTENTIALLY_BREAKING' },
              confidence: 'INFERRED',
              reason: 'calls GET /payments/{id} and reads response 200[application/json].status',
              dependency: evidence({ id: 'd2', verification: 'INFERRED', source: 'CONSUMER_SPEC', evidenceReference: 'consumer spec import 1234' }),
            },
          ],
        },
      ],
      transitive: [
        {
          consumer: { consumerId: 'c3', name: 'Finance dashboard', serviceIdentifier: 'finance-dashboard' },
          path: [{ consumerId: 'c1', name: 'Checkout web', serviceIdentifier: 'checkout-web' }],
          via: evidence({ id: 'd3', uses: 'the whole API', scope: 'API', evidenceReference: 'architecture review' }),
          confidence: 'TRANSITIVE',
        },
      ],
      findingsWithoutKnownConsumers: [finding('f3', 'Required parameter added')],
    });

    const confirmed = (await screen.findByText('Confirmed')).closest('div')!;
    expect(within(confirmed).getByRole('link', { name: 'Checkout web' })).toHaveAttribute('href', '/consumers/c1');
    expect(within(confirmed).getByText(/checkout-web\/src\/api\/payments\.ts#L88 @ a1b2c3d/)).toBeInTheDocument();
    expect(within(confirmed).queryByText('Mobile app')).not.toBeInTheDocument();

    const inferred = screen.getByText('Inferred').closest('div')!;
    expect(within(inferred).getByRole('link', { name: 'Mobile app' })).toBeInTheDocument();
    expect(within(inferred).getByText(/reads response 200\[application\/json\]\.status/)).toBeInTheDocument();

    expect(screen.getByText(/Path: Checkout web → Finance dashboard/)).toBeInTheDocument();
    expect(screen.getByText(/1 change\(s\) matched no registered dependency/)).toBeInTheDocument();
  });
});
