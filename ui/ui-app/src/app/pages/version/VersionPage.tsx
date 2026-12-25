import React, { FunctionComponent, useEffect, useState } from "react";
import "./VersionPage.css";
import { LoaderGuard, newLoaderGuard } from "@utils/loader.utils.ts";
import { isRuleViolation, SubmittedContent, toSubmittedContent } from "@utils/ruleViolation.utils.ts";
import { Breadcrumb, BreadcrumbItem, PageSection, Tab, Tabs } from "@patternfly/react-core";
import { Link, useMatch, useParams } from "react-router";
import {
    ContentTabContent,
    DocumentationTabContent,
    ErrorTabContent,
    EXPLORE_PAGE_IDX,
    PageDataLoader,
    PageError,
    PageErrorHandler,
    PageProperties,
    toPageError,
    TabError,
    VersionOverviewTabContent,
    VersionPageHeader
} from "@app/pages";
import { ReferencesTabContent } from "@app/pages/version/components/tabs/ReferencesTabContent.tsx";
import {
    ChangeVersionStateModal,
    ConfirmDeleteModal,
    EditMetaDataModal,
    GenerateClientModal,
    IfFeature,
    InvalidContentModal,
    MetaData,
    RootPageHeader,
    TestVersionModal,
    TestVersionSuccessModal
} from "@app/components";
import { ContentTypes } from "@models/ContentTypes.ts";
import { PleaseWaitModal } from "@apitomy/common-ui-components";
import { AppNavigation, useAppNavigation } from "@services/useAppNavigation.ts";
import { LoggerService, useLoggerService } from "@services/useLoggerService.ts";
import { ArtifactVersionContent, GroupsService, useGroupsService } from "@services/useGroupsService.ts";
import { SearchService, useSearchService } from "@services/useSearchService.ts";
import { DownloadService, useDownloadService } from "@services/useDownloadService.ts";
import { ArtifactTypes } from "@services/useArtifactTypesService.ts";
import {
    ArtifactMetaData,
    ResourcePermissions,
    CreateVersion,
    Labels,
    RuleViolationProblemDetails,
    SearchedVersion,
    VersionMetaData,
    VersionState
} from "@sdk/lib/generated-client/models";
import { DraftsService, useDraftsService } from "@services/useDraftsService.ts";
import { CreateDraft, Draft } from "@models/drafts";
import {
    ConfirmFinalizeModal,
    FinalizeDryRunSuccessModal,
    NewDraftFromModal
} from "@app/pages/drafts/components/modals";
import { EditAgentModal } from "@app/pages/agents/components";
import { AgentCard } from "@app/components/agentCard";
import { McpToolCompatibilityPanel } from "@app/components/mcpTool";
import { showCompatibleToolsTab } from "@app/components/mcpTool/McpToolCompatibility.utils.ts";
import { isErrorStatus } from "@utils/rest.utils.ts";
import { fileExtensionForContentType } from "@utils/content.utils.ts";


/**
 * The artifact version page.
 */
