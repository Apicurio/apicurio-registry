import { readFileSync } from "node:fs";
import { connect } from "node:tls";
import { expect, test } from "vitest";
import { RegistryClientFactory } from "../lib/sdk/index.js";

// Connects to a registry that only accepts the hybrid ML-KEM TLS group X25519MLKEM768
// (see verify-sdk.yaml). Node.js offers that group by default when built with OpenSSL 3.5+.
// The CA must be trusted through NODE_EXTRA_CA_CERTS, which fetch reads at startup.
const registryUrl = process.env.APICURIO_PQC_REGISTRY_URL;
const caFile = process.env.APICURIO_PQC_CA_FILE;

test.skipIf(!registryUrl || !caFile)("post-quantum TLS key exchange", async () => {
    const client = RegistryClientFactory.createRegistryClient(registryUrl!);
    const info = await client.system.info.get();
    expect(info?.name).toBeTruthy();

    // The server must reject classical-only key exchange, otherwise the success above proves nothing.
    const { hostname, port } = new URL(registryUrl!);
    const classicalHandshake = new Promise<void>((resolve, reject) => {
        const socket = connect({
            host: hostname,
            port: Number(port),
            ca: readFileSync(caFile!),
            minVersion: "TLSv1.3",
            ecdhCurve: "X25519:P-256",
        }, () => {
            socket.end();
            resolve();
        });
        socket.on("error", reject);
    });
    await expect(classicalHandshake).rejects.toThrow();
});
