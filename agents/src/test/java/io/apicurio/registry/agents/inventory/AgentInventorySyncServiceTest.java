package io.apicurio.registry.agents.inventory;

import io.apicurio.registry.agents.mcpimport.McpImportException;
import io.apicurio.registry.agents.mcpimport.McpImportException.Reason;
import io.apicurio.registry.auth.ResourceAccessGuard;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.extensions.McpToolImportHandler;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.GAV;
import io.apicurio.registry.rest.v3.beans.AgentInventorySource;
import io.apicurio.registry.rest.v3.beans.AgentInventorySyncRequest;
import io.apicurio.registry.rest.v3.beans.AgentInventorySyncStatus;
import io.apicurio.registry.rest.v3.beans.CreateArtifact;
import io.apicurio.registry.rest.v3.beans.CreateArtifactResponse;
import io.apicurio.registry.rest.v3.beans.VersionMetaData;
import io.apicurio.registry.rest.v3.impl.GroupsResourceImpl;
import io.apicurio.registry.rules.violation.RuleViolation;
import io.apicurio.registry.rules.violation.RuleViolationException;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.RegistryStorage.RetrievalBehavior;
import io.apicurio.registry.storage.dto.ArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.ArtifactSearchResultsDto;
import io.apicurio.registry.storage.dto.ArtifactVersionMetaDataDto;
import io.apicurio.registry.storage.dto.SearchedArtifactDto;
import io.apicurio.registry.storage.dto.StoredArtifactVersionDto;
import io.apicurio.registry.storage.error.ArtifactAlreadyExistsException;
import io.apicurio.registry.storage.error.ArtifactNotFoundException;
import io.apicurio.registry.storage.error.ReadOnlyStorageException;
import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.types.VersionState;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import jakarta.enterprise.inject.Instance;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.WebApplicationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests for per-item failure isolation and fatal error propagation in {@link AgentInventorySyncService}. */
class AgentInventorySyncServiceTest {

    private static final String GROUP = "inventory-group";
    private static final String NS = "team-a";

