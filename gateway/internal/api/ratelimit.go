package api

import (
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

type bucket struct {
	tokens     float64
	lastRefill time.Time
	badTokens  int
	lockedUntil time.Time
}

type RateLimiter struct {
	mu              sync.Mutex
	buckets         map[string]*bucket
	ratePerSec      float64
	burst           float64
	maxBadTokens    int
	lockoutDuration time.Duration
	globalBadCount  int
	globalLockUntil time.Time
}

func NewRateLimiter(requestsPerMinute int, burst int, maxBadTokens int, lockout time.Duration) *RateLimiter {
	return &RateLimiter{
		buckets:         make(map[string]*bucket),
		ratePerSec:      float64(requestsPerMinute) / 60.0,
		burst:           float64(burst),
		maxBadTokens:    maxBadTokens,
		lockoutDuration: lockout,
	}
}

func (rl *RateLimiter) Allow(ip string, now time.Time) (bool, time.Duration) {
	rl.mu.Lock()
	defer rl.mu.Unlock()

	if now.Before(rl.globalLockUntil) {
		return false, rl.globalLockUntil.Sub(now)
	}

	b, ok := rl.buckets[ip]
	if !ok {
		b = &bucket{
			tokens:     rl.burst,
			lastRefill: now,
		}
		rl.buckets[ip] = b
	}

	if now.Before(b.lockedUntil) {
		return false, b.lockedUntil.Sub(now)
	}

	elapsed := now.Sub(b.lastRefill).Seconds()
	if elapsed > 0 {
		b.tokens += elapsed * rl.ratePerSec
		if b.tokens > rl.burst {
			b.tokens = rl.burst
		}
		b.lastRefill = now
	}

	if b.tokens < 1.0 {
		waitSec := (1.0 - b.tokens) / rl.ratePerSec
		return false, time.Duration(waitSec * float64(time.Second))
	}

	b.tokens -= 1.0
	return true, 0
}

func (rl *RateLimiter) RecordBadToken(ip string, now time.Time) {
	rl.mu.Lock()
	defer rl.mu.Unlock()

	b, ok := rl.buckets[ip]
	if !ok {
		b = &bucket{tokens: rl.burst, lastRefill: now}
		rl.buckets[ip] = b
	}
	b.badTokens++
	if b.badTokens >= rl.maxBadTokens {
		b.lockedUntil = now.Add(rl.lockoutDuration)
		b.badTokens = 0
	}

	rl.globalBadCount++
	if rl.globalBadCount >= rl.maxBadTokens*3 {
		rl.globalLockUntil = now.Add(rl.lockoutDuration)
		rl.globalBadCount = 0
	}
}

func (rl *RateLimiter) ResetBadTokens(ip string) {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	if b, ok := rl.buckets[ip]; ok {
		b.badTokens = 0
	}
	rl.globalBadCount = 0
}

func ExtractClientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(strings.TrimSpace(r.RemoteAddr))
	if err != nil {
		return strings.TrimSpace(r.RemoteAddr)
	}
	return host
}
