# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM golang:1.23-alpine AS builder
ARG TARGETOS=linux
ARG TARGETARCH

WORKDIR /src
COPY go.mod ./
COPY cmd ./cmd
COPY internal ./internal

RUN CGO_ENABLED=0 GOOS=${TARGETOS} GOARCH=${TARGETARCH} \
    go build -trimpath -ldflags="-s -w" -o /out/homelink-relay ./cmd/homelink-relay

FROM alpine:3.21

RUN apk add --no-cache \
    ca-certificates \
    iproute2 \
    iptables \
    nftables \
    wireguard-go \
    wireguard-tools

COPY --from=builder /out/homelink-relay /usr/local/bin/homelink-relay
COPY config.example.json /etc/homelink-relay/config.json

RUN mkdir -p /var/lib/homelink-relay && chmod 700 /var/lib/homelink-relay

EXPOSE 51820/udp
EXPOSE 51821/udp

ENTRYPOINT ["/usr/local/bin/homelink-relay"]
CMD ["serve", "--config", "/etc/homelink-relay/config.json"]
