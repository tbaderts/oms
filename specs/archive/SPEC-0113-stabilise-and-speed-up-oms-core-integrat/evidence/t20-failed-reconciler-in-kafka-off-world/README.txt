First T-20 spec verify (2026-12-08 07:40-07:54): 502 integration tests, 1 failed,
QuerySearchVersionIntegrationTest#search_readsTheVersionFromTheOrderWithoutQueryingTheEventLog
(verifyNoInteractions(orderEventRepository) found 5 calls). Cause, from the test's own output: the
cached Kafka-off context resumed at 07:50:55, took SCHEDULER leadership and ran the overdue
EventLogReconciler, which replayed orders through the shared orderEventRepository spy during the
test ("Event log inconsistent for order ORD-VER-1: the order has no events"). Test-side, from
T-12's AbstractKafkaOffIntegrationTest: the default world sets oms.reconciliation.enabled=false,
the new Kafka-off (and SQL-counting) world did not. Fixed by setting it in both worlds; verify
run again. Not a production bug: the reconciler behaved as designed on test data with no events.
