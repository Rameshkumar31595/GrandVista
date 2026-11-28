import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { hotelApi } from '../../api/endpoints';
import { renderRoute } from '../../test/helpers';
import AdminHotelsPage from './AdminHotelsPage';

vi.mock('../../api/endpoints', () => ({ hotelApi: { list: vi.fn(), create: vi.fn(), update: vi.fn() } }));

const hotels = Array.from({ length: 12 }, (_, i) => ({
  id: i + 1, name: `Hotel ${i + 1}`, city: 'Chennai', state: 'TN', starRating: 4,
}));

describe('AdminHotelsPage paging', () => {
  beforeEach(() => { hotelApi.list.mockResolvedValue(hotels); });

  it('lists 10 hotels per page', async () => {
    renderRoute(<AdminHotelsPage />, { path: '/admin/hotels' });
    await screen.findByText('Hotel 1');
    expect(screen.getByText('Hotel 10')).toBeInTheDocument();
    expect(screen.queryByText('Hotel 11')).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('Hotel 11')).toBeInTheDocument();
    expect(screen.getByText('Hotel 12')).toBeInTheDocument();
    expect(screen.queryByText('Hotel 1')).not.toBeInTheDocument();
  });
});
