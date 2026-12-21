import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { api } from '../api/client';
import type { KnowledgeDocumentKind } from '../api/types';
import { hasRole, useAccess } from '../auth/AuthContext';
import { EmptyState, ErrorState, Loading } from '../components/States';

const KIND_LABEL: Record<KnowledgeDocumentKind, string> = {
  POLICY: 'Policy',
  MIGRATION_GUIDE: 'Migration guide',
  ARCHITECTURE: 'Architecture note',
};

/**
 * Governance policies and migration guides that AI explanations may cite (ADR 0009). Specifications
 * are indexed automatically; documents are added here. Text is stored and searched, never executed.
 */
export function KnowledgePage() {
  const { role, devMode } = useAccess();
  const canEdit = devMode || hasRole(role, 'ADMIN');
  const queryClient = useQueryClient();
  const documents = useQuery({
    queryKey: ['knowledge-documents'],
    queryFn: ({ signal }) => api.listKnowledgeDocuments(signal),
  });
  const remove = useMutation({
    mutationFn: (id: string) => api.deleteKnowledgeDocument(id),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['knowledge-documents'] }),
  });
  const reindex = useMutation({ mutationFn: () => api.reindexKnowledge() });

  return (
    <main>
      <h1>Knowledge</h1>
      <p className="muted">
        Policies and migration guides that AI explanations can cite as evidence. API specifications are indexed
        automatically from each analysis. An explanation that no indexed source supports is labelled{' '}
        <strong>insufficient evidence</strong>.
      </p>
      {canEdit && <AddDocument />}
      {documents.isPending && <Loading label="Loading documents" />}
      {documents.isError && <ErrorState error={documents.error} onRetry={() => void documents.refetch()} />}
      {documents.isSuccess && documents.data.length === 0 && (
        <EmptyState title="No documents yet">
          <p>Add your API deprecation policy or a migration guide so explanations can cite it.</p>
        </EmptyState>
      )}
      {documents.isSuccess && documents.data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Title</th>
                <th scope="col">Kind</th>
                <th scope="col">Scope</th>
                <th scope="col" className="num">
                  Sections
                </th>
                <th scope="col">Added</th>
                {canEdit && (
                  <th scope="col">
                    <span className="visually-hidden">Actions</span>
                  </th>
                )}
              </tr>
            </thead>
            <tbody>
              {documents.data.map((d) => (
                <tr key={d.id}>
                  <td>{d.title}</td>
                  <td>{KIND_LABEL[d.kind]}</td>
                  <td>{d.repositoryId ? 'One repository' : 'Organization'}</td>
                  <td className="num">{d.chunkCount}</td>
                  <td className="small">
                    {new Date(d.createdAt).toLocaleDateString()} by {d.createdBy}
                  </td>
                  {canEdit && (
                    <td>
                      <button
                        type="button"
                        className="button"
                        disabled={remove.isPending}
                        onClick={() => {
                          if (window.confirm(`Delete "${d.title}"? Explanations will no longer cite it.`)) {
                            remove.mutate(d.id);
                          }
                        }}
                      >
                        Delete<span className="visually-hidden"> {d.title}</span>
                      </button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {remove.isError && (
        <p role="alert">Could not delete the document: {remove.error.message}</p>
      )}
      {canEdit && (
        <p>
          <button type="button" className="button" onClick={() => reindex.mutate()} disabled={reindex.isPending}>
            {reindex.isPending ? 'Rebuilding…' : 'Rebuild index'}
          </button>{' '}
          {reindex.isSuccess && (
            <span role="status" className="small">
              Rebuilt {reindex.data.documents} document(s); specifications are re-indexed at their next use.
            </span>
          )}
          {reindex.isError && (
            <span role="alert" className="small">
              Could not rebuild the index: {reindex.error.message}
            </span>
          )}
        </p>
      )}
    </main>
  );
}

function AddDocument() {
  const queryClient = useQueryClient();
  const [kind, setKind] = useState<KnowledgeDocumentKind>('POLICY');
  const [title, setTitle] = useState('');
  const [content, setContent] = useState('');
  const create = useMutation({
    mutationFn: () => api.createKnowledgeDocument({ kind, title: title.trim(), content }),
    onSuccess: () => {
      setTitle('');
      setContent('');
      void queryClient.invalidateQueries({ queryKey: ['knowledge-documents'] });
    },
  });
  const submit = (e: FormEvent) => {
    e.preventDefault();
    create.mutate();
  };
  return (
    <form className="panel-form" onSubmit={submit}>
      <h2>Add a document</h2>
      <label>
        Kind
        <select value={kind} onChange={(e) => setKind(e.target.value as KnowledgeDocumentKind)}>
          {Object.entries(KIND_LABEL).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
      </label>
      <label>
        Title
        <input value={title} onChange={(e) => setTitle(e.target.value)} required maxLength={300} />
      </label>
      <label>
        Markdown content
        <textarea
          value={content}
          onChange={(e) => setContent(e.target.value)}
          required
          rows={10}
          maxLength={200000}
          aria-describedby="doc-hint"
        />
      </label>
      <p id="doc-hint" className="small muted">
        Each heading becomes a citable section. Do not paste secrets: content is sent to the AI service as context.
      </p>
      {create.isError && <p role="alert">Could not add the document: {create.error.message}</p>}
      <button type="submit" className="button primary" disabled={create.isPending || !title.trim() || !content.trim()}>
        {create.isPending ? 'Adding…' : 'Add document'}
      </button>
    </form>
  );
}
