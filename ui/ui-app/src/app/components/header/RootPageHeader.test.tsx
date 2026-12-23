// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, render, screen } from "@testing-library/react";

const { access } = vi.hoisted(() => {
    // useConfigService.ts reads this global at module load time (normally injected by the app's
    // config.js in a real browser).
    const registryConfig = { artifacts: { url: "http://localhost:8080/apis/registry/v3/" } };
    (globalThis as any).ApicurioRegistryConfig = registryConfig;
    (globalThis as any).window.ApicurioRegistryConfig = registryConfig;
    return { access: { agents: true, admin: true } };
});

vi.mock("@services/useAppNavigation.ts", () => ({
    useAppNavigation: () => ({ navigateTo: vi.fn(), createLink: (path: string) => path })
}));

vi.mock("@services/useConfigService.ts", async (importOriginal) => ({
    ...(await importOriginal<any>()),
    useConfigService: () => ({
        featureDraftMutability: () => false,
        featureAgents: () => access.agents,
        featureRoleManagement: () => false,
        featureSettings: () => false
    })
}));

vi.mock("@services/useUserService.ts", async (importOriginal) => ({
    ...(await importOriginal<any>()),
    useUserService: () => ({
        isUserAdmin: () => access.admin,
        isUserDeveloper: () => access.admin
    })
}));

import { RootPageHeader } from "./RootPageHeader";
import { DASHBOARD_PAGE_IDX } from "@app/pages";

const renderHeader = (agents: boolean, admin: boolean): void => {
    access.agents = agents;
    access.admin = admin;
    render(<RootPageHeader tabKey={DASHBOARD_PAGE_IDX} />);
};

afterEach(() => {
    cleanup();
});

describe("RootPageHeader Remote registries tab", () => {
    it("is shown to an admin when the Agents feature is on", () => {
        renderHeader(true, true);

        expect(screen.getByTestId("agents-tab")).toBeInTheDocument();
        expect(screen.getByTestId("peers-tab")).toHaveTextContent("Remote registries");
    });

    it("is not shown when the Agents feature is off, since federation only covers agent search", () => {
        renderHeader(false, true);

        expect(screen.queryByTestId("agents-tab")).not.toBeInTheDocument();
        expect(screen.queryByTestId("peers-tab")).not.toBeInTheDocument();
        expect(screen.getByTestId("rules-tab")).toBeInTheDocument();
    });

    it("is not shown to a user who is not an admin", () => {
        renderHeader(true, false);

        expect(screen.getByTestId("agents-tab")).toBeInTheDocument();
        expect(screen.queryByTestId("peers-tab")).not.toBeInTheDocument();
    });
});
