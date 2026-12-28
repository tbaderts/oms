// OmsLabLogo.test.tsx - The logo is the OMSLab flask and the outlined name, and its colours come from tokens
// (SPEC-0060 AC-2, SPEC-0179 AC-4, SPEC-0181 AC-2).
import React from 'react';
import { render, screen } from '@testing-library/react';
import OmsLabLogo from './OmsLabLogo';
import { omsTokens } from '../theme/tokens';

/** The four paths of the logo, in drawing order. */
const parts = (container: HTMLElement) => {
  const [glass, contents, oms, lab, ...more] = Array.from(container.querySelectorAll('path'));
  expect(more).toEqual([]);
  return { glass, contents, oms, lab };
};

describe('OmsLabLogo (SPEC-0179, SPEC-0181)', () => {
  it('defaults to currentColor, with the contents and "Lab" in the accent token', () => {
    const { glass, contents, oms, lab } = parts(render(<OmsLabLogo />).container);

    expect(glass.getAttribute('stroke')).toBe('currentColor');
    expect(oms.getAttribute('fill')).toBe('currentColor');
    expect(contents.getAttribute('fill')).toBe(omsTokens.accent);
    expect(lab.getAttribute('fill')).toBe(omsTokens.accent);
  });

  it('uses a given colour for the glass and "OMS" only', () => {
    const { glass, contents, oms, lab } = parts(render(<OmsLabLogo color="var(--oms-text-strong)" />).container);

    expect(glass.getAttribute('stroke')).toBe('var(--oms-text-strong)');
    expect(oms.getAttribute('fill')).toBe('var(--oms-text-strong)');
    expect(contents.getAttribute('fill')).toBe(omsTokens.accent);
    expect(lab.getAttribute('fill')).toBe(omsTokens.accent);
  });

  it('is one image named OMSLab logo that needs no font', () => {
    const { container } = render(<OmsLabLogo />);
    expect(screen.getAllByRole('img', { name: 'OMSLab logo' })).toHaveLength(1);
    expect(container.querySelector('text')).toBeNull();
  });
});
