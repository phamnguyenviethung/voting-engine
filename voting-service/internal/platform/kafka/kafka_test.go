package kafka_test

import (
	"testing"

	"github.com/votee/voting-service/internal/platform/kafka"
)

func TestSecurityOptions(t *testing.T) {
	for _, tc := range []struct {
		name string
		sec  kafka.Security
		want int
	}{
		{"plain connection", kafka.Security{}, 0},
		{"TLS only", kafka.Security{TLS: true}, 1},
		{"TLS and SCRAM", kafka.Security{TLS: true, Username: "votee", Password: "secret"}, 2},
	} {
		if got := len(tc.sec.Opts()); got != tc.want {
			t.Errorf("%s: %d options, want %d", tc.name, got, tc.want)
		}
	}
}

// A client with TLS and SCRAM options is built without contacting a broker, so a malformed option fails here.
func TestNewClientAcceptsSecuritySettings(t *testing.T) {
	client, err := kafka.NewClient([]string{"localhost:9094"}, kafka.Security{TLS: true, Username: "votee", Password: "secret"})
	if err != nil {
		t.Fatal(err)
	}
	client.Close()
}
