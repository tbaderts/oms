// Fail fast when the UI under test is not there (SPEC-0110 AC-7): one request with a timeout, and an
// error that names the URL, instead of a browser test that waits out its timeouts.

export async function assertReachable(url: string, timeoutMs = 10_000): Promise<void> {
  const fail = (cause: string): never => {
    throw new Error(
      `oms-ui is not reachable at ${url} (${cause}). ` +
        "Start the stack with 'docker compose up -d' or set E2E_BASE_URL.",
    );
  };
  let response: Response;
  try {
    response = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
  } catch (e) {
    const err = e as Error & { cause?: { code?: string; message?: string } };
    const cause =
      err.name === 'TimeoutError'
        ? `no answer within ${timeoutMs} ms`
        : err.cause?.code ?? err.cause?.message ?? err.message;
    return fail(cause);
  }
  await response.body?.cancel();
  if (!response.ok) {
    fail(`HTTP ${response.status}`);
  }
}
