package httpapi

import (
	_ "embed"
	"net/http"

	httpSwagger "github.com/swaggo/http-swagger/v2"
)

// openAPISpec is the OpenAPI description of the public API (openapi.yaml, maintained by hand).
//
//go:embed openapi.yaml
var openAPISpec []byte

// specPath is where the specification is served. Spring services serve their specification at the same path.
const specPath = "/v3/api-docs.yaml"

// registerAPIDocs serves the specification and Swagger UI. The UI assets are embedded, so the page
// needs no external CDN. The embedded Swagger UI renders OpenAPI 3.0 only, which is why openapi.yaml is 3.0.3.
func registerAPIDocs(mux *http.ServeMux) {
	mux.HandleFunc("GET "+specPath, func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/yaml")
		_, _ = w.Write(openAPISpec)
	})
	mux.Handle("GET /swagger-ui/", httpSwagger.Handler(httpSwagger.URL(specPath)))
}
