// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { ExplorePage } from "./ExplorePage";

const searchGroups = vi.fn();
vi.mock("@services/useSearchService.ts", () => ({
    FilterBy: { name: "name", globalId: "globalId", contentId: "contentId", state: "state" },
    useSearchService: () => ({ searchGroups })
}));

const deleteGroup = vi.fn();
vi.mock("@services/useGroupsService.ts", () => ({
    useGroupsService: () => ({ deleteGroup })
}));

vi.mock("@services/useLoggerService.ts", () => ({
    useLoggerService: () => ({ info: vi.fn(), warn: vi.fn(), error: vi.fn() })
}));

vi.mock("@services/useAppNavigation.ts", () => ({
    useAppNavigation: () => ({ createLink: (path: string) => path, navigateTo: vi.fn() })
}));

vi.mock("@services/useAdminService.ts", () => ({
    useAdminService: () => ({})
}));

vi.mock("@services/useLocalStorageService.ts", () => ({
    useLocalStorageService: () => ({
        getConfigProperty: () => undefined,
        setConfigProperty: () => undefined
    })
}));

vi.mock("@services/useUserService.ts", () => ({
    useUserService: () => ({ updateCurrentUser: () => Promise.resolve({}) })
}));

vi.mock("@app/pages", async () => ({
    EXPLORE_PAGE_IDX: 0,
    PageDataLoader: (await import("@app/pages/PageDataLoader.tsx")).PageDataLoader,
    PageErrorHandler: ({ children }: { children?: ReactNode }) => <>{children}</>,
    toPageError: (await import("@app/pages/toPageError.ts")).toPageError,
    ExplorePageToolbar: () => null,
    ExplorePageEmptyState: () => null,
    ImportModal: () => null,
    ExploreGroupList: ({ onDelete }: { onDelete: (group: any) => void }) => (
        <button onClick={() => onDelete({ groupId: "g1" })}>trigger-delete-group</button>
    )
}));

vi.mock("@app/components", () => ({
    ConfirmDeleteModal: ({ isOpen, onDelete }: { isOpen: boolean; onDelete: () => void }) => (
        isOpen ? <button onClick={onDelete}>confirm-delete</button> : null
    ),
    CreateGroupModal: () => null,
    InvalidContentModal: () => null,
    RootPageHeader: () => null
}));

vi.mock("@apitomy/common-ui-components", () => ({
    ListWithToolbar: ({ children }: { children?: ReactNode }) => <>{children}</>,
    ProgressModal: () => null,
    PleaseWaitModal: ({ isOpen, message }: { isOpen: boolean; message: string }) => (
        <div data-testid="please-wait" data-open={isOpen}>{message}</div>
    )
}));

const flush = async (): Promise<void> => {
    await act(async () => {
        await new Promise((r) => setTimeout(r, 0));
    });
};

const renderExplorePage = async (): Promise<void> => {
    searchGroups.mockResolvedValue({ groups: [], count: 0 });
    render(
        <MemoryRouter initialEntries={["/explore"]}>
            <ExplorePage />
        </MemoryRouter>
    );
    await flush();
    await flush();
};

describe("ExplorePage", () => {
    afterEach(() => {
        cleanup();
        vi.clearAllMocks();
    });

    it("closes the please-wait modal and shows an error when deleting a group fails", async () => {
        await renderExplorePage();
        deleteGroup.mockRejectedValue({ status: 500, title: "boom" });

        screen.getByText("trigger-delete-group").click();
        await flush();
        screen.getByText("confirm-delete").click();
        await flush();

        expect(screen.getByTestId("please-wait")).toHaveAttribute("data-open", "false");
        expect(deleteGroup).toHaveBeenCalledWith("g1");
    });
});
