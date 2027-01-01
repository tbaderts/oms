import { instructVenue } from '../stack/support/VenueControl';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

describe('instructVenue (SPEC-0200)', () => {
  let server: StubServer;
  let status: number;

  beforeEach(async () => {
    status = 204;
    server = await stubHttp((_req, res) => (status === 204 ? void res.writeHead(204).end() : json(res, status, { detail: 'The venue has already received this order' })));
  });
  afterEach(() => server.close());

  it('posts the instruction', async () => {
    await instructVenue(server.url, { sessionId: 'S', clOrdId: 'C1', rejectReason: 'no capacity' });
    expect(server.requests).toHaveLength(1);
    expect(server.requests[0]).toMatchObject({ method: 'POST', url: '/api/simulator/instructions', headers: { 'content-type': 'application/json' } });
    expect(JSON.parse(server.requests[0].body)).toEqual({ sessionId: 'S', clOrdId: 'C1', rejectReason: 'no capacity' });
  });

  it('fails with the answer of the simulator', async () => {
    status = 409;
    await expect(instructVenue(server.url, { sessionId: 'S', clOrdId: 'C1', fillQty: 1 })).rejects.toThrow(/exchange simulator .*C1.*HTTP 204.*409.*already received/);
  });
});
