// OmsLabLogo.test.tsx - The logo is the OMSLab flask, and its colours come from tokens (SPEC-0060 AC-2,
// SPEC-0179 AC-4).
import React from 'react';
import { render, screen } from '@testing-library/react';
import OmsLabLogo from './OmsLabLogo';
import { omsTokens } from '../theme/tokens';

describe('OmsLabLogo (SPEC-0179)', () => {
  it('defaults to currentColor and fills the flask in the accent token', () => {
    const { container } = render(<OmsLabLogo />);
    const [glass, contents] = Array.from(container.querySelectorAll('path'));

    expect(glass.getAttribute('stroke')).toBe('currentColor');
    expect(contents.getAttribute('fill')).toBe(omsTokens.accent);
    expect(container.querySelector('text')?.getAttribute('fill')).toBe('currentColor');
  });

  it('uses a given colour for the text and the glass', () => {
    const { container } = render(<OmsLabLogo color="var(--oms-text-strong)" />);
    expect(container.querySelector('text')?.getAttribute('fill')).toBe('var(--oms-text-strong)');
    expect(container.querySelector('path')?.getAttribute('stroke')).toBe('var(--oms-text-strong)');
  });

  it('is one image named OMSLab logo that shows the name', () => {
    render(<OmsLabLogo />);
    expect(screen.getByRole('img', { name: 'OMSLab logo' }).textContent).toBe('OMSLab');
  });
});
