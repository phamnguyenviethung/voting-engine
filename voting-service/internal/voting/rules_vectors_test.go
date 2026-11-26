package voting

import (
	"encoding/json"
	"os"
	"slices"
	"strings"
	"testing"
)

// The vectors in contracts/rules are shared with campaign-service, whose Rules.violations must flag the same fields.
// A rule that one side accepts and the other rejects would make campaign-service publish a snapshot that Voting Core
// refuses (ADR-0005).
func TestRulesValidationVectors(t *testing.T) {
	raw, err := os.ReadFile("../../../contracts/rules/rules-validation.json")
	if err != nil {
		t.Fatal(err)
	}
	var doc struct {
		Vectors []struct {
			Name          string          `json:"name"`
			Rules         json.RawMessage `json:"rules"`
			InvalidFields []string        `json:"invalid_fields"`
		} `json:"vectors"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if len(doc.Vectors) == 0 {
		t.Fatal("no vectors")
	}
	for _, v := range doc.Vectors {
		t.Run(v.Name, func(t *testing.T) {
			var rules Rules
			if err := json.Unmarshal(v.Rules, &rules); err != nil {
				t.Fatal(err)
			}
			var got []string
			if err := rules.Validate(); err != nil {
				for _, e := range err.(interface{ Unwrap() []error }).Unwrap() {
					got = append(got, strings.Fields(e.Error())[0])
				}
			}
			slices.Sort(got)
			want := v.InvalidFields
			if want == nil {
				want = []string{}
			}
			if got == nil {
				got = []string{}
			}
			if !slices.Equal(got, want) {
				t.Fatalf("invalid fields %v, want %v", got, want)
			}
		})
	}
}
