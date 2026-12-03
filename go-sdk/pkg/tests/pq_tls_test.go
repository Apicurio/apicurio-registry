package tests

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"net"
	"net/http"
	"net/url"
	"os"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	registryclientv3 "github.com/apicurio/apicurio-registry/go-sdk/v3/pkg/registryclient-v3"
	auth "github.com/microsoft/kiota-abstractions-go/authentication"
	kiotaHttp "github.com/microsoft/kiota-http-go"
)

// TestPostQuantumTls connects to a registry that only accepts the hybrid ML-KEM TLS group
// X25519MLKEM768 (see verify-sdk.yaml). Go 1.24+ offers that group by default, so the SDK
// needs no TLS configuration beyond trusting the server certificate.
func TestPostQuantumTls(t *testing.T) {
	registryUrl := os.Getenv("APICURIO_PQC_REGISTRY_URL")
	caFile := os.Getenv("APICURIO_PQC_CA_FILE")
	if registryUrl == "" || caFile == "" {
		t.Skip("APICURIO_PQC_REGISTRY_URL and APICURIO_PQC_CA_FILE not set")
	}

	caPem, err := os.ReadFile(caFile)
	require.NoError(t, err)
	roots := x509.NewCertPool()
	require.True(t, roots.AppendCertsFromPEM(caPem))

	httpClient := &http.Client{
		Timeout:   30 * time.Second,
		Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: roots}},
	}
	authProvider := auth.AnonymousAuthenticationProvider{}
	adapter, err := kiotaHttp.NewNetHttpRequestAdapterWithParseNodeFactoryAndSerializationWriterFactoryAndHttpClient(
		&authProvider, nil, nil, httpClient)
	require.NoError(t, err)
	adapter.SetBaseUrl(registryUrl)
	client := registryclientv3.NewApiClient(adapter)

	info, err := client.System().Info().Get(context.Background(), nil)
	require.NoError(t, err)
	assert.NotEmpty(t, *info.GetName())

	// The server must reject classical-only key exchange, otherwise the success above proves nothing.
	parsed, err := url.Parse(registryUrl)
	require.NoError(t, err)
	conn, err := tls.DialWithDialer(&net.Dialer{Timeout: 10 * time.Second}, "tcp", parsed.Host, &tls.Config{
		RootCAs:          roots,
		MinVersion:       tls.VersionTLS13,
		CurvePreferences: []tls.CurveID{tls.X25519, tls.CurveP256},
	})
	if conn != nil {
		conn.Close()
	}
	assert.Error(t, err)
}
