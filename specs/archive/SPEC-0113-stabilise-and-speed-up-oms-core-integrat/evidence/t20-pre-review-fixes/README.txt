T-20 on the code before the review fixes (2026-12-08 07:56-08:23):
- spec verify PASS (gradlew check exit 0, 836 s): t20-spec-verify.log, oms-core-1.log.
- Run report on its results: 22 contexts, 18 instances, 502 baseline cases once, wall 752 s (FAIL,
  limit 720 s). QuerySearchVersion ran first in the JVM (Gradle runs previously failed classes first)
  and paid the cold start: t20-integration-run-report-failed-first-order.txt.
- Clean integrationTest --rerun: wall 743 s (FAIL), otherwise the same: t20-integration-run-report.txt,
  t20-ac5-integrationTest.log.
Both with the compose stack, the developer-cockpit dev server and a Playwright test server running.
