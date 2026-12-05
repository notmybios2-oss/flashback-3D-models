package com.flashbackgltf.gradle;

import java.util.List;

import org.gradle.api.tasks.Internal;
import org.gradle.process.CommandLineArgumentProvider;

/**
 * Passes {@code -Dflashbackgltf.repoRoot=<abs path>} to the test JVM without making the absolute
 * path part of the build cache key ({@link Internal}), so cached test results are reused across
 * {@code .worktrees/*} checkouts. Lives in buildSrc (not build.gradle) because classes and closures
 * defined in a build script get a checkout-specific implementation hash, which defeats the cache.
 */
public class RepoRootArgumentProvider implements CommandLineArgumentProvider {
    private final String root;

    public RepoRootArgumentProvider(String root) {
        this.root = root;
    }

    @Internal
    public String getRoot() {
        return root;
    }

    @Override
    public Iterable<String> asArguments() {
        return List.of("-Dflashbackgltf.repoRoot=" + root);
    }
}