export const VersionPage: FunctionComponent<PageProperties> = () => {
    const [pageError, setPageError] = useState<PageError>();
    const [loaders, setLoaders] = useState<Promise<any> | Promise<any>[] | undefined>();
    const [artifact, setArtifact] = useState<ArtifactMetaData>();
    const [permissions, setPermissions] = useState<ResourcePermissions>();
    const [artifactVersion, setArtifactVersion] = useState<VersionMetaData>();
    const [draft, setDraft] = useState<Draft | undefined>();
    const [versionContent, setArtifactContent] = useState("");
    const [versionContentType, setVersionContentType] = useState(ContentTypes.APPLICATION_JSON);
    const [versionContentError, setVersionContentError] = useState<TabError>();
    const [isDeleteModalOpen, setIsDeleteModalOpen] = useState(false);
    const [isEditModalOpen, setIsEditModalOpen] = useState(false);
    const [isPleaseWaitModalOpen, setIsPleaseWaitModalOpen] = useState(false);
    const [pleaseWaitMessage, setPleaseWaitMessage] = useState("");
    const [isGenerateClientModalOpen, setIsGenerateClientModalOpen] = useState(false);
    const [isConfirmFinalizeModalOpen, setIsConfirmFinalizeModalOpen] = useState(false);
    const [isCreateDraftFromModalOpen, setIsCreateDraftFromModalOpen] = useState(false);
    const [isInvalidContentModalOpen, setIsInvalidContentModalOpen] = useState<boolean>(false);
    const [invalidContentError, setInvalidContentError] = useState<RuleViolationProblemDetails>();
    const [invalidContent, setInvalidContent] = useState<SubmittedContent>();
    const [isFinalizeDryRunSuccessModalOpen, setIsFinalizeDryRunSuccessModalOpen] = useState(false);
    const [isTestVersionModalOpen, setIsTestVersionModalOpen] = useState(false);
    const [isTestVersionSuccessModalOpen, setIsTestVersionSuccessModalOpen] = useState(false);
    const [isChangeStateModalOpen, setIsChangeStateModalOpen] = useState(false);
    const [isEditAgentCardModalOpen, setIsEditAgentCardModalOpen] = useState(false);

    const appNavigation: AppNavigation = useAppNavigation();
    const logger: LoggerService = useLoggerService();
    const groups: GroupsService = useGroupsService();
    const search: SearchService = useSearchService();
    const draftsService: DraftsService = useDraftsService();
    const download: DownloadService = useDownloadService();
    const { groupId, artifactId, version }= useParams();
    const contentMatch = useMatch("/explore/:groupId/:artifactId/versions/:version/content");
    const referencesMatch = useMatch("/explore/:groupId/:artifactId/versions/:version/references");
    const documentationMatch = useMatch("/explore/:groupId/:artifactId/versions/:version/documentation");
    const compatibilityMatch = useMatch("/explore/:groupId/:artifactId/versions/:version/compatibility");
    // Versions without the compatible tools tab show their overview on the compatibility route
    const isCompatibleToolsTabShown: boolean = showCompatibleToolsTab(artifact?.artifactType, artifactVersion?.state);

    let activeTabKey: string = "overview";
    if (contentMatch) {
        activeTabKey = "content";
    } else if (referencesMatch) {
        activeTabKey = "references";
    } else if (documentationMatch) {
        activeTabKey = "documentation";
    } else if (compatibilityMatch && isCompatibleToolsTabShown) {
        activeTabKey = "compatibility";
    }

    // Note: the SDK's generated client throws structured error objects (with a
    // `responseStatusCode` or `status` field), not JSON strings, so status checks
    // must go through the shared isErrorStatus() helper rather than JSON.parse().
    const is404 = (e: any) => isErrorStatus(e, 404);

    const isVersionContentUnavailable = (e: any): boolean => {
        const errorName = e?.nameEscaped || e?.name;
        return is404(e) && errorName === "VersionContentNotAvailableException";
    };

    const handleVersionContentLoaded = (artifactContent: ArtifactVersionContent): void => {
        setArtifactContent(artifactContent.content);
        setVersionContentType(artifactContent.contentType);
        setVersionContentError(undefined);
    };

    const handleVersionContentError = (e: any): void => {
        logger.warn("Failed to get artifact content: ", e);
        if (isVersionContentUnavailable(e)) {
            setArtifactContent("");
            setVersionContentError({
                errorMessage: "Content is not available while this version is disabled.",
                error: e
            });
        } else if (is404(e)) {
            setArtifactContent("Artifact version content not available (404 Not Found).");
        } else {
            const pageError: PageError = toPageError(e, "Error loading page data.");
            setPageError(pageError);
        }
    };

    const createLoaders = (guard: LoaderGuard): Promise<any>[] => {
        let gid: string|null = groupId as string;
        if (gid == "default") {
            gid = null;
        }
        logger.info("Loading data for artifact: ", artifactId);
        return [
            groups.getArtifactMetaData(gid, artifactId as string)
                .then(guard.wrap(setArtifact))
                .catch(guard.wrap((error: any) => {
                    setPageError(toPageError(error, "Error loading page data."));
                })),
            // Versions are authorized through their artifact. Never fails: without permissions, the
            // UI shows the actions and lets the server decide
            search.artifactPermissions(groupId as string, artifactId as string).then(guard.wrap(setPermissions)),
            groups.getArtifactVersionMetaData(gid, artifactId as string, version as string)
                .then(guard.wrap(setArtifactVersion))
                .catch(guard.wrap((error: any) => {
                    setPageError(toPageError(error, "Error loading page data."));
                })),
            groups.getArtifactVersionContentWithType(gid, artifactId as string, version as string)
                .then(guard.wrap(handleVersionContentLoaded))
                .catch(guard.wrap(handleVersionContentError)),
        ];
    };

    const handleTabClick = (_event: any, tabIndex: any): void => {
        const gid: string = encodeURIComponent(groupId as string);
        const aid: string = encodeURIComponent(artifactId as string);
        const ver: string = encodeURIComponent(version as string);
        if (tabIndex === "overview") {
            appNavigation.navigateTo(`/explore/${gid}/${aid}/versions/${ver}`);
        } else {
            appNavigation.navigateTo(`/explore/${gid}/${aid}/versions/${ver}/${tabIndex}`);
        }
    };

    const onEditDraft = (): void => {
        goToDraft(groupId!, artifactId!, version!);
    };

    const goToDraft = (groupId: string, artifactId: string, version: string): void => {
        const gid: string = encodeURIComponent(groupId);
        const aid: string = encodeURIComponent(artifactId);
        const ver: string = encodeURIComponent(version);
        appNavigation.navigateTo(`/explore/${gid}/${aid}/versions/${ver}/editor`);
    };

    const onDeleteVersion = (): void => {
        setIsDeleteModalOpen(true);
    };

    const doSaveAgentCard = (updatedCard: AgentCard): void => {
        setIsEditAgentCardModalOpen(false);
        setPleaseWaitMessage("Saving agent card as new version, please wait...");
        setIsPleaseWaitModalOpen(true);
        const gid: string | null = (groupId === "default") ? null : (groupId as string);
        groups.createArtifactVersion(gid, artifactId as string, {
            content: {
                content: JSON.stringify(updatedCard, null, 2),
                contentType: "application/json"
            }
        }).then(vmd => {
            setIsPleaseWaitModalOpen(false);
            const gidEnc = encodeURIComponent(groupId as string);
            const aidEnc = encodeURIComponent(artifactId as string);
            const ver = encodeURIComponent(vmd.version!);
            appNavigation.navigateTo(`/explore/${gidEnc}/${aidEnc}/versions/${ver}`);
        }).catch(error => {
            setIsPleaseWaitModalOpen(false);
            setPageError(toPageError(error, "Error saving agent card."));
        });
    };

    const getAgentCardFromContent = (): AgentCard | undefined => {
        if (!versionContent || artifact?.artifactType !== "AGENT_CARD") {
            return undefined;
        }
        try {
            return JSON.parse(versionContent) as AgentCard;
        } catch {
            return undefined;
        }
    };

    const showDocumentationTab = (): boolean => {
        if (artifactVersion?.state === "DISABLED") {
            return false;
        }
        const type = artifact?.artifactType;
        return type === ArtifactTypes.OPENAPI
            || type === ArtifactTypes.ASYNCAPI
            || type === ArtifactTypes.AGENT_CARD
            || type === ArtifactTypes.MCP_TOOL
            || type === ArtifactTypes.JSON
            || type === ArtifactTypes.MODEL_SCHEMA
            || type === ArtifactTypes.PROMPT_TEMPLATE;
    };

    const doDownloadVersion = (): void => {
        const content: string = versionContent;
        const contentType: string = versionContentType;
        const fext: string = fileExtensionForContentType(contentType);

        const fname: string = nameOrId() + "." + fext;
        download.downloadToFS(content, contentType, fname).catch(error => {
            setPageError(toPageError(error, "Error downloading artifact content."));
        });
    };

    const nameOrId = (): string => {
        return artifact?.name || artifact?.artifactId || "";
    };

    const versionName = (): string => {
        return artifactVersion?.name || "";
    };

    const versionDescription = (): string => {
        return artifactVersion?.description || "";
    };

    const versionLabels = (): Labels => {
        return artifactVersion?.labels || {};
    };

    const onDeleteModalClose = (): void => {
        setIsDeleteModalOpen(false);
    };

    const doDeleteVersion = (): void => {
        onDeleteModalClose();
        pleaseWait(true, "Deleting version, please wait...");
        groups.deleteArtifactVersion(groupId!, artifactId!, version!).then( () => {
            pleaseWait(false);
            const gid: string = encodeURIComponent(groupId || "default");
            const aid: string = encodeURIComponent(artifactId as string);
            appNavigation.navigateTo(`/explore/${gid}/${aid}`);
        }).catch(error => {
            setPageError(toPageError(error, "Error deleting a version."));
        });
    };

    const openEditMetaDataModal = (): void => {
        setIsEditModalOpen(true);
    };

    const onEditModalClose = (): void => {
        setIsEditModalOpen(false);
    };

    const doEditMetaData = (metaData: MetaData): void => {
        groups.updateArtifactVersionMetaData(groupId as string, artifactId as string, version as string, metaData).then( () => {
            if (artifact) {
                setArtifactVersion({
                    ...artifactVersion,
                    ...metaData
                } as VersionMetaData);
            }
        }).catch( error => {
            setPageError(toPageError(error, "Error editing artifact metadata."));
        });
        onEditModalClose();
    };

    const openChangeStateModal = (): void => {
        setIsChangeStateModalOpen(true);
    };

    const onChangeStateModalClose = (): void => {
        setIsChangeStateModalOpen(false);
    };

    const doChangeState = (newState: VersionState): void => {
        onChangeStateModalClose();
        pleaseWait(true, "Changing version state, please wait...");
        const shouldRefetchContent = artifactVersion?.state === "DISABLED" && newState !== "DISABLED";
        groups.updateArtifactVersionState(groupId as string, artifactId as string, version as string, newState).then(() => {
            setArtifactVersion({
                ...artifactVersion,
                state: newState
            } as VersionMetaData);
            if (shouldRefetchContent) {
                const gid: string | null = groupId === "default" ? null : groupId as string;
                return groups.getArtifactVersionContentWithType(gid, artifactId as string, version as string)
                    .then(handleVersionContentLoaded)
                    .catch(error => logger.warn("Failed to refetch artifact content after changing version state: ", error));
            }
            return Promise.resolve();
        }).then(() => {
            pleaseWait(false);
        }).catch(error => {
            pleaseWait(false);
            if (error && (error.status === 400 || error.status === 409)) {
                handleInvalidContentError(error, { content: versionContent, contentType: versionContentType });
            } else {
                setPageError(toPageError(error, "Error changing version state."));
            }
        });
    };

    const handleInvalidContentError = (error: any, content?: SubmittedContent): void => {
        console.info("[DraftsPage] Invalid content error:", error);
        setInvalidContentError(error);
        setInvalidContent(content);
        setIsInvalidContentModalOpen(true);
    };

    const doTestVersion = (data: CreateVersion): void => {
        setIsTestVersionModalOpen(false);
        pleaseWait(true, "Testing content, please wait...");
        const gid: string | null = (groupId === "default") ? null : (groupId as string);
        groups.testArtifactVersion(gid, artifactId as string, data).then(() => {
            pleaseWait(false);
            setIsTestVersionSuccessModalOpen(true);
        }).catch(error => {
            pleaseWait(false);
            if (isRuleViolation(error)) {
                handleInvalidContentError(error, toSubmittedContent(data.content));
            } else {
                setPageError(toPageError(error, "Error testing content."));
            }
        });
    };

    const doFinalizeDraft = (draft: Draft, dryRun?: boolean): void => {
        setIsConfirmFinalizeModalOpen(false);
        pleaseWait(true, "Finalizing draft, please wait...");
        draftsService.finalizeDraft(draft.groupId, draft.draftId, draft.version, dryRun || false).then(() => {
            if (!dryRun) {
                const groupId: string = encodeURIComponent(draft.groupId || "default");
                const draftId: string = encodeURIComponent(draft.draftId!);
                appNavigation.navigateTo(`/explore/${groupId}/${draftId}`);
            } else {
                pleaseWait(false);
                setIsFinalizeDryRunSuccessModalOpen(true);
            }
        }).catch(error => {
            pleaseWait(false);
            if (error && (error.status === 400 || error.status === 409)) {
                handleInvalidContentError(error, { content: versionContent, contentType: versionContentType });
            } else {
                setPageError(toPageError(error, "Error finalizing a draft."));
            }
        });
    };

    const doCreateDraft = (data: CreateDraft): void => {
        pleaseWait(true, "Creating draft, please wait...");

        draftsService.createDraft(data).then(draft => {
            pleaseWait(false);
            console.info("[DraftsPage] Draft successfully created.  Redirecting to editor.");
            goToDraft(draft.groupId, draft.draftId, draft.version);
        }).catch(error => {
            pleaseWait(false);
            setPageError(toPageError(error, "Error creating draft."));
        });
    };

    const doCreateDraftFromVersion = (fromVersion: SearchedVersion, groupId: string, draftId: string, version: string): void => {
        pleaseWait(true, "Creating draft, please wait...");
        setIsCreateDraftFromModalOpen(false);

        draftsService.getDraftContent(fromVersion.groupId || null, fromVersion.artifactId!, fromVersion.version!).then(draftContent => {
            const createDraft: CreateDraft = {
                groupId: groupId,
                draftId: draftId,
                version: version,
                type: fromVersion.artifactType!,
                name: "",
                description: "",
                labels: {
                    basedOnGroupId: fromVersion.groupId,
                    basedOnArtifactId: fromVersion.artifactId,
                    basedOnVersion: fromVersion.version
                },
                content: draftContent.content,
                contentType: draftContent.contentType
            };
            doCreateDraft(createDraft);
        }).catch(error => {
            pleaseWait(false);
            setPageError(toPageError(error, "Error creating draft."));
        });
    };

    const pleaseWait = (isOpen: boolean, message: string = ""): void => {
        setIsPleaseWaitModalOpen(isOpen);
        setPleaseWaitMessage(message);
    };

    useEffect(() => {
        setPageError(undefined);
        const guard: LoaderGuard = newLoaderGuard();
        setLoaders(createLoaders(guard));
        return () => guard.cancel();
    }, [groupId, artifactId, version]);

    useEffect(() => {
        if (artifactVersion && artifactVersion.state === "DRAFT") {
            const newDraft: Draft = {
                groupId: artifactVersion.groupId || "default",
                draftId: artifactVersion.artifactId!,
                version: artifactVersion.version!,
                type: artifactVersion.artifactType!,
                isDraft: true,
                contentId: artifactVersion.contentId!,
                createdBy: artifactVersion.owner!,
                createdOn: artifactVersion.createdOn!,
                modifiedBy: artifactVersion.modifiedBy!,
                modifiedOn: artifactVersion.modifiedOn!,
                name: artifactVersion.name!,
                description: artifactVersion.description!,
                labels: artifactVersion.labels!
            };
            setDraft(newDraft);
        } else {
            setDraft(undefined);
        }
    }, [artifactVersion]);

    const tabs: any[] = [
        <Tab data-testid="version-overview-tab" eventKey="overview" title="Overview" key="overview" tabContentId="tab-overview">
            <VersionOverviewTabContent
                artifact={artifact as ArtifactMetaData}
                permissions={permissions}
                version={artifactVersion as VersionMetaData}
                onEditMetaData={openEditMetaDataModal}
                onChangeState={openChangeStateModal}
            />
        </Tab>,
        showDocumentationTab() && <Tab data-testid="version-documentation-tab" eventKey="documentation" title="Documentation" key="documentation" className="documentation-tab" tabContentId="tab-documentation">
            <DocumentationTabContent
                versionContent={versionContent}
                artifactType={artifact?.artifactType as string}
                groupId={groupId}
                artifactId={artifactId}
                version={version}
            />
        </Tab>,
        <Tab data-testid="version-content-tab" eventKey="content" title="Content" key="content" tabContentId="tab-content">
            { versionContentError ?
                <ErrorTabContent error={versionContentError}>
                    Re-enable the version to view its content.
                </ErrorTabContent>
                :
                <ContentTabContent versionContent={versionContent} artifactType={artifact?.artifactType as string} />
            }
        </Tab>,
        <Tab data-testid="version-references-tab" eventKey="references" title="References" key="references" tabContentId="tab-references">
            <ReferencesTabContent version={artifactVersion as VersionMetaData} />
        </Tab>,
        isCompatibleToolsTabShown && <Tab data-testid="version-compatibility-tab" eventKey="compatibility" title="Compatible tools" key="compatibility" tabContentId="tab-compatibility">
            <McpToolCompatibilityPanel groupId={groupId as string} artifactId={artifactId as string} version={version as string} />
        </Tab>,
    ].filter(tab => tab);

    const gid: string = groupId || "default";
    const breadcrumbs = (
        <Breadcrumb>
            <BreadcrumbItem><Link to={appNavigation.createLink("/explore")} data-testid="breadcrumb-lnk-explore">Explore</Link></BreadcrumbItem>
            <BreadcrumbItem><Link to={appNavigation.createLink(`/explore/${ encodeURIComponent(gid) }`)}
                data-testid="breadcrumb-lnk-group">{ gid }</Link></BreadcrumbItem>
            <BreadcrumbItem><Link to={appNavigation.createLink(`/explore/${ encodeURIComponent(gid) }/${ encodeURIComponent(artifactId||"") }`)}
                data-testid="breadcrumb-lnk-artifact">{ artifactId }</Link></BreadcrumbItem>
            <BreadcrumbItem isActive={true}>{ version as string }</BreadcrumbItem>
        </Breadcrumb>
    );

    return (
        <PageErrorHandler error={pageError}>
            <PageDataLoader loaders={loaders}>
                <PageSection hasBodyWrapper={false} className="ps_explore-header"  padding={{ default: "noPadding" }}>
                    <RootPageHeader tabKey={EXPLORE_PAGE_IDX} />
                </PageSection>
                <IfFeature feature="breadcrumbs" is={true}>
                    <PageSection hasBodyWrapper={false} className="ps_header-breadcrumbs"  children={breadcrumbs} />
                </IfFeature>
                <PageSection hasBodyWrapper={false} className="ps_artifact-version-header" >
                    <VersionPageHeader
                        permissions={permissions}
                        onEdit={onEditDraft}
                        onEditAgentCard={() => setIsEditAgentCardModalOpen(true)}
                        onDelete={onDeleteVersion}
                        onDownload={doDownloadVersion}
                        onFinalizeDraft={() => {
                            setIsConfirmFinalizeModalOpen(true);
                        }}
                        onCreateDraftFrom={() => {
                            setIsCreateDraftFromModalOpen(true);
                        }}
                        onTest={() => setIsTestVersionModalOpen(true)}
                        artifact={artifact}
                        version={artifactVersion}
                        codegenEnabled={true}
                        onGenerateClient={() => setIsGenerateClientModalOpen(true)}
                    />
                </PageSection>
                <PageSection hasBodyWrapper={false}  isFilled={true} padding={{ default: "noPadding" }} className="artifact-details-main">
                    <Tabs className="artifact-page-tabs"
                        id="artifact-page-tabs"
                        unmountOnExit={true}
                        isFilled={false}
                        activeKey={activeTabKey}
                        children={tabs}
                        onSelect={handleTabClick}
                    />
                </PageSection>
            </PageDataLoader>
            <ConfirmDeleteModal
                title="Delete Version"
                message="Do you want to delete this version?  This action cannot be undone."
                isOpen={isDeleteModalOpen}
                onDelete={doDeleteVersion}
                onClose={onDeleteModalClose} />
            <EditMetaDataModal
                entityType="version"
                name={versionName()}
                description={versionDescription()}
                labels={versionLabels()}
                isOpen={isEditModalOpen}
                onClose={onEditModalClose}
                onEditMetaData={doEditMetaData}
            />
            <GenerateClientModal
                artifactContent={versionContent}
                onClose={() => setIsGenerateClientModalOpen(false)}
                isOpen={isGenerateClientModalOpen}
            />
            <ConfirmFinalizeModal
                draft={draft}
                onClose={() => setIsConfirmFinalizeModalOpen(false)}
                onFinalize={doFinalizeDraft}
                isOpen={isConfirmFinalizeModalOpen} />
            <InvalidContentModal
                error={invalidContentError}
                content={invalidContent?.content}
                contentType={invalidContent?.contentType}
                groupId={groupId}
                artifactId={artifactId}
                isOpen={isInvalidContentModalOpen}
                onClose={() => {
                    setInvalidContentError(undefined);
                    setInvalidContent(undefined);
                    setIsInvalidContentModalOpen(false);
                }} />
            <TestVersionModal
                artifactType={artifact?.artifactType as string}
                isOpen={isTestVersionModalOpen}
                onClose={() => setIsTestVersionModalOpen(false)}
                onTest={doTestVersion}
            />
            <TestVersionSuccessModal
                isOpen={isTestVersionSuccessModalOpen}
                onClose={() => setIsTestVersionSuccessModalOpen(false)}
            />
            <NewDraftFromModal
                isOpen={isCreateDraftFromModalOpen}
                onClose={() => setIsCreateDraftFromModalOpen(false)}
                onCreate={doCreateDraftFromVersion}
                fromVersion={artifactVersion!} />
            <FinalizeDryRunSuccessModal
                isOpen={isFinalizeDryRunSuccessModalOpen}
                onClose={() => setIsFinalizeDryRunSuccessModalOpen(false)} />
            <ChangeVersionStateModal
                isOpen={isChangeStateModalOpen}
                currentState={artifactVersion?.state as VersionState}
                onClose={onChangeStateModalClose}
                onChangeState={doChangeState}
            />
            {(() => {
                const agentCard = getAgentCardFromContent();
                return agentCard ? (
                    <EditAgentModal
                        isOpen={isEditAgentCardModalOpen}
                        agentCard={agentCard}
                        onClose={() => setIsEditAgentCardModalOpen(false)}
                        onSave={doSaveAgentCard}
                    />
                ) : null;
            })()}
            <PleaseWaitModal
                message={pleaseWaitMessage}
                isOpen={isPleaseWaitModalOpen} />
        </PageErrorHandler>
    );

};
