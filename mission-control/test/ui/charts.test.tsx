import { cleanup, fireEvent, render } from '@testing-library/react';
import { Histogram, LatencyChart, StateBars, ThroughputChart } from '../../src/ui/components/charts';
import { series, summary } from './fixtures';

// jsdom lays nothing out, and Recharts draws nothing at a size of zero.
beforeEach(() => {
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
    return this.classList.contains('recharts-responsive-container') ? new DOMRect(0, 0, 560, 220) : new DOMRect();
  });
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

/** Every colour in the drawn chart: attributes and inline styles, also those that Recharts sets by itself. */
function colours(container: HTMLElement): string[] {
  return [...container.querySelectorAll<HTMLElement>('*')].flatMap((e) => [
    ...['fill', 'stroke', 'color'].map((name) => e.getAttribute(name) ?? ''),
    ...['color', 'background-color', 'border', 'border-color', 'fill', 'stroke'].map((name) => e.style.getPropertyValue(name)),
  ]).filter(Boolean);
}
const ALLOWED = /^(none|currentColor|transparent|0px|(\d+px solid )?var\(--color-[\w-]+\))$/;

describe('charts (SPEC-0207 AC-7)', () => {
  const s = summary();
  it.each([
    ['throughput', <ThroughputChart series={series} />],
    ['latency', <LatencyChart figure="toFilled" series={series} stats={s.figures.toFilled} />],
    ['states', <StateBars counts={s.stateCounts} />],
    ['histogram', <Histogram title="Time to filled" stats={s.figures.toFilled} testId="histogram" />],
  ])('%s: every colour is a token, also under the mouse', (_, chart) => {
    const { container } = render(chart);
    const surface = container.querySelector('.recharts-wrapper')!;
    fireEvent.mouseEnter(surface, { clientX: 300, clientY: 90 });
    fireEvent.mouseMove(surface, { clientX: 300, clientY: 90 });
    expect(container.querySelector('.recharts-tooltip-cursor'), 'the marker under the mouse').not.toBeNull();
    expect(container.querySelector('.recharts-cartesian-axis-line')).not.toBeNull();
    expect([...new Set(colours(container))].filter((c) => !ALLOWED.test(c))).toEqual([]);
  });
});
