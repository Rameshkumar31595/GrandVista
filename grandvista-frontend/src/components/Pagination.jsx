import { useEffect, useState } from 'react';

/** Client-side paging of an already loaded list. Goes back to page 1 when the list or resetKey changes. */
export function usePagination(items, pageSize = 9, resetKey = '') {
  const [page, setPage] = useState(1);
  const total = items ? items.length : 0;
  const pages = Math.max(1, Math.ceil(total / pageSize));

  useEffect(() => { setPage(1); }, [total, resetKey]);

  const current = Math.min(page, pages);
  const pageItems = items ? items.slice((current - 1) * pageSize, current * pageSize) : [];
  return { page: current, pages, total, pageSize, pageItems, setPage };
}

/** Previous / Next controls. Renders nothing when everything fits on one page. */
export default function Pagination({ page, pages, total, pageSize, onChange }) {
  if (pages <= 1) return null;
  const first = (page - 1) * pageSize + 1;
  const last = Math.min(page * pageSize, total);
  return (
    <nav className="pagination" aria-label="Pagination">
      <button type="button" className="btn btn-outline btn-sm" disabled={page <= 1} onClick={() => onChange(page - 1)}>
        Previous
      </button>
      <span className="pagination-info" aria-live="polite">
        Page {page} of {pages} <span className="muted">({first}-{last} of {total})</span>
      </span>
      <button type="button" className="btn btn-outline btn-sm" disabled={page >= pages} onClick={() => onChange(page + 1)}>
        Next
      </button>
    </nav>
  );
}
