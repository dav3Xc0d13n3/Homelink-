# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM golang:1.23-alpine AS builder
ARG TARGETOS=linux
ARG TARGETARCH

WORKDIR /src
COPY go.mod ./
COPY cmd ./cmd
COPY internal ./internal

RUN go mod tidy && \
    CGO_ENABLED=0 GOOS=${TARGETOS} GOARCH=${TARGETARCH} \
    go build -trimpath -ldflags="-s -w" -o /out/homelink-gateway ./cmd/homelink-gateway

FROM alpine:3.21

RUN apk add --no-cache \
    ca-certificates \
    iproute2 \
    iptables \
    wireguard-go \
    wireguard-tools

COPY --from=builder /out/homelink-gateway /usr/local/bin/homelink-gateway
COPY config.example.json /etc/homelink/config.json

RUN mkdir -p /var/lib/homelink && chmod 700 /var/lib/homelink

EXPOSE 51820/udp

ENTRYPOINT ["/usr/local/bin/homelink-gateway"]
CMD ["serve", "--config", "/etc/homelink/config.json"]
