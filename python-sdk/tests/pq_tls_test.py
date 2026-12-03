import os
import socket
import ssl
from urllib.parse import urlparse

import httpx
import pytest
from kiota_abstractions.authentication.anonymous_authentication_provider import (
    AnonymousAuthenticationProvider,
)
from kiota_http.httpx_request_adapter import HttpxRequestAdapter

from apicurioregistrysdk.client.registry_client import RegistryClient

# Connects to a registry that only accepts the hybrid ML-KEM TLS group X25519MLKEM768
# (see verify-sdk.yaml). Python's ssl module offers that group by default when it is
# linked against OpenSSL 3.5+.
REGISTRY_URL = os.environ.get("APICURIO_PQC_REGISTRY_URL")
CA_FILE = os.environ.get("APICURIO_PQC_CA_FILE")


@pytest.mark.skipif(
    not REGISTRY_URL or not CA_FILE,
    reason="APICURIO_PQC_REGISTRY_URL and APICURIO_PQC_CA_FILE not set",
)
@pytest.mark.skipif(
    ssl.OPENSSL_VERSION_INFO < (3, 5),
    reason=f"{ssl.OPENSSL_VERSION} does not support ML-KEM; OpenSSL 3.5+ is required",
)
async def test_post_quantum_tls_key_exchange():
    ssl_context = ssl.create_default_context(cafile=CA_FILE)
    async with httpx.AsyncClient(verify=ssl_context) as http_client:
        request_adapter = HttpxRequestAdapter(
            AnonymousAuthenticationProvider(), http_client=http_client
        )
        request_adapter.base_url = REGISTRY_URL
        client = RegistryClient(request_adapter)

        info = await client.system.info.get()

    assert info.name


@pytest.mark.skipif(
    not REGISTRY_URL or not CA_FILE,
    reason="APICURIO_PQC_REGISTRY_URL and APICURIO_PQC_CA_FILE not set",
)
@pytest.mark.skipif(
    not hasattr(ssl.SSLContext, "set_groups"),
    reason="SSLContext.set_groups requires Python 3.15+",
)
def test_classical_only_key_exchange_is_rejected():
    # Without this, the hybrid test above would also pass against a server that accepts classical groups.
    ssl_context = ssl.create_default_context(cafile=CA_FILE)
    ssl_context.minimum_version = ssl.TLSVersion.TLSv1_3
    ssl_context.set_groups("X25519:P-256")
    url = urlparse(REGISTRY_URL)

    with pytest.raises(ssl.SSLError):
        with socket.create_connection((url.hostname, url.port), timeout=10) as sock:
            with ssl_context.wrap_socket(sock, server_hostname=url.hostname):
                pass
