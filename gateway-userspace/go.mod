module github.com/homelink/gateway-userspace

go 1.23

require (
	github.com/homelink/gateway v0.0.0
	github.com/skip2/go-qrcode v0.0.0-20200617195104-da1b6568686e
	golang.zx2c4.com/wireguard v0.0.0-20231211153847-12269c276173
	gvisor.dev/gvisor v0.0.0-20231026191807-1bb6732920ad
)

replace github.com/homelink/gateway => ../gateway
