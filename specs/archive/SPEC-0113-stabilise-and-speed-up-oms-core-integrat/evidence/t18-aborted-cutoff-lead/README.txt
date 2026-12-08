Fourth AC-1 attempt (2026-12-07 13:46): runs 1-4 passed (682, 634, 681, 790 s); run 5 failed one test,
TwoInstanceIntegrationTest#schedulersRunOnTheLeaderOnly: "the leader closed them". Its end-of-day
cutoff was 2 minutes ahead; the first second instance took 68 s to start under load, the cutoff
(13:47:00Z) passed before the GTD orders were due, and end of day closed none (log: "End of day of
XNAS at 2026-12-07T13:47:00Z: 0 order(s) expired, 0 closed"). Fixed with TestWindows.CUTOFF_LEAD
(10 min); AC-1 and AC-2 run again from scratch.