    private RegistryStorage storage;
    private GroupsResourceImpl groups;
    private InventorySource source;
    private McpToolImportHandler toolImportHandler;
    private AgentInventorySyncService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        storage = mock(RegistryStorage.class);
        groups = mock(GroupsResourceImpl.class);
        source = mock(InventorySource.class);
        toolImportHandler = mock(McpToolImportHandler.class);
        Instance<InventorySource> sources = mock(Instance.class);
        Instance<McpToolImportHandler> toolImport = mock(Instance.class);
        AgentInventoryConfig config = new AgentInventoryConfig();
        config.enabled = true;
        config.itemsMaxSize = 10;
        service = new AgentInventorySyncService();
        service.storage = storage;
        service.config = config;
        service.groups = groups;
        service.sources = sources;
        service.toolImport = toolImport;
        service.accessGuard = mock(ResourceAccessGuard.class);
        when(source.source()).thenReturn(AgentInventorySource.KUBERNETES_MCP_SERVERS);
        when(source.scope(any())).thenReturn(NS);
        when(sources.iterator()).thenAnswer(inv -> List.of(source).iterator());
        when(toolImport.isResolvable()).thenReturn(true);
        when(toolImportHandler.isEnabled()).thenReturn(true);
        when(toolImport.get()).thenReturn(toolImportHandler);
        when(storage.searchArtifacts(any(), any(), any(), anyInt(), anyInt(), eq(true)))
                .thenReturn(ArtifactSearchResultsDto.builder().artifacts(List.of()).count(0).build());
    }

    @Test
    void isolatesItemMissingReenableAndToolFailures() {
        when(source.list(eq(NS), anyMap(), eq(10))).thenReturn(List.of(item("conflict", "http://a/mcp"),
                item("secret", null), item("bad", null), item("invalid", null), item("reenable", null),
                item("mcp-err", "http://b/mcp"), item("sql-err", "http://c/mcp"), item("wae-cause", "http://d/mcp")));
        when(storage.searchArtifacts(any(), any(), any(), anyInt(), anyInt(), eq(true))).thenReturn(
                ArtifactSearchResultsDto.builder().artifacts(List.of(candidate("k8s-mcp.team-a.gone"),
                        candidate("k8s-mcp.team-a.tip-err"), candidate("k8s-mcp.team-a.meta-err"),
                        candidate("k8s-mcp.team-a.ok-missing"))).count(4).build());
        when(storage.getArtifactMetaData(GROUP, "k8s-mcp.team-a.gone")).thenThrow(new ArtifactNotFoundException(GROUP, "x"));
        when(storage.getArtifactMetaData(GROUP, "k8s-mcp.team-a.meta-err"))
                .thenThrow(new RegistryStorageException("jdbc:postgresql://secret"));
        stubManaged("k8s-mcp.team-a.tip-err", "team-a/tip-err", null, true);
        when(storage.getBranchTip(new GA(GROUP, "k8s-mcp.team-a.tip-err"), BranchId.LATEST, RetrievalBehavior.ALL_STATES))
                .thenThrow(new ArtifactNotFoundException(GROUP, "tip-err"));
        stubManaged("k8s-mcp.team-a.ok-missing", "team-a/ok-missing", VersionState.ENABLED, true);

        String reenableId = "k8s-mcp.team-a.reenable";
        when(storage.isArtifactExists(GROUP, reenableId)).thenReturn(true);
        stubManaged(reenableId, "team-a/reenable", VersionState.DEPRECATED, false);
        when(storage.getArtifactVersionContent(GROUP, reenableId, "1")).thenReturn(StoredArtifactVersionDto.builder()
                .content(ContentHandle.create("{\"name\":\"a\",\"version\":\"1.0.0\"}")).build());
        doThrow(new RegistryStorageException("jdbc:postgresql://secret")).when(groups)
                .updateArtifactVersionState(eq(GROUP), eq(reenableId), eq("branch=latest"), eq(false), any());

        CreateArtifactResponse created = createdV1();
        when(groups.createArtifact(eq(GROUP), any(), eq(false), eq(false), any())).thenAnswer(inv -> switch (
                inv.getArgument(4, CreateArtifact.class).getArtifactId()) {
            case "k8s-mcp.team-a.conflict" -> throw new ArtifactAlreadyExistsException(GROUP, "c");
            case "k8s-mcp.team-a.secret" -> throw new RegistryStorageException("jdbc:postgresql://secret");
            case "k8s-mcp.team-a.bad" -> throw new RuleViolationException("bad", RuleType.VALIDITY, "FULL",
                    Set.of(new RuleViolation("Missing version", "/version")));
            case "k8s-mcp.team-a.invalid" -> throw new BadRequestException("http://secret-detail");
            default -> created;
        });
        when(toolImportHandler.importTools(eq(GROUP), eq("k8s-mcp.team-a.mcp-err"), any()))
                .thenThrow(new McpImportException(Reason.TIMEOUT, "The MCP server did not answer in time."));
        when(toolImportHandler.importTools(eq(GROUP), eq("k8s-mcp.team-a.sql-err"), any()))
                .thenThrow(new RegistryStorageException("jdbc:postgresql://secret"));
        when(toolImportHandler.importTools(eq(GROUP), eq("k8s-mcp.team-a.wae-cause"), any()))
                .thenThrow(new WebApplicationException("http://internal/mcp", new RuntimeException("conn")));

        var items = service.sync(GROUP, request(true)).getItems();
        assertEquals(List.of(AgentInventorySyncStatus.FAILED, AgentInventorySyncStatus.FAILED,
                AgentInventorySyncStatus.REJECTED, AgentInventorySyncStatus.FAILED, AgentInventorySyncStatus.FAILED,
                AgentInventorySyncStatus.CREATED, AgentInventorySyncStatus.CREATED, AgentInventorySyncStatus.CREATED,
                AgentInventorySyncStatus.FAILED, AgentInventorySyncStatus.FAILED, AgentInventorySyncStatus.MISSING),
                items.stream().map(r -> r.getStatus()).toList());
        assertNull(items.get(0).getVersion());
        assertEquals("An artifact with this ID already exists.", items.get(0).getError());
        assertEquals("The item content or metadata is invalid.", items.get(3).getError());
        assertNull(items.get(4).getVersion());
        assertFalse(items.get(1).getError().contains("jdbc:"));
        assertFalse(items.get(4).getError().contains("jdbc:"));
        assertEquals("The MCP server did not answer in time.", items.get(5).getToolImportError());
        assertFalse(items.get(6).getToolImportError().contains("jdbc:"));
        assertEquals("Importing tools from this MCP server failed.", items.get(7).getToolImportError());
        assertNull(items.get(8).getVersion());
        assertEquals("The artifact or version could not be found.", items.get(8).getError());
        assertFalse(items.get(9).getError().contains("jdbc:"));
        verify(toolImportHandler, never()).importTools(eq(GROUP), eq("k8s-mcp.team-a.conflict"), any());
        verify(groups).updateArtifactVersionState(eq(GROUP), eq("k8s-mcp.team-a.ok-missing"), eq("branch=latest"),
                eq(false), any());
    }

    @Test
    void abortsSyncOnReadOnlyAndAuthorizationErrors() {
        AgentInventorySyncRequest syncReq = request(false);
        AgentInventorySyncRequest toolsReq = request(true);
        when(source.list(eq(NS), anyMap(), eq(10))).thenReturn(List.of(item("one", "http://a/mcp")));
        for (RuntimeException fatal : List.of(new ReadOnlyStorageException("ro"), new ForbiddenException("f"),
                new RuntimeException(new UnauthorizedException("u")), new jakarta.ws.rs.ForbiddenException("403"))) {
            when(groups.createArtifact(eq(GROUP), any(), eq(false), eq(false), any())).thenThrow(fatal);
            assertThrows(fatal.getClass(), () -> service.sync(GROUP, syncReq));
        }
        when(groups.createArtifact(eq(GROUP), any(), eq(false), eq(false), any())).thenReturn(createdV1());
        when(toolImportHandler.importTools(any(), any(), any())).thenThrow(new jakarta.ws.rs.ForbiddenException("403"));
        assertThrows(jakarta.ws.rs.ForbiddenException.class, () -> service.sync(GROUP, toolsReq));
        when(source.list(any(), anyMap(), anyInt())).thenReturn(List.of());
        when(storage.searchArtifacts(any(), any(), any(), anyInt(), anyInt(), anyBoolean()))
                .thenReturn(ArtifactSearchResultsDto.builder().artifacts(List.of(candidate("k8s-mcp.team-a.ro"))).count(1).build());
        when(storage.getArtifactMetaData(GROUP, "k8s-mcp.team-a.ro")).thenThrow(new ReadOnlyStorageException("ro"));
        assertThrows(ReadOnlyStorageException.class, () -> service.sync(GROUP, syncReq));
    }

    private static CreateArtifactResponse createdV1() {
        VersionMetaData v1 = new VersionMetaData();
        v1.setVersion("1");
        CreateArtifactResponse created = new CreateArtifactResponse();
        created.setVersion(v1);
        return created;
    }

    private static AgentInventorySyncRequest request(boolean importTools) {
        AgentInventorySyncRequest r = new AgentInventorySyncRequest();
        r.setSource(AgentInventorySource.KUBERNETES_MCP_SERVERS);
        r.setNamespace(NS);
        r.setImportTools(importTools);
        return r;
    }

    private static InventoryItem item(String name, String url) {
        return new InventoryItem(NS + "/" + name, "k8s-mcp." + NS + "." + name, ArtifactType.MCP_SERVER, name, "d",
                "{\"name\":\"a\",\"version\":\"1.0.0\"}", url);
    }

    private static SearchedArtifactDto candidate(String id) {
        return SearchedArtifactDto.builder().artifactId(id).artifactType(ArtifactType.MCP_SERVER).build();
    }

    private void stubManaged(String id, String externalId, VersionState state, boolean missingCandidate) {
        when(storage.getArtifactMetaData(GROUP, id)).thenReturn(ArtifactMetaDataDto.builder().labels(Map.of(
                AgentInventoryLabels.SOURCE, "KUBERNETES_MCP_SERVERS", AgentInventoryLabels.SCOPE, NS,
                AgentInventoryLabels.EXTERNAL_ID, externalId)).build());
        if (missingCandidate) {
            when(source.artifactId(NS, externalId)).thenReturn(id);
        }
        if (state != null) {
            when(storage.getBranchTip(new GA(GROUP, id), BranchId.LATEST, RetrievalBehavior.ALL_STATES))
                    .thenReturn(new GAV(GROUP, id, "1"));
            when(storage.getArtifactVersionMetaData(GROUP, id, "1"))
                    .thenReturn(ArtifactVersionMetaDataDto.builder().state(state).build());
        }
    }
}
