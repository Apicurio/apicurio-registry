// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { Component, type ReactNode } from "react";
import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { PageError } from "@app/pages/PageError.ts";
import type { SearchArtifactListProps } from "./components/artifactList/SearchArtifactList";
import type { SearchGroupListProps } from "./components/groupList/SearchGroupList";
import type { ArtifactSearchResults, GroupSearchResults, VersionSearchResults } from "@sdk/lib/generated-client/models";
import type { SearchService } from "@services/useSearchService.ts";
import { SearchPage } from "./SearchPage";

const { searchArtifacts, searchGroups, searchVersions } = vi.hoisted(() => ({
    searchArtifacts: vi.fn<SearchService["searchArtifacts"]>(),
    searchGroups: vi.fn<SearchService["searchGroups"]>(),
    searchVersions: vi.fn<SearchService["searchVersions"]>()
}));

vi.mock("@services/useSearchService.ts", async (importOriginal) => ({
    ...await importOriginal<typeof import("@services/useSearchService.ts")>(),
    useSearchService: () => ({ searchArtifacts, searchGroups, searchVersions })
}));
vi.mock("@services/useGroupsService.ts", () => ({ useGroupsService: () => ({}) }));
vi.mock("@services/useUserService.ts", () => ({
    useUserService: () => ({ updateCurrentUser: () => Promise.resolve({}) })
}));
vi.mock("@services/useAppNavigation.ts", () => ({
    useAppNavigation: () => ({ createLink: (path: string) => path, navigateTo: vi.fn() })
}));
const config = vi.hoisted(() => ({
    featureSearchIndex: () => false,
    featureDraftMutability: () => false,
    featureReadOnly: () => false,
    features: () => ({})
}));
const artifactTypes = vi.hoisted(() => ({ allTypesWithLabels: () => Promise.resolve([]) }));
vi.mock("@services/useConfigService.ts", () => ({ useConfigService: () => config }));
vi.mock("@services/useArtifactTypesService.ts", () => ({
    ArtifactTypes: {},
    useArtifactTypesService: () => artifactTypes
}));
vi.mock("@app/components", async () => ({
    CreateArtifactModal: () => null,
    InvalidContentModal: () => null,
    RootPageHeader: () => null,
    IfFeature: () => null,
    VersionStateBadge: () => null,
    ArtifactGroup: ({ groupId }: { groupId: string }) => <span>{ groupId }</span>,
    ArtifactTypeIcon: () => null,
    ListedItemLabels: () => null,
    SortOrderToggle: (await import("@app/components/common/SortOrderToggle.tsx")).SortOrderToggle
}));

let ArtifactList: typeof import("./components/artifactList/SearchArtifactList").SearchArtifactList;
let GroupList: typeof import("./components/groupList/SearchGroupList").SearchGroupList;

vi.mock("@app/pages", async () => ({
    SEARCH_PAGE_IDX: 0,
    PageDataLoader: (await import("@app/pages/PageDataLoader.tsx")).PageDataLoader,
    toPageError: (await import("@app/pages/toPageError.ts")).toPageError,
    PageErrorHandler: ({ error, children }: { error?: PageError; children: ReactNode }) =>
        error ? <p role="alert">{ error.errorMessage }</p> : <>{ children }</>,
    SearchPageEmptyState: () => null,
    SearchPageToolbar: (await import("./components/toolbar/SearchPageToolbar")).SearchPageToolbar,
    SearchArtifactName: ({ artifactId }: { artifactId: string }) => <span>{ artifactId }</span>,
    SearchArtifactList: (props: SearchArtifactListProps) => <ArtifactList { ...props } />,
    SearchGroupList: (props: SearchGroupListProps) => <GroupList { ...props } />,
    SearchVersionList: () => null
}));

beforeAll(async () => {
    // The lists import the pages barrel. Load them after its mock is initialized.
    ({ SearchArtifactList: ArtifactList } = await import("./components/artifactList/SearchArtifactList"));
    ({ SearchGroupList: GroupList } = await import("./components/groupList/SearchGroupList"));
});

class SearchErrorBoundary extends Component<{ children: ReactNode }, { error?: Error }> {
    state: { error?: Error } = {};

    static getDerivedStateFromError(error: Error) {
        return { error };
    }

    render() {
        return this.state.error
            ? <p role="alert">{ this.state.error.message }</p>
            : this.props.children;
    }
}

function deferred<T>() {
    let resolve!: (value: T) => void;
    let reject!: (error: Error) => void;
    const promise = new Promise<T>((resolvePromise, rejectPromise) => {
        resolve = resolvePromise;
        reject = rejectPromise;
    });
    return { promise, resolve, reject };
}

function artifactResult(artifactId: string): ArtifactSearchResults {
    return { count: 1, artifacts: [{ groupId: "g", artifactId, artifactType: "AVRO" }] };
}

function groupResult(groupId: string): GroupSearchResults {
    return { count: 1, groups: [{ groupId }] };
}

async function renderSearch() {
    searchArtifacts.mockResolvedValueOnce(artifactResult("initial-row"));
    render(
        <MemoryRouter initialEntries={ ["/search"] }>
            <SearchErrorBoundary>
                <SearchPage />
            </SearchErrorBoundary>
        </MemoryRouter>,
        { onCaughtError: () => {} }
    );
    await screen.findByText("initial-row");
}

function submitNameFilter(value: string) {
    fireEvent.change(screen.getByTestId("chip-filter-value"), { target: { value } });
    fireEvent.click(screen.getByTestId("chip-filter-search"));
}

