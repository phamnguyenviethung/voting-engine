// Package archtest enforces the dependency rules of Voting Core's layered structure
// (docs/adr/0013-layered-code-structure.md): the domain is pure, use cases depend only on the
// domain and event contracts, and adapters never depend on each other.
package archtest

import (
	"go/parser"
	"go/token"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

const module = "github.com/votee/voting-service/"

// imports returns the non-test imports of the package in dir (relative to the module root).
func imports(t *testing.T, dir string) map[string]bool {
	t.Helper()
	root := filepath.Join("..", "..", dir)
	entries, err := os.ReadDir(root)
	if err != nil {
		t.Fatal(err)
	}
	out := map[string]bool{}
	fset := token.NewFileSet()
	for _, e := range entries {
		name := e.Name()
		if e.IsDir() || !strings.HasSuffix(name, ".go") || strings.HasSuffix(name, "_test.go") {
			continue
		}
		f, err := parser.ParseFile(fset, filepath.Join(root, name), nil, parser.ImportsOnly)
		if err != nil {
			t.Fatal(err)
		}
		for _, imp := range f.Imports {
			path, _ := strconv.Unquote(imp.Path.Value)
			out[path] = true
		}
	}
	if len(out) == 0 {
		t.Fatalf("no imports found in %s; wrong path?", dir)
	}
	return out
}

func isInternal(path string) bool { return strings.HasPrefix(path, module+"internal/") }

func TestDomainIsPure(t *testing.T) {
	for path := range imports(t, "internal/voting") {
		if isInternal(path) || strings.Contains(path, "pgx") || strings.Contains(path, "kgo") ||
			strings.Contains(path, "redis") || path == "net/http" || path == "encoding/json" {
			t.Errorf("internal/voting must not import %s", path)
		}
	}
}

func TestUseCasesDependOnlyOnDomainAndContracts(t *testing.T) {
	allowed := map[string]bool{module + "internal/voting": true, module + "internal/events": true}
	for path := range imports(t, "internal/voting/app") {
		if isInternal(path) && !allowed[path] {
			t.Errorf("internal/voting/app must not import %s", path)
		}
		if strings.Contains(path, "pgx") || path == "net/http" {
			t.Errorf("internal/voting/app must not import infrastructure package %s", path)
		}
	}
}

func TestAdaptersDoNotDependOnEachOther(t *testing.T) {
	forbidden := map[string][]string{
		"internal/voting/pgstore":           {"internal/creditclient", "internal/httpapi", "internal/campaignsync", "internal/finalizer"},
		"internal/httpapi":                  {"internal/voting/pgstore", "internal/creditclient"},
		"internal/creditclient":             {"internal/voting/pgstore", "internal/httpapi", "internal/voting/app"},
		"internal/campaignsync":             {"internal/voting/pgstore"},
		"internal/integrity/integritystore": {"internal/voting/pgstore", "internal/httpapi"},
		"internal/integrity/ingest":         {"internal/voting/pgstore", "internal/httpapi", "internal/integrity/integritystore"},
		"internal/finalizer":                {"internal/voting/pgstore"},
	}
	for dir, deny := range forbidden {
		got := imports(t, dir)
		for _, d := range deny {
			if got[module+d] {
				t.Errorf("%s must not import %s", dir, d)
			}
		}
	}
}

// The integrity domain (ADR-0017) is plain Go like the voting domain: it may use the voting domain and the event
// contracts, never an adapter.
func TestIntegrityDomainIsPure(t *testing.T) {
	allowed := map[string]bool{module + "internal/voting": true}
	for path := range imports(t, "internal/integrity") {
		if (isInternal(path) && !allowed[path]) || strings.Contains(path, "pgx") || strings.Contains(path, "kgo") ||
			strings.Contains(path, "redis") || path == "net/http" {
			t.Errorf("internal/integrity must not import %s", path)
		}
	}
}
