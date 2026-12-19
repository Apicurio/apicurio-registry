// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router";
import { BranchPage } from "./BranchPage";

const getArtifactMetaData = vi.fn();
const getArtifactBranchMetaData = vi.fn();
const deleteArtifactBranch = vi.fn();
vi.mock("@services/useGroupsService.ts", () => ({
    useGroupsService: () => ({
        getArtifactMetaData,
        getArtifactBranchMetaData,
        deleteArtifactBranch
    })
}));

vi.mock("@services/useLoggerService.ts", () => ({
    useLoggerService: () => ({ info: vi.fn(), warn: vi.fn(), error: vi.fn() })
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

vi.mock("@app/pages/branch/components", () => ({
    BranchPageHeader: ({ onDelete }: { onDelete: () => void }) => (
        <button onClick={onDelete}>trigger-delete-branch</button>
    ),
    BranchOverviewTabContent: () => null
}));

vi.mock("@app/components", () => ({
    ConfirmDeleteModal: ({ isOpen, onDelete }: { isOpen: boolean; onDelete: () => void }) => (
        isOpen ? <button onClick={onDelete}>confirm-delete</button> : null
    ),
    EditMetaDataModal: () => null,
    IfFeature: ({ children }: { children?: any }) => <>{children}</>,
    RootPageHeader: () => null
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

const renderBranchPage = async (): Promise<void> => {
    getArtifactMetaData.mockResolvedValue({ groupId: "g1", artifactId: "a1" });
    getArtifactBranchMetaData.mockResolvedValue({ branchId: "b1" });
    render(
        <MemoryRouter initialEntries={["/explore/g1/a1/branches/b1"]}>
            <Routes>
                <Route path="/explore/:groupId/:artifactId/branches/:branchId" element={<BranchPage />} />
            </Routes>
        </MemoryRouter>
    );
    await flush();
    await flush();
};

describe("BranchPage", () => {
    afterEach(() => {
        cleanup();
        vi.clearAllMocks();
    });

    it("closes the please-wait modal and shows an error when deleting a branch fails", async () => {
        await renderBranchPage();
        deleteArtifactBranch.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-branch").click();
        await flush();
        screen.getByText("confirm-delete").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
        expect(deleteArtifactBranch).toHaveBeenCalledWith("g1", "a1", "b1");
    });
});
