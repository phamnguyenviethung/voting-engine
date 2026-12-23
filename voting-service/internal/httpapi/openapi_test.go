package httpapi

import (
	"net/http"
	"regexp"
	"sort"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/pow"
	"gopkg.in/yaml.v3"
)

var pathParam = regexp.MustCompile(`\{[^}]+\}`)

type specOperation struct {
	method, path string
}

// documentedOperations lists the operations of openapi.yaml in a stable order.
func documentedOperations(t *testing.T) []specOperation {
	t.Helper()
	var doc struct {
		Paths map[string]map[string]yaml.Node `yaml:"paths"`
	}
	if err := yaml.Unmarshal(openAPISpec, &doc); err != nil {
		t.Fatalf("parse openapi.yaml: %v", err)
	}
	var ops []specOperation
	for path, item := range doc.Paths {
		for method := range item {
			switch method {
			case "get", "post", "put", "patch", "delete":
				ops = append(ops, specOperation{method: method, path: path})
			}
		}
	}
	if len(ops) == 0 {
		t.Fatal("openapi.yaml documents no operations")
	}
	sort.Slice(ops, func(i, j int) bool {
		if ops[i].path != ops[j].path {
			return ops[i].path < ops[j].path
		}
		return ops[i].method < ops[j].method
	})
	return ops
}

// TestEveryDocumentedOperationIsRouted catches documentation of routes that do not exist.
// The reverse (a route missing from the specification) is a review concern: ServeMux does not expose its patterns.
func TestEveryDocumentedOperationIsRouted(t *testing.T) {
	h := NewRouter(Deps{
		Auth:        testIssuer.Verifier(),
		Votes:       &fakeVotes{},
		Ranking:     &fakeRanking{},
		Final:       fakeFinal{},
		Quota:       &fakeQuota{},
		Audit:       fakeAudit{},
		Integrity:   fakeIntegrity{},
		Corrections: fakeCorrections{},
		Pow:         &PowGate{Issuer: pow.NewIssuer([]byte("spec"), 4, time.Minute)},
	})
	for _, op := range documentedOperations(t) {
		path := pathParam.ReplaceAllStringFunc(op.path, func(string) string { return uuid.NewString() })
		rec := do(t, h, strings.ToUpper(op.method), path, "{}", map[string]string{
			"Authorization":      bearer("actor-1"),
			HeaderIdempotencyKey: "spec-check",
		})
		if rec.Code == http.StatusNotFound || rec.Code == http.StatusMethodNotAllowed {
			t.Errorf("%s %s is documented but not routed (status %d)", strings.ToUpper(op.method), op.path, rec.Code)
		}
	}
}

func TestAPIDocsAreServedWithSwaggerUI(t *testing.T) {
	h := NewRouter(Deps{})

	spec := do(t, h, http.MethodGet, specPath, "", nil)
	if spec.Code != http.StatusOK {
		t.Fatalf("GET %s status = %d, want 200", specPath, spec.Code)
	}
	var doc struct {
		OpenAPI string `yaml:"openapi"`
	}
	if err := yaml.Unmarshal(spec.Body.Bytes(), &doc); err != nil {
		t.Fatalf("served specification is not YAML: %v", err)
	}
	if !strings.HasPrefix(doc.OpenAPI, "3.0.") {
		t.Errorf("openapi = %q, want 3.0.x (the bundled Swagger UI renders 3.0 only)", doc.OpenAPI)
	}

	ui := do(t, h, http.MethodGet, "/swagger-ui/index.html", "", nil)
	if ui.Code != http.StatusOK {
		t.Fatalf("GET /swagger-ui/index.html status = %d, want 200", ui.Code)
	}
	// html/template escapes the slashes of the URL inside the script, so match the file name only.
	if !strings.Contains(ui.Body.String(), "api-docs.yaml") {
		t.Errorf("Swagger UI does not load the specification from %s", specPath)
	}
}
