package io.apicurio.registry.cli;

import io.apicurio.registry.cli.admin.AdminCommand;
import io.apicurio.registry.cli.agent.AgentCommand;
import io.apicurio.registry.cli.artifact.ArtifactCommand;
import io.apicurio.registry.cli.auth.LoginCommand;
import io.apicurio.registry.cli.auth.LogoutCommand;
import io.apicurio.registry.cli.content.ContentCommand;
import io.apicurio.registry.cli.config.ConfigPropertyCommand;
import io.apicurio.registry.cli.context.ContextCommand;
import io.apicurio.registry.cli.gitops.GitOpsCommand;
import io.apicurio.registry.cli.globalrule.GlobalRuleCommand;
import io.apicurio.registry.cli.group.GroupCommand;
import io.apicurio.registry.cli.mcp.McpCommand;
import io.apicurio.registry.cli.reference.ReferenceCommand;
import io.apicurio.registry.cli.rolemapping.RoleMappingCommand;
import io.apicurio.registry.cli.search.SearchCommand;
import io.apicurio.registry.cli.serverconfig.ServerConfigCommand;
import io.quarkus.picocli.runtime.annotations.TopCommand;
import lombok.Getter;
import picocli.CommandLine.Command;

import static picocli.CommandLine.Option;
import static picocli.CommandLine.ScopeType.INHERIT;

@TopCommand
@Command(
        name = "acr",
        description = "{{product-name}} — manage schemas and APIs from the command line. Currently unstable; its arguments and behavior are subject to backwards-incompatible changes.",
        header = {
                "   ___        _              _",
                "  / _ | ___  (_)_____ ______(_)__",
                " / __ |/ _ \\/ / __/ // / __/ / _ \\",
                "/_/ |_/ .__/_/\\__/\\_,_/_/ /_/\\___/",
                "     /_/"
        },
        subcommands = {
                AdminCommand.class,
                AgentCommand.class,
                ArtifactCommand.class,
                ConfigPropertyCommand.class,
                ContentCommand.class,
                ContextCommand.class,
                GitOpsCommand.class,
                GlobalRuleCommand.class,
                GroupCommand.class,
                InstallCommand.class,
                LoginCommand.class,
                LogoutCommand.class,
                McpCommand.class,
                ReferenceCommand.class,
                RoleMappingCommand.class,
                SearchCommand.class,
                ServerConfigCommand.class,
                UpdateCommand.class,
                VersionCommand.class
        },
        exitCodeListHeading = "Exit Codes:%n",
        exitCodeList = {
                "0: Successful execution.",
                "1: Application error.",
                "2: Input validation error.",
                "3: {{product-name}} server error."
        }
)
public class Acr {

    @Option(
            names = {"--verbose"},
            description = "Enable verbose output, including the raw request and response of every Registry call.",
            scope = INHERIT
    )
    @Getter
    private boolean verbose;

    @Option(
            names = {"-h", "--help"},
            description = "Print a help message and exit.",
            usageHelp = true,
            scope = INHERIT
    )
    private boolean _ignored;
}
