// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router";
import { ArtifactPage } from "./ArtifactPage";

const getArtifactMetaData = vi.fn();
const getArtifactRules = vi.fn();
const deleteArtifact = vi.fn();
const deleteArtifactVersion = vi.fn();
const deleteArtifactBranch = vi.fn();
vi.mock("@services/useGroupsService.ts", () => ({
    useGroupsService: () => ({
        getArtifactMetaData,
        getArtifactRules,
        deleteArtifact,
        deleteArtifactVersion,
        deleteArtifactBranch
    })
}));

vi.mock("@services/useSearchService.ts", () => ({
    useSearchService: () => ({ artifactPermissions: () => Promise.resolve(undefined) })
}));

vi.mock("@services/useLoggerService.ts", () => ({
    useLoggerService: () => ({ info: vi.fn(), debug: vi.fn(), warn: vi.fn(), error: vi.fn() })
}));

vi.mock("@services/useAppNavigation.ts", () => ({
    useAppNavigation: () => ({ createLink: (path: string) => path, navigateTo: vi.fn() })
}));

vi.mock("@services/useUserService.ts", () => ({
    useUserService: () => ({ updateCurrentUser: () => Promise.resolve({}) })
}));

vi.mock("@app/pages", async () => ({
    EXPLORE_PAGE_IDX: 0,
    PageDataLoader: (await import("@app/pages/PageDataLoader.tsx")).PageDataLoader,
    PageErrorHandler: ({ children }: { children?: ReactNode }) => <>{children}</>,
    toPageError: (await import("@app/pages/toPageError.ts")).toPageError
}));

vi.mock("@app/pages/artifact/components", () => ({
    ArtifactPageHeader: ({ onDeleteArtifact }: { onDeleteArtifact: () => void }) => (
        <button onClick={onDeleteArtifact}>trigger-delete-artifact</button>
    ),
    ArtifactOverviewTabContent: ({ onDeleteVersion }: { onDeleteVersion: (v: any, cb?: () => void) => void }) => (
        <button onClick={() => onDeleteVersion({ version: "1.0" })}>trigger-delete-version</button>
    ),
    ArtifactBranchesTabContent: ({ onDeleteBranch }: { onDeleteBranch: (b: any, cb?: () => void) => void }) => (
        <button onClick={() => onDeleteBranch({ branchId: "b1" })}>trigger-delete-branch</button>
    ),
    ArtifactContractTabContent: () => null,
    ArtifactRulesTabContent: () => null
}));

vi.mock("@app/pages/artifact/components/tabs/ArtifactUsageTabContent.tsx", () => ({
    ArtifactUsageTabContent: () => null
}));

vi.mock("@app/components", () => ({
    ChangeOwnerModal: () => null,
    ConfirmDeleteModal: ({ isOpen, onDelete, title }: { isOpen: boolean; onDelete: () => void; title: string }) => (
        isOpen ? <button onClick={onDelete}>{`confirm-${title}`}</button> : null
    ),
    CreateBranchModal: () => null,
    CreateVersionModal: () => null,
    EditMetaDataModal: () => null,
    ImportMcpToolsModal: () => null,
    IfFeature: ({ children }: { children?: any }) => <>{children}</>,
    InvalidContentModal: () => null,
    RootPageHeader: () => null
}));

vi.mock("@app/components/modals/AddVersionToBranchModal.tsx", () => ({
    AddVersionToBranchModal: () => null
}));

vi.mock("@apitomy/common-ui-components", () => ({
    PleaseWaitModal: ({ isOpen, message }: { isOpen: boolean; message: string }) => (
        <div data-testid="please-wait" data-open={isOpen}>{message}</div>
    )
}));

const flush = async (): Promise<void> => {
    await act(async () => {
        await new Promise((r) => setTimeout(r, 0));
    });
};

const renderArtifactPage = async (path: string = "/explore/g1/a1"): Promise<void> => {
    getArtifactMetaData.mockResolvedValue({ groupId: "g1", artifactId: "a1" });
    getArtifactRules.mockResolvedValue([]);
    render(
        <MemoryRouter initialEntries={[path]}>
            <Routes>
                <Route path="/explore/:groupId/:artifactId" element={<ArtifactPage />} />
                <Route path="/explore/:groupId/:artifactId/branches" element={<ArtifactPage />} />
            </Routes>
        </MemoryRouter>
    );
    await flush();
    await flush();
};

describe("ArtifactPage", () => {
    afterEach(() => {
        cleanup();
        vi.clearAllMocks();
    });

    it("closes the please-wait modal and shows an error when deleting an artifact fails", async () => {
        await renderArtifactPage();
        deleteArtifact.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-artifact").click();
        await flush();
        screen.getByText("confirm-Delete Artifact").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
    });

    it("closes the please-wait modal and shows an error when deleting a version fails", async () => {
        await renderArtifactPage();
        deleteArtifactVersion.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-version").click();
        await flush();
        screen.getByText("confirm-Delete Version").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
        expect(deleteArtifactVersion).toHaveBeenCalledWith("g1", "a1", "1.0");
    });

    it("closes the please-wait modal and shows an error when deleting a branch fails", async () => {
        await renderArtifactPage("/explore/g1/a1/branches");
        deleteArtifactBranch.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-branch").click();
        await flush();
        screen.getByText("confirm-Delete Branch").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
        expect(deleteArtifactBranch).toHaveBeenCalledWith("g1", "a1", "b1");
    });
});
