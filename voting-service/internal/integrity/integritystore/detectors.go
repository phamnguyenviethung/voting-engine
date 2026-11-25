package integritystore

// Each detector returns rows of (subject_key, score 0–100, evidence jsonb, members text[]) for one campaign ($1).
// Scores order the review queue; they are not probabilities.

// networkConcentrationSQL: networks with at least $2 distinct actors whose points go at least $3 to one candidate.
// Members: the network's actors who voted for that candidate. One office or one carrier NAT can look like this too,
// which is why a reviewer decides.
const networkConcentrationSQL = `
WITH v AS (
    SELECT network_key, candidate_id, actor_id, points FROM integrity.vote_signal WHERE campaign_id = $1 AND network_key <> ''
), net AS (
    SELECT network_key, count(DISTINCT actor_id) AS actors, sum(points) AS total FROM v
     GROUP BY network_key HAVING count(DISTINCT actor_id) >= $2
), top AS (
    SELECT DISTINCT ON (network_key) network_key, candidate_id, sum(points) AS pts FROM v
     GROUP BY network_key, candidate_id ORDER BY network_key, sum(points) DESC, candidate_id
)
SELECT 'NETWORK:' || n.network_key,
       round(100 * (t.pts::numeric / n.total) * least(1, n.actors / ($2 * 5.0)))::int,
       jsonb_build_object('network_key', n.network_key, 'actors', n.actors, 'points', n.total,
                          'top_candidate_id', t.candidate_id, 'top_share', round(t.pts::numeric / n.total, 3)),
       (SELECT array_agg(DISTINCT v.actor_id ORDER BY v.actor_id) FROM v
         WHERE v.network_key = n.network_key AND v.candidate_id = t.candidate_id)
  FROM net n JOIN top t USING (network_key)
 WHERE t.pts::numeric / n.total >= $3`

// regularIntervalSQL: actors with at least $2 gaps between votes, a mean gap of at least $3 seconds (people clicking
// several times in a row are fast and irregular) and a coefficient of variation below $4.
const regularIntervalSQL = `
WITH g AS (
    SELECT actor_id,
           extract(epoch FROM accepted_at - lag(accepted_at) OVER (PARTITION BY actor_id ORDER BY accepted_at, vote_id)) AS gap
      FROM integrity.vote_signal WHERE campaign_id = $1
), s AS (
    SELECT actor_id, count(gap) AS gaps, avg(gap) AS mean, coalesce(stddev_samp(gap), 0) AS sd
      FROM g WHERE gap IS NOT NULL GROUP BY actor_id
)
SELECT 'ACTOR:' || actor_id,
       round(50 + 50 * (1 - (sd / mean) / $4))::int,
       jsonb_build_object('actor_id', actor_id, 'votes', gaps + 1, 'mean_gap_seconds', round(mean::numeric, 1),
                          'cv', round((sd / mean)::numeric, 4)),
       ARRAY[actor_id]
  FROM s
 WHERE gaps >= $2 AND mean >= $3 AND sd / mean < $4`

