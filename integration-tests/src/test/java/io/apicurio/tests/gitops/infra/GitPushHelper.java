package io.apicurio.tests.gitops.infra;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.PullCommand;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.SshTransport;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.sshd.JGitKeyCache;
import org.eclipse.jgit.transport.sshd.ServerKeyDatabase;
import org.eclipse.jgit.transport.sshd.SshdSessionFactory;
import org.eclipse.jgit.transport.sshd.SshdSessionFactoryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.Collections;
import java.util.List;

public class GitPushHelper implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(GitPushHelper.class);

    private final String remoteUrl;
    private final SshdSessionFactory sshSessionFactory;
    private final TransportConfigCallback transportCallback;
    private final Path sshConfigDir;
    private Git git;
    private Path workDir;

    public GitPushHelper(String remoteUrl) {
        this.remoteUrl = remoteUrl;
        this.sshSessionFactory = null;
        this.transportCallback = null;
        this.sshConfigDir = null;
    }

    public GitPushHelper(String remoteUrl, Path privateKeyPath) {
        this.remoteUrl = remoteUrl;
        if (privateKeyPath != null) {
            this.sshConfigDir = createSshConfigDir(privateKeyPath);
            this.sshSessionFactory = buildSshSessionFactory(sshConfigDir);
            this.transportCallback = transport -> {
                if (transport instanceof SshTransport sshTransport) {
                    sshTransport.setSshSessionFactory(sshSessionFactory);
                }
            };
        } else {
            this.sshConfigDir = null;
            this.sshSessionFactory = null;
            this.transportCallback = null;
        }
    }

    private static Path createSshConfigDir(Path privateKeyPath) {
        try {
            final Path dir = Files.createTempDirectory("gitops-jgit-ssh-");
            final Path targetKey = dir.resolve("id_ed25519");
            Files.copy(privateKeyPath, targetKey);
            targetKey.toFile().setReadable(true, true);
            targetKey.toFile().setWritable(true, true);
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static SshdSessionFactory buildSshSessionFactory(Path sshDir) {
        return new SshdSessionFactoryBuilder()
                .setPreferredAuthentications("publickey")
                .setHomeDirectory(sshDir.getParent().toFile())
                .setSshDirectory(sshDir.toFile())
                .setDefaultIdentities(dir -> List.of(sshDir.resolve("id_ed25519")))
                .setDefaultKnownHostsFiles(dir -> Collections.emptyList())
                // Trust all host keys — safe only for ephemeral Testcontainers SSH endpoints
                .setServerKeyDatabase((homeDir, ssh) -> new ServerKeyDatabase() {
                    @Override
                    public List<PublicKey> lookup(String connectAddress,
                            InetSocketAddress remoteAddress, Configuration config) {
                        return Collections.emptyList();
                    }

                    @Override
                    public boolean accept(String connectAddress,
                            InetSocketAddress remoteAddress, PublicKey serverKey,
                            Configuration config, CredentialsProvider provider) {
                        return true;
                    }
                })
                .build(new JGitKeyCache());
    }

    private void ensureCloned() throws GitAPIException, IOException, URISyntaxException {
        if (git != null) {
            return;
        }
        workDir = Files.createTempDirectory("gitops-push-");
        LOGGER.info("Cloning {} to {}", remoteUrl, workDir);

        if (transportCallback != null) {
            initForPushMode();
        } else {
            cloneFromRemote();
        }
    }

    private void cloneFromRemote() throws GitAPIException, URISyntaxException {
        git = Git.cloneRepository()
                .setURI(remoteUrl)
                .setDirectory(workDir.toFile())
                .setBranch("main")
                .call();
        git.remoteSetUrl()
                .setRemoteName("origin")
                .setRemoteUri(new URIish(remoteUrl))
                .call();
    }

    private void initForPushMode() throws GitAPIException, URISyntaxException {
        LOGGER.info("Push mode: initializing local repo for {}", remoteUrl);
        git = Git.init()
                .setDirectory(workDir.toFile())
                .setInitialBranch("main")
                .call();
        git.remoteAdd()
                .setName("origin")
                .setUri(new URIish(remoteUrl))
                .call();
    }

    public void addFile(String path, String content) throws Exception {
        ensureCloned();
        final Path file = workDir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        git.add().addFilepattern(path).call();
    }

    public void removeFile(String path) throws Exception {
        ensureCloned();
        git.rm().addFilepattern(path).call();
    }

    public void pushCommit(String message) throws Exception {
        ensureCloned();
        if (git.getRepository().findRef("refs/remotes/origin/main") != null) {
            final PullCommand pull = git.pull().setRemote("origin");
            if (transportCallback != null) {
                pull.setTransportConfigCallback(transportCallback);
            }
            pull.call();
        }
        git.commit().setMessage(message)
                .setAuthor("test", "test@apicurio.io")
                .call();
        final PushCommand push = git.push().setRemote("origin");
        if (transportCallback != null) {
            push.setTransportConfigCallback(transportCallback);
        }
        final var result = push.call();
        LOGGER.info("Push result: {}", result);
    }

    @Override
    public void close() {
        if (git != null) {
            git.close();
        }
        if (sshSessionFactory != null) {
            sshSessionFactory.close();
        }
        GitOpsTestFixture.deleteTempDir(workDir);
        GitOpsTestFixture.deleteTempDir(sshConfigDir);
    }
}
