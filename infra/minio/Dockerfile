# Use the official MinIO RELEASE.2025-10-15T17-29-55Z sources.
# BuildKit skips compilation when a prebuilt image is supplied.
ARG MINIO_IMAGE=from-source
FROM golang:1.25-bookworm AS compiler
RUN CGO_ENABLED=0 go install -trimpath -ldflags="-s -w" github.com/minio/minio@v0.0.0-20251015172955-9e49d5e7a648

FROM debian:bookworm-slim AS from-source
COPY --from=compiler /go/bin/minio /usr/local/bin/minio
COPY --from=compiler /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/
ENTRYPOINT ["/usr/local/bin/minio"]

FROM ${MINIO_IMAGE} AS runtime
