AC-1 and AC-2 under 8 spinners (2026-12-08 07:03-07:38), on the code before the T-20 review fixes:
AC-1 5/5 passed (270, 249, 245, 255, 215 s), AC-2 10/10 passed (76-88 s). All runs passed.
Superseded, not failed: the review then changed TwoInstanceIntegrationTest (interleaving bound 4 -> 6
alternating fills) and the Kafka-off world (scheduled reconciler and end of day off), so AC-1 and AC-2
were run again on the final code.
