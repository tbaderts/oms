import React from 'react';
import { omsTokens } from '../theme/tokens';

interface OmsLabLogoProps {
  width?: number | string;
  height?: number | string;
  className?: string;
  color?: string;
}

/** The OMSLab logo: a lab flask that fills in steps, like an order being filled, and the name (SPEC-0179). */
const OmsLabLogo: React.FC<OmsLabLogoProps> = ({
  width = 232,
  height = 64,
  className = '',
  color = 'currentColor' // the surrounding text colour, so the logo follows the theme (SPEC-0060)
}) => {
  return (
    <svg
      width={width}
      height={height}
      viewBox="0 0 232 64"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      className={className}
      role="img"
      aria-label="OMSLab logo"
    >
      {/* The drawing is repeated in favicon.svg and .github/readme; a test in tools/docs-check compares them. */}
      <path
        d="M23 8H41M26 8V20.97A19 19 0 1 0 38 20.97V8"
        stroke={color}
        strokeWidth="5"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      <path d="M20.46 46H26V40H37V34H44.54A13.5 13.5 0 0 1 20.46 46Z" fill={omsTokens.accent} />
      <text x="66" y="44" fontFamily="Arial, Helvetica, sans-serif" fontWeight="bold" fontSize="38" fill={color}>
        OMSLab
      </text>
    </svg>
  );
};

export default OmsLabLogo;
