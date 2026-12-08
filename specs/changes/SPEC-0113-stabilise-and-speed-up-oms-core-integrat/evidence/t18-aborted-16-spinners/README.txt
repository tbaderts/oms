Fifth AC-1 attempt (2026-12-07, 16 spinners, one per logical processor): runs 1-4 passed
(906, 853, 630, 851 s); run 5 failed at 16:01 on infrastructure: the archive replica Postgres
container did not report ready within TestWindows.CONTAINER_START (3 min), so ReplicaIntegrationTest
could not load its context (ContainerLaunchException, see run-5/gradle.log). The laptop throttled
under 16 spinners (run times grew from about 500 s to about 970 s across the attempts). The harness
was stopped before AC-2. The requester then changed the load definition to 8 busy-spinning threads
(decision of 2026-12-08), and AC-1 and AC-2 were run again from scratch under that load.
