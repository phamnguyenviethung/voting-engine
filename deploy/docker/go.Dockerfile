# Voting Core: voting-api, voting-worker (one subcommand per worker) and voting-migrate in one image.
FROM golang:1.27-trixie AS build
WORKDIR /src
COPY voting-service/go.mod voting-service/go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY voting-service ./
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 go build -trimpath -o /out/ ./cmd/voting-api ./cmd/voting-worker ./cmd/voting-migrate

FROM alpine:3.23
RUN adduser -S -u 10001 votee
COPY --from=build /out/ /usr/local/bin/
USER votee
CMD ["voting-api"]
