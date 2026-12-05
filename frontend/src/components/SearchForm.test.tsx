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

  it('rejects airports outside the supported list, in any case', () => {
    const airports = ['JFK', 'MAD'];
    expect(validate({ ...EMPTY_FILTERS, origin: 'xyz', destination: 'jfk' }, 'stored', airports)).toEqual({
      origin: 'Invalid airport code',
    });
    expect(validate({ ...EMPTY_FILTERS, origin: 'mad', destination: 'JFK' }, 'stored', airports)).toEqual({});
  });


  it('rejects carriers outside the supported list, in any case', () => {
    expect(validate({ ...EMPTY_FILTERS, carrier: 'zz' }, 'stored', null, ['IB', 'UX'])).toEqual({
      carrier: 'Invalid carrier code',
    });
    expect(validate({ ...EMPTY_FILTERS, carrier: 'ib' }, 'stored', null, ['IB', 'UX'])).toEqual({});
    expect(validate({ ...EMPTY_FILTERS, carrier: 'ZZ' }, 'stored', null, [])).toEqual({});
  });
  it('checks formats only when the airport list is not known or empty', () => {
    expect(validate({ ...EMPTY_FILTERS, origin: 'XYZ' }, 'stored', null)).toEqual({});
    expect(validate({ ...EMPTY_FILTERS, origin: 'XYZ' }, 'stored', [])).toEqual({});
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

  it('flags an unsupported airport as soon as its three letters are typed, and clears it when fixed', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} airports={['JFK', 'MAD']} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    const origin = screen.getByLabelText('Origin');

    await user.type(origin, 'XY');
    expect(screen.queryByText('Invalid airport code')).not.toBeInTheDocument();
    await user.type(origin, 'Z');
    expect(screen.getByRole('alert')).toHaveTextContent('Invalid airport code');
    expect(origin).toHaveAttribute('aria-invalid', 'true');

    await user.clear(origin);
    await user.type(origin, 'mad');
    expect(screen.queryByText('Invalid airport code')).not.toBeInTheDocument();
  });

  it('does not submit a search with an unsupported airport', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} airports={['JFK', 'MAD']} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'MAD');
    await user.type(screen.getByLabelText('Destination'), 'XYZ');
    await user.type(screen.getByLabelText('Departure date'), '2027-01-15');
    await user.click(screen.getByRole('button', { name: 'Search providers' }));
    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByText('Invalid airport code')).toBeInTheDocument();
  });

  it('swaps origin and destination, with their errors', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} airports={['JFK', 'MAD']} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'XYZ');
    await user.type(screen.getByLabelText('Destination'), 'MAD');

    await user.click(screen.getByRole('button', { name: 'Swap origin and destination' }));

    expect(screen.getByLabelText('Origin')).toHaveValue('MAD');
    expect(screen.getByLabelText('Destination')).toHaveValue('XYZ');
    expect(screen.getByLabelText('Origin')).not.toHaveAttribute('aria-invalid');
    expect(screen.getByLabelText('Destination')).toHaveAttribute('aria-invalid', 'true');

    await user.clear(screen.getByLabelText('Destination'));
    await user.type(screen.getByLabelText('Destination'), 'JFK');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(onSubmit).toHaveBeenCalledWith({ ...EMPTY_FILTERS, origin: 'MAD', destination: 'JFK' }, 'stored');
  });

  it('submits a well-formed code outside any list when the engine accepts every code (empty lists)', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} airports={[]} carriers={[]} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'XYZ');
    await user.type(screen.getByLabelText('Carrier'), 'ZZ');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(onSubmit).toHaveBeenCalledWith({ ...EMPTY_FILTERS, origin: 'XYZ', carrier: 'ZZ' }, 'stored');
  });

  it('flags an unsupported carrier as soon as its two characters are typed, and clears it when fixed', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} carriers={['IB', 'UX']} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Carrier'), 'ZZ');
    expect(screen.getByRole('alert')).toHaveTextContent('Invalid carrier code');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(onSubmit).not.toHaveBeenCalled();

    await user.clear(screen.getByLabelText('Carrier'));
    await user.type(screen.getByLabelText('Carrier'), 'ib');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('checks codes typed before the lists arrived once they do', async () => {
    const onSubmit = vi.fn();
    const { rerender } = render(<SearchForm busy={false} airports={null} carriers={null} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'XYZ');
    await user.type(screen.getByLabelText('Carrier'), 'ZZ');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    rerender(<SearchForm busy={false} airports={['JFK', 'MAD']} carriers={['IB']} onSubmit={onSubmit} />);
    expect(screen.getByLabelText('Origin')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText('Carrier')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getAllByRole('alert').map((a) => a.textContent)).toEqual([
      'Invalid airport code',
      'Invalid carrier code',
    ]);
  });

  it('hides server errors of the route once it is swapped, until the next submit', async () => {
    const onSubmit = vi.fn();
    render(<SearchForm busy={false} serverErrors={{ origin: 'is not a supported airport' }} onSubmit={onSubmit} />);
    const user = userEvent.setup();
    expect(screen.getByRole('alert')).toHaveTextContent('is not a supported airport');
    await user.click(screen.getByRole('button', { name: 'Swap origin and destination' }));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    // a submit stopped by the form does not bring it back
    await user.type(screen.getByLabelText('Carrier'), 'X');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.queryByText('is not a supported airport')).not.toBeInTheDocument();

    // a submit that reaches the server shows its errors again (here the parent still passes the old ones)
    await user.clear(screen.getByLabelText('Carrier'));
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(onSubmit).toHaveBeenCalled();
    expect(screen.getByText('is not a supported airport')).toBeInTheDocument();
  });

  it('disables both actions while busy', () => {
    render(<SearchForm busy onSubmit={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Search providers' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Filter stored offers' })).toBeDisabled();
  });
});