async function selectSearchType(type: "artifacts" | "groups" | "versions") {
    fireEvent.click(screen.getByTestId("search-type-select"));
    const option = await screen.findByTestId(`search-type-${type}`);
    fireEvent.click(option.matches("button") ? option : within(option).getByRole("button"));
}

function submitTwoArtifactFilters() {
    const earlier = deferred<ArtifactSearchResults>();
    const latest = deferred<ArtifactSearchResults>();
    searchArtifacts.mockReturnValueOnce(earlier.promise).mockReturnValueOnce(latest.promise);
    submitNameFilter("old");
    submitNameFilter("new");
    expect(searchArtifacts).toHaveBeenNthCalledWith(2, [{ by: "name", value: "old" }],
        expect.any(String), expect.any(String), expect.any(Object));
    expect(searchArtifacts).toHaveBeenNthCalledWith(3, [{ by: "name", value: "new" }],
        expect.any(String), expect.any(String), expect.any(Object));
    return { earlier, latest };
}

afterEach(() => {
    cleanup();
    searchArtifacts.mockReset();
    searchGroups.mockReset();
    searchVersions.mockReset();
    vi.restoreAllMocks();
});

describe("SearchPage request ordering", () => {
    it("keeps the latest artifact results when an earlier filter resolves late", async () => {
        await renderSearch();
        const { earlier, latest } = submitTwoArtifactFilters();

        await act(async () => latest.resolve(artifactResult("new-row")));
        expect(screen.getByText("new-row")).toBeInTheDocument();
        await act(async () => earlier.resolve(artifactResult("old-row")));

        expect(screen.getByText("new-row")).toBeInTheDocument();
        expect(screen.queryByText("old-row")).not.toBeInTheDocument();
    });

    it("keeps loading while the latest search is pending", async () => {
        await renderSearch();
        const { earlier, latest } = submitTwoArtifactFilters();

        await act(async () => earlier.resolve(artifactResult("old-row")));
        expect(screen.getByRole("progressbar")).toBeInTheDocument();
        expect(screen.queryByText("old-row")).not.toBeInTheDocument();

        await act(async () => latest.resolve(artifactResult("new-row")));
        expect(screen.getByText("new-row")).toBeInTheDocument();
        expect(screen.queryByRole("progressbar")).not.toBeInTheDocument();
    });

    it("keeps the Groups results when an artifact request resolves late", async () => {
        await renderSearch();
        const artifacts = deferred<ArtifactSearchResults>();
        const groups = deferred<GroupSearchResults>();
        searchArtifacts.mockReturnValueOnce(artifacts.promise);
        searchGroups.mockReturnValueOnce(groups.promise);
        submitNameFilter("old");
        await selectSearchType("groups");

        await act(async () => groups.resolve(groupResult("group-row")));
        expect(screen.getByText("group-row")).toBeInTheDocument();
        await act(async () => artifacts.resolve(artifactResult("old-row")));

        expect(screen.getByText("group-row")).toBeInTheDocument();
    });

    it("keeps the Artifacts results when a group request resolves late", async () => {
        await renderSearch();
        const groups = deferred<GroupSearchResults>();
        const artifacts = deferred<ArtifactSearchResults>();
        searchGroups.mockReturnValueOnce(groups.promise);
        searchArtifacts.mockReturnValueOnce(artifacts.promise);
        await selectSearchType("groups");
        await selectSearchType("artifacts");

        await act(async () => artifacts.resolve(artifactResult("artifact-row")));
        expect(screen.getByText("artifact-row")).toBeInTheDocument();
        await act(async () => groups.resolve(groupResult("old-group")));

        expect(screen.queryByRole("alert")).not.toBeInTheDocument();
        expect(screen.getByText("artifact-row")).toBeInTheDocument();
    });

    it("keeps the Artifacts results when a version request resolves late", async () => {
        await renderSearch();
        const versions = deferred<VersionSearchResults>();
        const artifacts = deferred<ArtifactSearchResults>();
        searchVersions.mockReturnValueOnce(versions.promise);
        searchArtifacts.mockReturnValueOnce(artifacts.promise);
        await selectSearchType("versions");
        expect(searchVersions).toHaveBeenCalledOnce();
        await selectSearchType("artifacts");

        await act(async () => artifacts.resolve(artifactResult("latest-artifact")));
        expect(screen.getByText("latest-artifact")).toBeInTheDocument();
        await act(async () => versions.resolve({
            count: 1,
            versions: [{ groupId: "g", artifactId: "old-artifact", version: "1", artifactType: "AVRO" }]
        }));

        expect(screen.queryByRole("alert")).not.toBeInTheDocument();
        expect(screen.getByText("latest-artifact")).toBeInTheDocument();
    });

    it("keeps the latest results when an earlier search rejects", async () => {
        vi.spyOn(console, "error").mockImplementation(() => {});
        await renderSearch();
        const { earlier, latest } = submitTwoArtifactFilters();

        await act(async () => latest.resolve(artifactResult("new-row")));
        expect(screen.getByText("new-row")).toBeInTheDocument();
        await act(async () => earlier.reject(new Error("superseded failure")));

        expect(screen.queryByRole("alert")).not.toBeInTheDocument();
        expect(screen.getByText("new-row")).toBeInTheDocument();
    });

    it("shows the error if the current search rejects", async () => {
        vi.spyOn(console, "error").mockImplementation(() => {});
        await renderSearch();
        const { latest } = submitTwoArtifactFilters();

        await act(async () => latest.reject(new Error("active failure")));

        expect(screen.getByRole("alert")).toHaveTextContent("Error searching for artifacts.");
    });
});
