#!/usr/bin/env bash
# Duplicate event replay and consumer lag (perf/README.md). Re-publishes every record of flight.raw, so each one is
# a duplicate of a processed batch, samples the lag of the flights-ingestion group until it has caught up, and
# checks that no business record changed (offers, prices, processed events, created or updated change events).
# Run against the composed stack after some aggregation jobs, with no job running:  perf/kafka-replay.sh
set -euo pipefail
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: keep container paths as they are
K=/opt/kafka/bin
BOOTSTRAP=kafka:9092

sql() { docker compose exec -T postgres psql -U flights -d flights -At -c "$1"; }
lag() {
  docker compose exec -T kafka $K/kafka-consumer-groups.sh --bootstrap-server $BOOTSTRAP --describe \
    --group flights-ingestion 2>/dev/null | awk '$2 == "flight.raw" && $6 ~ /^[0-9]+$/ { s += $6 } END { print s + 0 }'
}
records() {
  docker compose exec -T kafka $K/kafka-get-offsets.sh --bootstrap-server $BOOTSTRAP --topic flight.raw \
    | awk -F: '{ s += $3 } END { print s + 0 }'
}
# Offers seeded by perf/seed are left out: maintenance removes them over time, since they have no provider quotes.
state() {
  sql "SELECT count(*) || ' offers, ' || coalesce(sum(final_amount), 0) || ' EUR in total, '
         || (SELECT count(*) FROM processed_event) || ' processed events, '
         || (SELECT count(*) FROM outbox_event WHERE payload->>'type' <> 'REMOVED') || ' created or updated events'
       FROM flight_offer WHERE payload #>> '{selected,provider}' IS DISTINCT FROM 'perf-seed'"
}

before=$(state)
n=$(records)
echo "before: $before; flight.raw holds $n records"
[ "$n" -gt 0 ] || { echo "flight.raw is empty: run some aggregation jobs first" >&2; exit 1; }

start=$(date +%s)
docker compose exec -T kafka sh -c "$K/kafka-console-consumer.sh --bootstrap-server $BOOTSTRAP --topic flight.raw \
    --from-beginning --max-messages $n --timeout-ms 30000 --property print.key=true --property key.separator='|' \
    2>/dev/null | $K/kafka-console-producer.sh --bootstrap-server $BOOTSTRAP --topic flight.raw \
    --property parse.key=true --property key.separator='|' --producer-property max.request.size=16777216" &
producer=$!

# Sample the lag while the duplicates are published and until the group has caught up.
peak=0
while :; do
  current=$(lag)
  [ "$current" -gt "$peak" ] && peak=$current
  if ! kill -0 "$producer" 2>/dev/null && [ "$current" -eq 0 ]; then break; fi
  sleep 1
done
wait "$producer"
elapsed=$(( $(date +%s) - start ))
echo "re-published $n duplicates; lag peaked at $peak records; caught up $elapsed s after the replay started"

sleep 3   # let the outbox relay settle
after=$(state)
echo "after:  $after"
if [ "$before" = "$after" ]; then
  echo "PASS: duplicates changed no business record"
else
  echo "FAIL: duplicates changed the read model" >&2
  exit 1
fi
