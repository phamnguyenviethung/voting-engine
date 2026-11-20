// Command voting-load generates concurrent vote traffic against voting-api and reports throughput,
// latency percentiles and outcomes. It seeds its own campaign through the development snapshot
// endpoint (VOTEE_INTERNAL_API_ENABLED=true on voting-api).
//
// Scenarios: -hot concentrates votes on one candidate (hot row / hot partition), -retry-every
// re-sends requests with the same Idempotency-Key (retry storm), -actors controls quota
// contention per actor.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"os"
	"slices"
	"sort"
	"sync"
	"time"

	"github.com/google/uuid"
)

type result struct {
	status   int
	code     string
	replayed bool
	latency  time.Duration
}

func main() {
	api := flag.String("api", "http://127.0.0.1:8080", "public voting-api URL")
	internal := flag.String("internal", "http://127.0.0.1:8090", "internal voting-api URL (snapshot seeding)")
	candidates := flag.Int("candidates", 10, "candidates in the seeded campaign")
	actors := flag.Int("actors", 5000, "distinct actors")
	quota := flag.Int("quota", 1000, "free votes per actor per day")
	concurrency := flag.Int("concurrency", 64, "concurrent clients")
	duration := flag.Duration("duration", 20*time.Second, "test duration")
	hot := flag.Float64("hot", 0, "fraction of votes for candidate 0 (0 = uniform)")
	retryEvery := flag.Int("retry-every", 10, "re-send every Nth request with the same key (0 = never)")
	flag.Parse()

	client := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{MaxIdleConnsPerHost: *concurrency * 2}}
	campaignID, candidateIDs, err := seed(client, *internal, *candidates, *quota)
	if err != nil {
		fmt.Fprintln(os.Stderr, "seed campaign:", err)
		os.Exit(1)
	}
	fmt.Printf("campaign %s, %d candidates, %d actors, concurrency %d, %s\n", campaignID, *candidates, *actors, *concurrency, *duration)

	ctx, cancel := context.WithTimeout(context.Background(), *duration)
	defer cancel()
	var mu sync.Mutex
	var results []result
	var wg sync.WaitGroup
	start := time.Now()
	for w := range *concurrency {
		wg.Add(1)
		go func() {
			defer wg.Done()
			rng := rand.New(rand.NewPCG(uint64(w), uint64(time.Now().UnixNano())))
			local := make([]result, 0, 4096)
			n := 0
			for ctx.Err() == nil {
				actor := fmt.Sprintf("load-actor-%d", rng.IntN(*actors))
				cand := candidateIDs[rng.IntN(len(candidateIDs))]
				if *hot > 0 && rng.Float64() < *hot {
					cand = candidateIDs[0]
				}
				key := uuid.NewString()
				local = append(local, cast(client, *api, campaignID, cand, actor, key))
				n++
				if *retryEvery > 0 && n%*retryEvery == 0 {
					local = append(local, cast(client, *api, campaignID, cand, actor, key))
				}
			}
			mu.Lock()
			results = append(results, local...)
			mu.Unlock()
		}()
	}
	wg.Wait()
	report(results, time.Since(start))
	fmt.Printf("\nverify: go run ./cmd/voting-worker ranking-reconcile -campaign %s\n", campaignID)
}

func seed(client *http.Client, internal string, n, quota int) (uuid.UUID, []uuid.UUID, error) {
	id := uuid.New()
	cands := make([]map[string]any, n)
	ids := make([]uuid.UUID, n)
	for i := range n {
		ids[i] = uuid.New()
		cands[i] = map[string]any{"candidate_id": ids[i], "status": "ACTIVE"}
	}
	now := time.Now().UTC()
	body, _ := json.Marshal(map[string]any{
		"status": "ACTIVE", "starts_at": now.Add(-time.Minute), "ends_at": now.Add(24 * time.Hour),
		"timezone": "UTC", "snapshot_version": 1, "rule_set_version": 1,
		"rules":      map[string]any{"free_votes_per_period": quota, "quota_period": "DAY", "max_votes_per_request": 1, "free_vote_points": 1},
		"candidates": cands,
	})
	req, _ := http.NewRequest(http.MethodPut, internal+"/internal/v1/campaign-snapshots/"+id.String(), bytes.NewReader(body))
	res, err := client.Do(req)
	if err != nil {
		return id, nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(res.Body)
		return id, nil, fmt.Errorf("status %d: %s (is VOTEE_INTERNAL_API_ENABLED=true?)", res.StatusCode, b)
	}
	return id, ids, nil
}

func cast(client *http.Client, api string, campaign, candidate uuid.UUID, actor, key string) result {
	body := []byte(`{"candidate_id":"` + candidate.String() + `"}`)
	req, _ := http.NewRequest(http.MethodPost, api+"/v1/campaigns/"+campaign.String()+"/votes", bytes.NewReader(body))
	req.Header.Set("X-Actor-Id", actor)
	req.Header.Set("Idempotency-Key", key)
	t := time.Now()
	res, err := client.Do(req)
	r := result{latency: time.Since(t)}
	if err != nil {
		r.code = "TRANSPORT_ERROR"
		return r
	}
	defer res.Body.Close()
	r.status = res.StatusCode
	r.replayed = res.Header.Get("Idempotent-Replayed") == "true"
	if res.StatusCode >= 300 {
		var e struct {
			Error struct{ Code string } `json:"error"`
		}
		_ = json.NewDecoder(res.Body).Decode(&e)
		r.code = e.Error.Code
	} else {
		_, _ = io.Copy(io.Discard, res.Body)
		r.code = "ACCEPTED"
	}
	return r
}

func report(rs []result, elapsed time.Duration) {
	byCode := map[string]int{}
	replayed := 0
	lat := make([]time.Duration, 0, len(rs))
	for _, r := range rs {
		byCode[fmt.Sprintf("%d %s", r.status, r.code)]++
		if r.replayed {
			replayed++
		}
		lat = append(lat, r.latency)
	}
	slices.Sort(lat)
	pct := func(p float64) time.Duration {
		if len(lat) == 0 {
			return 0
		}
		return lat[min(len(lat)-1, int(float64(len(lat))*p))]
	}
	fmt.Printf("\nrequests  %d in %s (%.0f req/s)\n", len(rs), elapsed.Round(time.Millisecond), float64(len(rs))/elapsed.Seconds())
	fmt.Printf("latency   p50 %s  p95 %s  p99 %s  max %s\n", pct(.50), pct(.95), pct(.99), pct(1))
	fmt.Printf("replayed  %d\n", replayed)
	keys := make([]string, 0, len(byCode))
	for k := range byCode {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		fmt.Printf("  %-40s %d\n", k, byCode[k])
	}
}
