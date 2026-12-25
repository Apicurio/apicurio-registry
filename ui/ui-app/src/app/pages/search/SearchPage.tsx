import { FunctionComponent, useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import "./SearchPage.css";
import { PageSection, PageSectionVariants, Content } from "@patternfly/react-core";
import {
    SearchArtifactList,
    PageDataLoader,
    PageError,
    PageErrorHandler,
    PageProperties,
    SEARCH_PAGE_IDX,
    SearchPageEmptyState,
    SearchPageToolbar,
    toPageError, SearchGroupList, SearchVersionList
} from "@app/pages";
import { CreateArtifactModal, InvalidContentModal, RootPageHeader } from "@app/components";
import { If, ListWithToolbar } from "@apitomy/common-ui-components";
import { SearchType } from "@app/pages/search/SearchType.ts";
import { Paging } from "@models/Paging.ts";
import { FilterBy, SearchFilter, useSearchService } from "@services/useSearchService.ts";
import { useGroupsService } from "@services/useGroupsService.ts";
import {
    ArtifactSearchResults,
    ArtifactSortBy,
    ArtifactSortByObject,
    CreateArtifact,
    GroupSearchResults,
    GroupSortBy,
    GroupSortByObject, SearchedGroup, SearchedVersion,
    VersionSearchResults,
    VersionSortBy,
    VersionSortByObject,
    RuleViolationProblemDetails
} from "@sdk/lib/generated-client/models";
import { SortOrder } from "@models/SortOrder.ts";
import { useAppNavigation } from "@services/useAppNavigation.ts";
import { LoaderGuard, newLoaderGuard } from "@utils/loader.utils.ts";
import { isRuleViolation, SubmittedContent, toSubmittedContent } from "@utils/ruleViolation.utils.ts";

const EMPTY_RESULTS: ArtifactSearchResults = {
    artifacts: [],
    count: 0
};

const DEFAULT_PAGING: Paging = {
    page: 1,
    pageSize: 10
};

/**
 * The Search page.
 */
export const SearchPage: FunctionComponent<PageProperties> = () => {
    const [searchParams, setSearchParams] = useSearchParams();
    const [pageError, setPageError] = useState<PageError>();
    const [loaders, setLoaders] = useState<Promise<any> | Promise<any>[] | undefined>();

    const getDefaultSortBy = (newSearchType: SearchType) => {
        switch (newSearchType) {
            case SearchType.GROUP:
                return GroupSortByObject.GroupId;
            case SearchType.ARTIFACT:
                return ArtifactSortByObject.ArtifactId;
            case SearchType.VERSION:
                return VersionSortByObject.ArtifactId;
        }
    };

    /**
     * Determines the initial search type from the URL query parameter "for".
     * Supports: artifacts (default), groups, versions
     */
    const getInitialSearchType = (): SearchType => {
        const forParam = searchParams.get("for");
        switch (forParam) {
            case "groups":
                return SearchType.GROUP;
            case "versions":
                return SearchType.VERSION;
            case "artifacts":
            default:
                return SearchType.ARTIFACT;
        }
    };

    const [searchType, setSearchType] = useState(getInitialSearchType());
    const [filters, setFilters] = useState<SearchFilter[]>([]);
    const [sortBy, setSortBy] = useState<GroupSortBy | ArtifactSortBy | VersionSortBy>(getDefaultSortBy(searchType));
    const [sortOrder, setSortOrder] = useState<SortOrder>(SortOrder.asc);
    const [isSearching, setSearching] = useState<boolean>(false);
    const [paging, setPaging] = useState<Paging>(DEFAULT_PAGING);
    const [results, setResults] = useState<ArtifactSearchResults | GroupSearchResults | VersionSearchResults>(EMPTY_RESULTS);
    const [isCreateArtifactModalOpen, setIsCreateArtifactModalOpen] = useState<boolean>(false);
    const [invalidContentError, setInvalidContentError] = useState<RuleViolationProblemDetails>();
    const [invalidContent, setInvalidContent] = useState<SubmittedContent>();
    const searchGuard = useRef<LoaderGuard | undefined>(undefined);

    const searchSvc = useSearchService();
    const appNav = useAppNavigation();
    const groups = useGroupsService();

    const doCreateArtifact = (groupId: string | undefined, data: CreateArtifact): void => {
        setIsCreateArtifactModalOpen(false);
        groups.createArtifact(groupId ?? null, data)
            .then((response) => {
                const gid = encodeURIComponent(response.artifact?.groupId || "default");
                const aid = encodeURIComponent(response.artifact?.artifactId || "");
                appNav.navigateTo(`/explore/${gid}/${aid}`);
            })
            .catch((error) => {
                // Only rule violations go to the dialog; anything else (an existing artifact, a bad id)
                // keeps the page error these pages have always shown.
                if (isRuleViolation(error)) {
                    setInvalidContentError(error);
                    setInvalidContent(toSubmittedContent(data.firstVersion?.content));
                } else {
                    setPageError(toPageError(error, "Error creating artifact."));
                }
            });
    };

    const createLoaders = (): Promise<void> => {
        return search(searchType, filters, sortBy, sortOrder, paging);
    };

    const onResultsLoaded = (results: ArtifactSearchResults | GroupSearchResults | VersionSearchResults): void => {
        setSearching(false);
        setResults(results);
    };


    const onFilterChange = (filters: SearchFilter[]): void => {
        setFilters(filters);
        const resetPaging: Paging = { page: 1, pageSize: paging.pageSize };
        setPaging(resetPaging);
        search(searchType, filters, sortBy, sortOrder, resetPaging);
    };

    const onFilterByLabel = (key: string, value: string | undefined): void => {
        let filterValue: string = key;
        if (value) {
            filterValue += ":" + value;
        }
        const dsf: SearchFilter = {
            by: FilterBy.labels,
            value: filterValue
        };

        let updated: boolean = false;
        const newFilters: SearchFilter[] = filters.map(filter => {
            if (filter.by === FilterBy.labels) {
                updated = true;
                return dsf;
            } else {
                return filter;
            }
        });
        if (!updated) {
            newFilters.push(dsf);
        }
        setFilters(newFilters);
        const resetPaging: Paging = { page: 1, pageSize: paging.pageSize };
        setPaging(resetPaging);
        search(searchType, newFilters, sortBy, sortOrder, resetPaging);
    };

    const isFiltered = (): boolean => {
        return filters.length > 0;
    };

    const search = async (searchType: SearchType, filters: SearchFilter[],
        sortBy: GroupSortBy | ArtifactSortBy | VersionSortBy, sortOrder: SortOrder, paging: Paging): Promise<void> =>
    {
        searchGuard.current?.cancel();
        const guard = newLoaderGuard();
        searchGuard.current = guard;
        setSearching(true);

        if (searchType === SearchType.ARTIFACT) {
            return searchSvc.searchArtifacts(filters, sortBy as ArtifactSortBy, sortOrder, paging)
                .then(guard.wrap(onResultsLoaded))
                .catch(guard.wrap(error => {
                    setPageError(toPageError(error, "Error searching for artifacts."));
                }));
        } else if (searchType === SearchType.GROUP) {
            return searchSvc.searchGroups(filters, sortBy as GroupSortBy, sortOrder, paging)
                .then(guard.wrap(onResultsLoaded))
                .catch(guard.wrap(error => {
                    setPageError(toPageError(error, "Error searching for groups."));
                }));
        } else if (searchType === SearchType.VERSION) {
            return searchSvc.searchVersions(filters, sortBy as VersionSortBy, sortOrder, paging)
                .then(guard.wrap(onResultsLoaded))
                .catch(guard.wrap(error => {
                    setPageError(toPageError(error, "Error searching for versions."));
                }));
        }
    };

    const onSortChange = (sortBy: VersionSortBy | GroupSortBy | ArtifactSortBy, sortOrder: SortOrder): void => {
        setSortBy(sortBy);
        setSortOrder(sortOrder);
        search(searchType, filters, sortBy, sortOrder, paging);
    };

    const onSearchTypeChange = (newSearchType: SearchType): void => {
        const newFilters: SearchFilter[] = [];
        const newPaging: Paging = DEFAULT_PAGING;
        const newSortBy: GroupSortBy | ArtifactSortBy | VersionSortBy = getDefaultSortBy(newSearchType);
        const newSortOrder: SortOrder = SortOrder.asc;

        setPaging(newPaging);
        setFilters(newFilters);
        setSearchType(newSearchType);
        setSortBy(newSortBy);
        setSortOrder(newSortOrder);

        // Update URL query parameter
        const forValue = newSearchType === SearchType.GROUP ? "groups"
            : newSearchType === SearchType.VERSION ? "versions" : "artifacts";
        setSearchParams({ for: forValue });

        search(newSearchType, newFilters, newSortBy, newSortOrder, newPaging);
    };

    const onEditVersion = (version: SearchedVersion): void => {
        const gid: string = encodeURIComponent(version.groupId || "default");
        const aid: string = encodeURIComponent(version.artifactId!);
        const ver: string = encodeURIComponent(version.version!);
        const link: string = `/explore/${gid}/${aid}/versions/${ver}/edit`;
        appNav.navigateTo(link);
    };

    const onExploreGroup = (group: SearchedGroup): void => {
        const gid: string = encodeURIComponent(group.groupId || "default");
        const link: string = `/explore/${gid}`;
        appNav.navigateTo(link);
    };

    const onExploreArtifact = (artifact: SearchedVersion): void => {
        const gid: string = encodeURIComponent(artifact.groupId || "default");
        const aid: string = encodeURIComponent(artifact.artifactId!);
        const link: string = `/explore/${gid}/${aid}`;
        appNav.navigateTo(link);
    };

    const onExploreVersion = (version: SearchedVersion): void => {
        const gid: string = encodeURIComponent(version.groupId || "default");
        const aid: string = encodeURIComponent(version.artifactId!);
        const ver: string = encodeURIComponent(version.version!);
        const link: string = `/explore/${gid}/${aid}/versions/${ver}`;
        appNav.navigateTo(link);
    };

    useEffect(() => {
        setLoaders(createLoaders());
        return () => searchGuard.current?.cancel();
    }, []);

    const toolbar = (
        <SearchPageToolbar
            searchType={searchType}
            results={results}
            filters={filters}
            paging={paging}
            sortBy={sortBy}
            sortOrder={sortOrder}
            onPageChange={(paging: Paging) => {
                setPaging(paging);
                search(searchType, filters, sortBy, sortOrder, paging);
            }}
            onSearchTypeChange={onSearchTypeChange}
            onRefresh={() => {
                search(searchType, filters, sortBy, sortOrder, paging);
            }}
            onSortChange={onSortChange}
            onFilterChange={onFilterChange} />
    );

    const emptyState = (
        <SearchPageEmptyState
            searchType={searchType}
            isFiltered={isFiltered()}
            onCreateArtifact={
                searchType === SearchType.ARTIFACT
                    ? () => setIsCreateArtifactModalOpen(true)
                    : undefined
            }/>
    );

    return (
        <PageErrorHandler error={pageError}>
            <PageDataLoader loaders={loaders}>
                <PageSection hasBodyWrapper={false} className="ps_search-header"  padding={{ default: "noPadding" }}>
                    <RootPageHeader tabKey={SEARCH_PAGE_IDX} />
                </PageSection>
                <PageSection hasBodyWrapper={false} className="ps_search-description" >
                    <Content>
                        Search content in the registry by searching for artifacts, versions, or groups.
                    </Content>
                </PageSection>
                <PageSection hasBodyWrapper={false} variant={PageSectionVariants.default} isFilled={true}>
                    <ListWithToolbar toolbar={toolbar}
                        emptyState={emptyState}
                        filteredEmptyState={emptyState}
                        alwaysShowToolbar={true}
                        isLoading={isSearching}
                        isError={false}
                        isFiltered={isFiltered()}
                        isEmpty={results.count === 0}>
                        <If condition={searchType === SearchType.ARTIFACT}>
                            <SearchArtifactList
                                artifacts={(results as ArtifactSearchResults).artifacts!}
                                onExplore={onExploreArtifact}
                                onFilterByLabel={onFilterByLabel}
                            />
                        </If>
                        <If condition={searchType === SearchType.GROUP}>
                            <SearchGroupList
                                groups={(results as GroupSearchResults).groups!}
                                onExplore={onExploreGroup}
                                onFilterByLabel={onFilterByLabel}
                            />
                        </If>
                        <If condition={searchType === SearchType.VERSION}>
                            <SearchVersionList
                                versions={(results as VersionSearchResults).versions!}
                                onEdit={onEditVersion}
                                onExplore={onExploreVersion}
                                onFilterByLabel={onFilterByLabel}
                            />
                        </If>
                    </ListWithToolbar>
                </PageSection>
            </PageDataLoader>
            <CreateArtifactModal
                isOpen={isCreateArtifactModalOpen}
                onClose={() => setIsCreateArtifactModalOpen(false)}
                onCreate={doCreateArtifact}
            />
            <InvalidContentModal
                error={invalidContentError}
                content={invalidContent?.content}
                contentType={invalidContent?.contentType}
                isOpen={invalidContentError !== undefined}
                onClose={() => {
                    setInvalidContentError(undefined);
                    setInvalidContent(undefined);
                }} />
        </PageErrorHandler>
    );

};
