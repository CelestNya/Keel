# Flight chunk scheduling

On Fabric and NeoForge, `chunks.flightDeferral=true` lets the server
briefly delay newly ready terrain behind a fast, steadily flying Keel player.
Set it to `false` to keep pacing and ranking without the delay. Turning off
`chunks.prioritize` disables all three. Vanilla TCP uses vanilla selection.

## When chunks wait

The sender samples positions even with no pending chunks or while pacing is
paused. Deferral requires two consecutive one-tick steps of at least two
horizontal blocks each, while fall-flying or using the flying ability, off
the ground and not changing dimensions. A turn of more than 30 degrees from
the smoothed heading, a slower step, a descent of more than one block per
tick, loss of flight, a tick gap or a jump of more than 12 blocks per tick
in 3D breaks the streak. The sender discards the flight history immediately.
Old pending chunks remain eligible after flight resumes. A sharp turn also
replaces the ranking heading instead of blending in the old direction.

During steady flight a candidate must satisfy all of these conditions to wait:

- Vanilla first added it to the pending set during this streak, fewer than
  ten server ticks ago. Duplicate marks and blocked sends do not renew it.
- It lies behind the horizontal travel direction, outside the central 7x7.
  Looking backward does not reverse the prediction. The central 3x3 also
  retains first priority in ranking.
- It is inside the player's current tracking view but would leave it after
  advancing one to two chunks along the heading, rounded per axis. Keel translates
  the candidate in the opposite direction and calls the actual tracking
  view's `contains` method. This preserves each version's radius and edge
  shape. An unknown view or a center mismatch disables filtering for the batch.

## Pending ownership

`PlayerChunkSenderMixin` observes the result of `LongSet.add` in
`markChunkPendingToSend`. The flight history has 256 direct-mapped slots
(3 KiB of primitive array data per active sender). A collision makes the
evicted position eligible. No chunks, packets or copies of the pending set
are retained. History updates and lookups take constant time.

In `collectChunksToSend`, Keel filters the boxed stream before
`Comparators.least` when the quota binds, and the primitive stream before
chunk lookup when the whole queue fits. This adds no second traversal.
Only vanilla removes selected chunks or drops chunks leaving the view.
At age ten a still-pending chunk competes normally; this is a bound on
filtering, not on delivery. Ranking, quota, readiness and backpressure can
still delay it. No committed batch or encoded data is changed.

## Validation and limits

Core tests cover the motion transitions, protected areas, projected view,
cache eviction, tick wrap and a model of pending selection. They do not
load the mixin. On both versions, check a constrained quota and a nearly
empty queue, reverse direction, land, then stop and let the queue drain.
Compare with deferral disabled at the same view distance. Check for missing
nearby chunks, late rear terrain and sends that leave the view soon after.

Position samples cannot distinguish a small teleport from ordinary movement
or predict a gentle landing before ground contact. Jitter can disable
deferral, and a player looking back may see distant gaps. The
[26.3 scheduling model](terrain-research-26.3.md#flight-scheduling-model-not-a-network-test)
used known route directions, not this detector. Its send counts are not
measurements of wire savings or live-server performance.
