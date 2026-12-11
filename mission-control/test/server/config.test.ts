import { loadConfig } from '../../src/server/config.js';
import { defaultOrigins } from '../../src/server/api/routes.js';

describe('AC-1: mission-control listens on 8099 unless MC_PORT says otherwise', () => {
  it('defaults to port 8099 and MC_PORT overrides it', () => {
    expect(loadConfig({}).port).toBe(8099);
    expect(loadConfig({ MC_PORT: '9123' }).port).toBe(9123);
  });

  it('default origins are the server on 8099 and the dev server', () => {
    expect(defaultOrigins().sort()).toEqual(
      ['http://localhost:8099', 'http://localhost:5181', 'http://127.0.0.1:8099', 'http://127.0.0.1:5181'].sort(),
    );
  });
});
