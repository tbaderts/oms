import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { build } from 'vite';

// The look of oms-ui (SPEC-0207). The UI is built once, because only the built CSS shows which colours reach the browser.
const root = resolve(__dirname, '../..');
const ui = join(root, 'src/ui');
const theme = readFileSync(join(ui, 'index.css'), 'utf8');
const omsUi = readFileSync(resolve(root, '../oms-ui/frontend/src/theme/_tokens.scss'), 'utf8');

const definitions = (css: string) => new Map([...css.matchAll(/^\s*--([\w-]+):\s*([^;]+);/gm)].map((m) => [m[1], m[2].trim()]));
const own = new Map([...definitions(theme)].filter(([, value]) => value !== 'initial'));
const tokens = definitions(omsUi);

/** The name of the oms-ui token that a theme variable repeats. */
function omsName(name: string): string {
  if (name === 'font-sans') return 'oms-font-family';
  return `oms-${name.startsWith('color-') ? name.slice('color-'.length) : name.replace(/^text-/, 'font-size-')}`;
}

const sources = (readdirSync(ui, { recursive: true }) as string[])
  .filter((f) => /\.tsx?$/.test(f))
  .map((f) => ({ file: f, text: readFileSync(join(ui, f), 'utf8') }));
const COLOUR = /#[0-9a-f]{3,8}\b|\b(?:rgba?|hsla?|hwb|lab|lch|oklab|oklch)\([^)]*\)/gi;

let out: string;
let css: string;
beforeAll(async () => {
  out = mkdtempSync(join(tmpdir(), 'mission-control-ui-'));
  await build({ root, configFile: join(root, 'vite.config.ts'), logLevel: 'error', build: { outDir: out, emptyOutDir: true } });
  css = readdirSync(join(out, 'assets')).filter((f) => f.endsWith('.css')).map((f) => readFileSync(join(out, 'assets', f), 'utf8')).join('\n');
}, 120_000);
afterAll(() => out && rmSync(out, { recursive: true, force: true }));

describe('the look of oms-ui (SPEC-0207)', () => {
  it("each token equals oms-ui's (AC-7)", () => {
    for (const kind of ['color-', 'text-', 'radius-', 'font-']) expect([...own.keys()].some((n) => n.startsWith(kind)), kind).toBe(true);
    const differing = [...own].filter(([name, value]) => tokens.get(omsName(name)) !== value).map(([name, value]) => `--${name}: ${value}, in oms-ui ${tokens.get(omsName(name))}`);
    expect(differing).toEqual([]);
  });

  it('only tokens colour the UI (AC-7)', () => {
    // Tailwind's own palette, type sizes and corners are gone, so a class cannot bring them back.
    for (const kind of ['color', 'text', 'radius']) expect(theme).toContain(`--${kind}-*: initial;`);
    expect(sources.flatMap(({ file, text }) => [...text.matchAll(COLOUR)].map((m) => `${file}: ${m[0]}`))).toEqual([]);
    const literal = [...css.replace(/--color-[\w-]+:[^;}]+|@supports[^{]+/g, '').matchAll(COLOUR)].map((m) => m[0]);
    expect(literal.filter((c) => !/^#0{4}(0{4})?$/.test(c))).toEqual([]); // #0000 is transparent
  });

  it('every token that is used is defined (AC-7)', () => {
    const used = [...sources, { file: 'index.css', text: theme }].flatMap(({ file, text }) => [...text.matchAll(/var\(--([\w-]+)/g)].map((m) => ({ file, name: m[1] })));
    expect(used.length).toBeGreaterThan(20);
    expect(used.filter(({ name }) => !own.has(name)).map(({ file, name }) => `${file}: --${name}`)).toEqual([]);
  });

  it('every class has a rule (AC-7)', () => {
    const classes = sources.flatMap(({ file, text }) =>
      [...text.matchAll(/className=(?:"([^"]*)"|\{`([^`]*)`\})/g), ...text.matchAll(/'()(bg-\S+ text-\S+)'/g)]
        .flatMap((m) => (m[1] || m[2] || '').replace(/\$\{[^']*'([^']*)'[^']*'([^']*)'\}/g, '$1 $2').replace(/\$\{.*?\}/g, '').split(/\s+/))
        .filter(Boolean)
        .map((name) => ({ file, name })),
    );
    expect(classes.length).toBeGreaterThan(100);
    const missing = classes.filter(({ name }) => !css.includes(`.${name.replace(/[^\w-]/g, '\\$&')}`));
    expect([...new Set(missing.map(({ file, name }) => `${file}: ${name}`))]).toEqual([]);
  });

  it('the text and the chart lines are readable (AC-8)', () => {
    const ratio = (text: string, surface: string, tint?: string) => contrast(parse(text), tint ? over(parse(tint), parse(surface)) : parse(surface));
    const pairs: [string, string, number, string?][] = [
      ...['bg', 'surface', 'input-bg', 'hover'].flatMap((s): [string, string, number][] => [['text', s, 4.5], ['text-strong', s, 4.5], ['text-muted', s, 3]]),
      ['text', 'surface-overlay', 4.5],
      ...['accent', 'accent-hover', 'accent-active'].map((s): [string, string, number] => ['text-on-accent', s, 4.5]),
      // Badges and notes: a tone on its tint, on the page or on a panel.
      ...['success', 'warning', 'danger', 'info'].flatMap((t) => ['bg', 'surface', 'hover'].map((s): [string, string, number, string] => [t, s, 4.5, `${t}-bg`])),
      // The same tones as plain text, and the chart lines and bars.
      ...['info', 'warning', 'danger', 'accent', 'violet'].map((t): [string, string, number] => [t, 'surface', 3]),
    ];
    expect(pairs.filter(([t, s, least, tint]) => ratio(t, s, tint) < least).map(([t, s, , tint]) => `${t} on ${s}: ${ratio(t, s, tint).toFixed(2)}`)).toEqual([]);
  });

  it('the built page has its favicon (AC-5)', () => {
    const icon = readFileSync(join(out, 'index.html'), 'utf8').match(/<link rel="icon" href="\/([^"]+)"/)?.[1];
    expect(icon).toBeDefined();
    expect(existsSync(join(out, icon!))).toBe(true);
  });
});

type Rgba = [number, number, number, number];

function parse(name: string): Rgba {
  const value = own.get(`color-${name}`);
  const hex = value?.match(/^#([0-9a-f]{6})$/i);
  if (hex) return [0, 2, 4].map((i) => parseInt(hex[1].slice(i, i + 2), 16)).concat(1) as Rgba;
  const rgba = value?.match(/^rgba\((\d+), (\d+), (\d+), ([\d.]+)\)$/);
  if (!rgba) throw new Error(`no colour --color-${name}: ${value}`);
  return rgba.slice(1).map(Number) as Rgba;
}

/** A translucent colour as it shows over an opaque one. */
const over = (top: Rgba, below: Rgba): Rgba => [0, 1, 2].map((i) => top[i] * top[3] + below[i] * (1 - top[3])).concat(1) as Rgba;

/** The WCAG contrast ratio. */
function contrast(a: Rgba, b: Rgba): number {
  const luminance = (c: Rgba) => {
    const [r, g, bl] = c.slice(0, 3).map((v) => (v / 255 <= 0.03928 ? v / 255 / 12.92 : ((v / 255 + 0.055) / 1.055) ** 2.4));
    return 0.2126 * r + 0.7152 * g + 0.0722 * bl;
  };
  const [high, low] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (high + 0.05) / (low + 0.05);
}
