Second AC-1 attempt (2026-12-07 12:03): run 1 passed (540 s); run 2 failed, all 8 ReplicaIntegrationTest
tests, because the replica Postgres container did not report ready within Testcontainers default
60 s under the saturated CPU (ContainerLaunchException). Fixed with TestWindows.CONTAINER_START;
the attempt was stopped and AC-1 run again from scratch.
