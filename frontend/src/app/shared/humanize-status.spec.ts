import { humanizeStatus } from './humanize-status';

describe('humanizeStatus', () => {
  it('renders lifecycle enum values as readable sentence case', () => {
    expect(humanizeStatus('PENDING_APPROVAL')).toBe('Pending approval');
    expect(humanizeStatus('PARTIALLY_DISPATCHED')).toBe('Partially dispatched');
  });
});
