package io.papermc.paper.plugin.loader.library.impl;

public class MavenLibraryResolver implements io.papermc.paper.plugin.loader.library.ClassPathLibrary {
    public static final java.lang.String MAVEN_CENTRAL_DEFAULT_MIRROR = null;
    private static final java.util.List<java.lang.String> MAVEN_CENTRAL_URLS = null;
    private static final org.slf4j.Logger LOGGER = null;
    private final org.eclipse.aether.RepositorySystem repository = null;
    private final org.eclipse.aether.DefaultRepositorySystemSession session = null;
    private final java.util.List<org.eclipse.aether.repository.RemoteRepository> repositories = null;
    private final java.util.List<org.eclipse.aether.graph.Dependency> dependencies = null;
    public MavenLibraryResolver() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void addDependency(org.eclipse.aether.graph.Dependency p0) { throw new UnsupportedOperationException("stub"); }
    public void addRepository(org.eclipse.aether.repository.RemoteRepository p0) { throw new UnsupportedOperationException("stub"); }
    public void register(io.papermc.paper.plugin.loader.library.LibraryStore p0) throws io.papermc.paper.plugin.loader.library.LibraryLoadingException { throw new UnsupportedOperationException("stub"); }
    private static java.lang.String getDefaultMavenCentralMirror() { throw new UnsupportedOperationException("stub"); }
}