// newAccountCohortSQL: accounts registered in the same $4-second bucket that cast their first vote in the campaign
// within $3 seconds of registering; at least $2 such accounts with at least $5 of their points on one candidate.
const newAccountCohortSQL = `
WITH a AS (
    SELECT actor_id, min(account_created_at) AS created FROM integrity.vote_signal
     WHERE campaign_id = $1 AND actor_type = 'ACCOUNT' AND account_created_at IS NOT NULL
     GROUP BY actor_id
    HAVING min(accepted_at) - min(account_created_at) <= make_interval(secs => $3)
), b AS (
    SELECT actor_id, date_bin(make_interval(secs => $4), created, timestamptz '2000-01-01 00:00:00+00') AS bucket FROM a
), p AS (
    SELECT b.bucket, v.candidate_id, v.actor_id, v.points
      FROM b JOIN integrity.vote_signal v ON v.campaign_id = $1 AND v.actor_id = b.actor_id
), tot AS (
    SELECT bucket, count(DISTINCT actor_id) AS actors, sum(points) AS total FROM p
     GROUP BY bucket HAVING count(DISTINCT actor_id) >= $2
), top AS (
    SELECT DISTINCT ON (bucket) bucket, candidate_id, sum(points) AS pts FROM p
     GROUP BY bucket, candidate_id ORDER BY bucket, sum(points) DESC, candidate_id
)
SELECT 'COHORT:' || to_char(t.bucket AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
       round(100 * (t.pts::numeric / o.total) * least(1, o.actors / ($2 * 5.0)))::int,
       jsonb_build_object('registered_from', t.bucket, 'accounts', o.actors, 'points', o.total,
                          'top_candidate_id', t.candidate_id, 'top_share', round(t.pts::numeric / o.total, 3)),
       (SELECT array_agg(DISTINCT p.actor_id ORDER BY p.actor_id) FROM p
         WHERE p.bucket = t.bucket AND p.candidate_id = t.candidate_id)
  FROM tot o JOIN top t USING (bucket)
 WHERE t.pts::numeric / o.total >= $5`

// candidateShareSpikeSQL: 5-minute windows with at least $2 points in which a candidate's share is at least $4 above
// its median share and the robust z-score exceeds $5; candidates need $3 windows for a baseline. Shares, not counts:
// a broadcast that sends everyone voting lifts every candidate. Informational: no members.
const candidateShareSpikeSQL = `
WITH w AS (
    SELECT date_bin('5 minutes', accepted_at, timestamptz '2000-01-01 00:00:00+00') AS win, candidate_id, sum(points) AS pts
      FROM integrity.vote_signal WHERE campaign_id = $1 GROUP BY 1, 2
), t AS (
    SELECT win, sum(pts) AS total FROM w GROUP BY win HAVING sum(pts) >= $2
), s AS (
    SELECT w.win, w.candidate_id, w.pts::float8 / t.total AS share FROM w JOIN t USING (win)
), m AS (
    SELECT candidate_id, percentile_cont(0.5) WITHIN GROUP (ORDER BY share) AS med FROM s
     GROUP BY candidate_id HAVING count(*) >= $3
), d AS (
    SELECT s.candidate_id, percentile_cont(0.5) WITHIN GROUP (ORDER BY abs(s.share - m.med)) AS mad
      FROM s JOIN m USING (candidate_id) GROUP BY s.candidate_id
)
SELECT 'WINDOW:' || s.candidate_id || ':' || to_char(s.win AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI"Z"'),
       least(100, round(100 * (s.share - m.med)))::int,
       jsonb_build_object('candidate_id', s.candidate_id, 'window_start', s.win, 'share', round(s.share::numeric, 3),
                          'median_share', round(m.med::numeric, 3), 'mad', round(d.mad::numeric, 4)),
       NULL::text[]
  FROM s JOIN m USING (candidate_id) JOIN d USING (candidate_id)
 WHERE s.share - m.med >= $4 AND (d.mad = 0 OR (s.share - m.med) / (1.4826 * d.mad) >= $5)`

// hostingNetworkSQL: hosting ASNs (ADR-0018) from which at least $2 distinct actors voted. Members: those actors.
const hostingNetworkSQL = `
WITH v AS (
    SELECT asn, actor_id, candidate_id, points FROM integrity.vote_signal WHERE campaign_id = $1 AND hosting_network
), a AS (
    SELECT asn, count(DISTINCT actor_id) AS actors, sum(points) AS points, count(DISTINCT candidate_id) AS candidates
      FROM v GROUP BY asn HAVING count(DISTINCT actor_id) >= $2
)
SELECT 'ASN:' || a.asn,
       least(100, 40 + 10 * a.actors)::int,
       jsonb_build_object('asn', a.asn, 'actors', a.actors, 'points', a.points, 'candidates', a.candidates),
       (SELECT array_agg(DISTINCT v.actor_id ORDER BY v.actor_id) FROM v WHERE v.asn = a.asn)
  FROM a`
