package config_test

import (
	"testing"

	"github.com/votee/voting-service/internal/platform/config"
)

func TestTransportSecuritySettings(t *testing.T) {
	for _, tc := range []struct {
		name    string
		env     map[string]string
		wantErr bool
		check   func(config.Config) bool
	}{
		{"defaults are plain connections", nil, false, func(c config.Config) bool {
			return !c.RedisTLS && !c.KafkaTLS && c.KafkaSASLUsername == "" && c.RedisTLSConfig() == nil
		}},
		{"Redis TLS", map[string]string{"VOTEE_REDIS_TLS": "true"}, false, func(c config.Config) bool {
			return c.RedisTLS && c.RedisTLSConfig() != nil
		}},
		{"Kafka TLS with SCRAM", map[string]string{"VOTEE_KAFKA_TLS": "true", "VOTEE_KAFKA_SASL_USERNAME": "u", "VOTEE_KAFKA_SASL_PASSWORD": "p"}, false, func(c config.Config) bool {
			return c.KafkaTLS && c.KafkaSASLUsername == "u" && c.KafkaSASLPassword == "p"
		}},
		{"SASL user without password", map[string]string{"VOTEE_KAFKA_TLS": "true", "VOTEE_KAFKA_SASL_USERNAME": "u"}, true, nil},
		{"SASL password without TLS", map[string]string{"VOTEE_KAFKA_SASL_USERNAME": "u", "VOTEE_KAFKA_SASL_PASSWORD": "p"}, true, nil},
		{"invalid boolean", map[string]string{"VOTEE_REDIS_TLS": "maybe"}, true, nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			for k, v := range tc.env {
				t.Setenv(k, v)
			}
			cfg, err := config.Load()
			if tc.wantErr {
				if err == nil {
					t.Fatal("want an error")
				}
				return
			}
			if err != nil || !tc.check(cfg) {
				t.Fatalf("config %+v err %v", cfg, err)
			}
		})
	}
}
