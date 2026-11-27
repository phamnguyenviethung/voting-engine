// Command voting-load generates concurrent vote traffic against voting-api and reports throughput,
// latency percentiles and outcomes. It seeds its own campaign through the development snapshot
// endpoint (VOTEE_INTERNAL_API_ENABLED=true on voting-api). Each actor is a verified account
// registered through identity-service (with verification codes read from Mailpit).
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
	"net/url"
	"os"
	"slices"
	"sort"
	"strings"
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
	identity := flag.String("identity", "http://127.0.0.1:8083", "identity-service URL (account registration and login)")
	mailpit := flag.String("mailpit", "http://127.0.0.1:18025", "Mailpit HTTP API URL (email verification codes)")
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
	tokens, err := accountTokens(client, *identity, *mailpit, *actors, *concurrency)
	if err != nil {
		fmt.Fprintln(os.Stderr, "issue account tokens:", err)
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
				token := tokens[rng.IntN(len(tokens))]
				cand := candidateIDs[rng.IntN(len(candidateIDs))]
				if *hot > 0 && rng.Float64() < *hot {
					cand = candidateIDs[0]
				}
				key := uuid.NewString()
				local = append(local, cast(client, *api, campaignID, cand, token, key))
				n++
				if *retryEvery > 0 && n%*retryEvery == 0 {
					local = append(local, cast(client, *api, campaignID, cand, token, key))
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

// accountTokens registers and verifies n accounts against identity-service and returns their access tokens
// (access tokens live 15 minutes by default, longer than any run). Each token is one actor.
func accountTokens(client *http.Client, identity, mailpit string, n, concurrency int) ([]string, error) {
	tokens := make([]string, n)
	errs := make(chan error, n)
	sem := make(chan struct{}, concurrency)
	var wg sync.WaitGroup
	for i := range n {
		wg.Add(1)
		sem <- struct{}{}
		go func() {
			defer wg.Done()
			defer func() { <-sem }()
			tok, err := createAccountToken(client, identity, mailpit)
			if err != nil {
				errs <- err
				return
			}
			tokens[i] = tok
		}()
	}
	wg.Wait()
	close(errs)
	if err := <-errs; err != nil {
		return nil, err
	}
	return tokens, nil
}

func createAccountToken(client *http.Client, identity, mailpit string) (string, error) {
	email := "load-" + uuid.NewString() + "@example.com"
	password := "load-password-" + uuid.NewString()[:8]
	if status, body, err := postJSON(client, identity+"/v1/accounts", map[string]string{"email": email, "password": password}); err != nil || status != http.StatusCreated {
		return "", fmt.Errorf("register %s: status=%d err=%v body=%s", email, status, err, body)
	}
	code, err := mailedCode(client, mailpit, email)
	if err != nil {
		return "", err
	}
	if status, body, err := postJSON(client, identity+"/v1/accounts/email-verification", map[string]string{"email": email, "code": code}); err != nil || status != http.StatusNoContent {
		return "", fmt.Errorf("verify %s: status=%d err=%v body=%s", email, status, err, body)
	}
	status, body, err := postJSON(client, identity+"/v1/auth/login", map[string]string{"email": email, "password": password})
	if err != nil || status != http.StatusOK {
		return "", fmt.Errorf("login %s: status=%d err=%v body=%s", email, status, err, body)
	}
	var out struct {
		AccessToken string `json:"access_token"`
	}
	if json.Unmarshal(body, &out) != nil || out.AccessToken == "" {
		return "", fmt.Errorf("login %s: missing access_token", email)
	}
	return out.AccessToken, nil
}

func postJSON(client *http.Client, target string, payload any) (int, []byte, error) {
	b, _ := json.Marshal(payload)
	res, err := client.Post(target, "application/json", bytes.NewReader(b))
	if err != nil {
		return 0, nil, err
	}
	defer res.Body.Close()
	body, _ := io.ReadAll(res.Body)
	return res.StatusCode, body, nil
}

func mailedCode(client *http.Client, mailpit, email string) (string, error) {
	deadline := time.Now().Add(15 * time.Second)
	searchURL := mailpit + "/api/v1/search?query=" + url.QueryEscape(`to:"`+email+`"`)
	for time.Now().Before(deadline) {
		res, err := client.Get(searchURL)
		if err == nil {
			var out struct {
				Messages []struct {
					Subject string `json:"Subject"`
				} `json:"messages"`
			}
			err = json.NewDecoder(res.Body).Decode(&out)
			res.Body.Close()
			if res.StatusCode == http.StatusOK && err == nil && len(out.Messages) > 0 {
				subj := out.Messages[0].Subject
				code := subj[strings.LastIndex(subj, " ")+1:]
				if len(code) == 6 {
					return code, nil
				}
			}
		}
		time.Sleep(100 * time.Millisecond)
	}
	return "", fmt.Errorf("timed out waiting for verification mail for %s", email)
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
	req.Header.Set("X-Votee-Internal-Token", os.Getenv("VOTEE_INTERNAL_TOKEN"))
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

func cast(client *http.Client, api string, campaign, candidate uuid.UUID, token, key string) result {
	body := []byte(`{"candidate_id":"` + candidate.String() + `"}`)
	req, _ := http.NewRequest(http.MethodPost, api+"/v1/campaigns/"+campaign.String()+"/votes", bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+token)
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
