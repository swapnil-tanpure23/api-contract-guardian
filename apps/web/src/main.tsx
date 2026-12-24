import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter, Link, NavLink, Route, Routes } from 'react-router-dom';
import { ApiError } from './api/client';
import { AccountMenu } from './auth/AccountMenu';
import { hasRole, useAccess } from './auth/AuthContext';
import { AuthGate } from './auth/AuthGate';
import { AnalysesPage } from './pages/AnalysesPage';
import { AnalysisDetailPage } from './pages/AnalysisDetailPage';
import { ApprovalsPage } from './pages/ApprovalsPage';
import { AuditPage } from './pages/AuditPage';
import { KnowledgePage } from './pages/KnowledgePage';
import { MembersPage } from './pages/MembersPage';
import { ConsumersPage } from './consumers/ConsumersPage';
import { ConsumerDetailPage } from './consumers/ConsumerDetailPage';
import './styles.css';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 10_000,
      // Do not retry client errors (4xx); retry transient failures twice.
      retry: (count, error) => !(error instanceof ApiError && error.problem.status >= 400 && error.problem.status < 500) && count < 2,
    },
  },
});

function App() {
  return (
    <>
      <a className="skip-link" href="#content">
        Skip to content
      </a>
      <AuthGate>
        <Shell />
      </AuthGate>
    </>
  );
}

function Shell() {
  const { role, devMode } = useAccess();
  const admin = hasRole(role, 'ADMIN') && !devMode;
  return (
    <>
      <header className="topbar">
        <Link to="/" className="brand">
          API Contract Guardian
        </Link>
        <nav aria-label="Main" className="nav">
          <NavLink to="/" end>
            Analyses
          </NavLink>
          <NavLink to="/consumers">Consumers</NavLink>
          <NavLink to="/knowledge">Knowledge</NavLink>
          <NavLink to="/approvals">Approvals</NavLink>
          {!devMode && <NavLink to="/members">Members</NavLink>}
          {admin && <NavLink to="/audit">Audit log</NavLink>}
        </nav>
        <AccountMenu />
      </header>
      <div id="content">
        <Routes>
          <Route path="/" element={<AnalysesPage />} />
          <Route path="/analyses/:analysisId" element={<AnalysisDetailPage />} />
          <Route path="/consumers" element={<ConsumersPage />} />
          <Route path="/consumers/:consumerId" element={<ConsumerDetailPage />} />
          <Route path="/knowledge" element={<KnowledgePage />} />
          <Route path="/approvals" element={<ApprovalsPage />} />
          <Route path="/members" element={<MembersPage />} />
          <Route path="/audit" element={<AuditPage />} />
          <Route path="*" element={<main><h1>Page not found</h1><Link to="/">Go to analyses</Link></main>} />
        </Routes>
      </div>
    </>
  );
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </QueryClientProvider>
  </StrictMode>,
);
