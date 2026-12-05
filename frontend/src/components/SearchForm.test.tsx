import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { EMPTY_FILTERS, SearchForm, validate } from './SearchForm';

describe('validate', () => {
  it('requires a route and a date to search providers', () => {
    expect(Object.keys(validate(EMPTY_FILTERS, 'aggregate'))).toEqual(['origin', 'destination', 'departureDate']);
  });

  it('allows filtering stored offers without a route', () => {
    expect(validate(EMPTY_FILTERS, 'stored')).toEqual({});
  });

  it('rejects malformed codes and prices', () => {
    const errors = validate({ ...EMPTY_FILTERS, origin: 'MADR', carrier: 'IBE', maxPrice: '-5' }, 'stored');
    expect(Object.keys(errors).sort()).toEqual(['carrier', 'maxPrice', 'origin']);
    expect(validate({ ...EMPTY_FILTERS, maxPrice: '0' }, 'stored')).toHaveProperty('maxPrice');
    expect(validate({ ...EMPTY_FILTERS, maxPrice: '250.5' }, 'stored')).toEqual({});
  });
});

describe('SearchForm', () => {
  it('submits the filters for a provider search', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'mad');
    await user.type(screen.getByLabelText('Destination'), 'jfk');
    await user.type(screen.getByLabelText('Departure date'), '2027-01-15');
    await user.type(screen.getByLabelText('Max price'), '400');
    await user.click(screen.getByRole('button', { name: 'Search providers' }));

    expect(onSubmit).toHaveBeenCalledWith(
      { ...EMPTY_FILTERS, origin: 'mad', destination: 'jfk', departureDate: '2027-01-15', maxPrice: '400' },
      'aggregate',
    );
  });

  it('shows field errors and does not submit an invalid search', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} onSubmit={onSubmit} />);
    await userEvent.setup().click(screen.getByRole('button', { name: 'Search providers' }));

    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByLabelText('Origin')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByText('Departure date is required')).toBeInTheDocument();
  });

  it('shows field errors returned by the server', () => {
    render(<SearchForm busy={false} serverErrors={{ carrier: 'unknown airline' }} onSubmit={vi.fn()} />);
    expect(screen.getByRole('alert')).toHaveTextContent('unknown airline');
  });

  it('disables both actions while busy', () => {
    render(<SearchForm busy onSubmit={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Search providers' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Filter stored offers' })).toBeDisabled();
  });
});
