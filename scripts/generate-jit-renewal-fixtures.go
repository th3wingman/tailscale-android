// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

//go:build ignore

// Generates public-only synthetic X.509 vectors for JitRenewalTest. Private keys
// exist only in memory; no credentials, server responses or private PEM are saved.
// Run with the installed Go toolchain in GOPATH mode; no modules or network needed.
package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"math/big"
	"os"
	"time"
)

func main() {
	if len(os.Args) != 2 {
		panic("usage: generate-jit-renewal-fixtures <public-fixtures.json>")
	}
	const at int64 = 1_900_000_000
	const day int64 = 86_400
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	must(err)
	other, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	must(err)
	vectors := map[string]string{}
	issue := func(name string, public *ecdsa.PublicKey, start, end int64, clientAuth bool) {
		serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
		must(err)
		leaf := &x509.Certificate{
			SerialNumber: serial, Subject: pkix.Name{CommonName: "Synthetic renewal test"},
			NotBefore: time.Unix(start, 0), NotAfter: time.Unix(end, 0),
			KeyUsage: x509.KeyUsageDigitalSignature, BasicConstraintsValid: true,
		}
		if clientAuth {
			leaf.ExtKeyUsage = []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}
		} else {
			leaf.ExtKeyUsage = []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}
		}
		// Like the service, use a fresh throwaway issuer, not the transport key.
		signer, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		must(err)
		issuer := &x509.Certificate{Subject: pkix.Name{CommonName: "Synthetic issuer"}}
		der, err := x509.CreateCertificate(rand.Reader, leaf, issuer, public, signer)
		must(err)
		parsed, err := x509.ParseCertificate(der)
		must(err)
		if parsed.NotAfter.Unix() != end || !parsed.PublicKey.(*ecdsa.PublicKey).Equal(public) {
			panic("invalid generated fixture")
		}
		vectors[name] = base64.RawURLEncoding.EncodeToString(der)
	}
	issue("legacy", &key.PublicKey, at-180, at+day, true)
	issue("renewed", &key.PublicKey, at-180, at+90*day, true)
	issue("wrong_key", &other.PublicKey, at-180, at+90*day, true)
	issue("expired", &key.PublicKey, at-2*day, at-1, true)
	issue("future", &key.PublicKey, at+60, at+90*day, true)
	issue("server_only", &key.PublicKey, at-180, at+90*day, false)
	data, err := json.MarshalIndent(vectors, "", "  ")
	must(err)
	must(os.WriteFile(os.Args[1], append(data, '\n'), 0644))
	fmt.Printf("Generated and parsed %d public-only synthetic certificate vectors\n", len(vectors))
}

func must(err error) {
	if err != nil {
		panic(err)
	}
}
