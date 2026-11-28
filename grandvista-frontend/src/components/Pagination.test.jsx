import { act, renderHook, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import Pagination, { usePagination } from './Pagination';

describe('usePagination', () => {
  const items = Array.from({ length: 25 }, (_, i) => i + 1);

  it('slices the list into pages and clamps to the last page', () => {
    const { result } = renderHook(() => usePagination(items, 10));
    expect(result.current.pages).toBe(3);
    expect(result.current.pageItems).toEqual(items.slice(0, 10));
    act(() => result.current.setPage(3));
    expect(result.current.pageItems).toEqual([21, 22, 23, 24, 25]);
    act(() => result.current.setPage(99));
    expect(result.current.page).toBe(3);
  });

  it('goes back to page 1 when the list changes', () => {
    const { result, rerender } = renderHook(({ list }) => usePagination(list, 10), { initialProps: { list: items } });
    act(() => result.current.setPage(2));
    expect(result.current.page).toBe(2);
    rerender({ list: items.slice(0, 15) });
    expect(result.current.page).toBe(1);
  });

  it('handles an empty or missing list', () => {
    expect(renderHook(() => usePagination([], 10)).result.current.pages).toBe(1);
    expect(renderHook(() => usePagination(null, 10)).result.current.pageItems).toEqual([]);
  });
});

describe('Pagination', () => {
  it('renders nothing when everything fits on one page', () => {
    const { container } = render(<Pagination page={1} pages={1} total={3} pageSize={10} onChange={() => {}} />);
    expect(container).toBeEmptyDOMElement();
  });

  it('disables Previous on the first page and Next on the last, and reports the range', async () => {
    const onChange = vi.fn();
    const { rerender } = render(<Pagination page={1} pages={3} total={25} pageSize={10} onChange={onChange} />);
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();
    expect(screen.getByText(/Page 1 of 3/)).toBeInTheDocument();
    expect(screen.getByText('(1-10 of 25)')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(onChange).toHaveBeenCalledWith(2);

    rerender(<Pagination page={3} pages={3} total={25} pageSize={10} onChange={onChange} />);
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
    expect(screen.getByText('(21-25 of 25)')).toBeInTheDocument();
  });
});
