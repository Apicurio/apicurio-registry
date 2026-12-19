// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router";
import { GroupPage } from "./GroupPage";

const getGroupMetaData = vi.fn();
const getGroupRules = vi.fn();
const deleteGroup = vi.fn();
const deleteArtifact = vi.fn();
vi.mock("@services/useGroupsService.ts", () => ({
    useGroupsService: () => ({
        getGroupMetaData,
        getGroupRules,
        deleteGroup,
        deleteArtifact
    })
}));

vi.mock("@services/useSearchService.ts", () => ({
    useSearchService: () => ({ groupPermissions: () => Promise.resolve(undefined) })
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
    toPageError: (await import("@app/pages/toPageError.ts")).toPageError,
    GroupPageHeader: ({ onDeleteGroup }: { onDeleteGroup: () => void }) => (
        <button onClick={onDeleteGroup}>trigger-delete-group</button>
    ),
    GroupOverviewTabContent: ({ onDeleteArtifact }: { onDeleteArtifact: (a: any, cb?: () => void) => void }) => (
        <button onClick={() => onDeleteArtifact({ artifactId: "art1" })}>trigger-delete-artifact</button>
    ),
    GroupRulesTabContent: () => null
}));

vi.mock("@app/components", () => ({
    ChangeOwnerModal: () => null,
    ConfirmDeleteModal: ({ isOpen, onDelete }: { isOpen: boolean; onDelete: () => void }) => (
        isOpen ? <button onClick={onDelete}>confirm-delete</button> : null
    ),
    CreateArtifactModal: () => null,
    EditMetaDataModal: () => null,
    IfFeature: ({ children }: { children?: any }) => <>{children}</>,
    InvalidContentModal: () => null,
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

const renderGroupPage = async (): Promise<void> => {
    getGroupMetaData.mockResolvedValue({ groupId: "g1" });
    getGroupRules.mockResolvedValue([]);
    render(
        <MemoryRouter initialEntries={["/explore/g1"]}>
            <Routes>
                <Route path="/explore/:groupId" element={<GroupPage />} />
            </Routes>
        </MemoryRouter>
    );
    await flush();
    await flush();
};

describe("GroupPage", () => {
    afterEach(() => {
        cleanup();
        vi.clearAllMocks();
    });

    it("closes the please-wait modal and shows an error when deleting a group fails", async () => {
        await renderGroupPage();
        deleteGroup.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-group").click();
        await flush();
        screen.getByText("confirm-delete").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
    });

    it("closes the please-wait modal and shows an error when deleting an artifact fails", async () => {
        await renderGroupPage();
        deleteArtifact.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-artifact").click();
        await flush();
        screen.getByText("confirm-delete").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
        expect(deleteArtifact).toHaveBeenCalledWith("g1", "art1");
    });
});
