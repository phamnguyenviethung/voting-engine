# Voting Core: separate runtime targets (voting-api, voting-worker, voting-migrate) sharing one Go base.
FROM golang:1.27-trixie AS base
WORKDIR /src
COPY voting-service/go.mod voting-service/go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY voting-service ./

FROM base AS build-api
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 go build -trimpath -o /out/voting-api ./cmd/voting-api

FROM base AS build-worker
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 go build -trimpath -o /out/voting-worker ./cmd/voting-worker

FROM base AS build-migrate
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 go build -trimpath -o /out/voting-migrate ./cmd/voting-migrate

FROM alpine:3.23 AS runtime-base
RUN adduser -S -u 10001 votee
USER votee

FROM runtime-base AS voting-api
COPY --from=build-api /out/voting-api /usr/local/bin/voting-api
CMD ["voting-api"]

FROM runtime-base AS voting-worker
COPY --from=build-worker /out/voting-worker /usr/local/bin/voting-worker
CMD ["voting-worker"]

FROM runtime-base AS voting-migrate
COPY --from=build-migrate /out/voting-migrate /usr/local/bin/voting-migrate
CMD ["voting-migrate"]
