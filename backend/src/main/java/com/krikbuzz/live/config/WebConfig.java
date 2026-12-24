package com.krikbuzz.live.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AppProperties properties;

    public WebConfig(AppProperties properties) {
        this.properties = properties;
    }

    @Bean
    public WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> mimeMappingsCustomizer() {
        return factory -> {
            MimeMappings mappings = new MimeMappings(MimeMappings.DEFAULT);
            mappings.add("webmanifest", "application/manifest+json");
            mappings.add("js", "text/javascript");
            mappings.add("mjs", "text/javascript");
            mappings.add("svg", "image/svg+xml");
            factory.setMimeMappings(mappings);
        };
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> origins = properties.getCors().getOriginList();
        if (!origins.isEmpty()) {
            registry.addMapping("/api/**")
                    .allowedOrigins(origins.toArray(String[]::new))
                    .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                    .allowedHeaders("*")
                    .allowCredentials(true);
        }
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path distDir = resolveFrontendDist(properties.getFrontendDist());
        String[] locations = distDir != null
                ? new String[]{distDir.toUri().toString(), "classpath:/static/"}
                : new String[]{"classpath:/static/"};

        // Never cache service worker or manifest aggressively so PWA updates take effect immediately
        registry.addResourceHandler("/sw.js", "/manifest.webmanifest")
                .addResourceLocations(locations)
                .setCacheControl(CacheControl.noCache());

        registry.addResourceHandler("/**")
                .addResourceLocations(locations)
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        if (resourcePath.equals("api") || resourcePath.startsWith("api/")
                                || resourcePath.equals("ws") || resourcePath.startsWith("ws/")) {
                            return null;
                        }
                        Resource requested = location.createRelative(resourcePath);
                        if (requested.exists() && requested.isReadable()) {
                            return requested;
                        }
                        // SPA fallback for client-side routes without a file extension
                        String lastSegment = resourcePath.contains("/")
                                ? resourcePath.substring(resourcePath.lastIndexOf('/') + 1)
                                : resourcePath;
                        if (lastSegment.contains(".")) {
                            return null;
                        }
                        if (distDir != null) {
                            Path indexFile = distDir.resolve("index.html");
                            if (Files.isRegularFile(indexFile)) {
                                return new FileSystemResource(indexFile);
                            }
                        }
                        ClassPathResource classpathIndex = new ClassPathResource("static/index.html");
                        return classpathIndex.exists() ? classpathIndex : null;
                    }
                });
    }

    public static Path resolveFrontendDist(String configuredPath) {
        if (configuredPath != null && !configuredPath.isBlank()) {
            Path p = Path.of(configuredPath.trim()).toAbsolutePath().normalize();
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        List<Path> candidates = List.of(
                Path.of("frontend", "dist"),
                Path.of("..", "frontend", "dist")
        );
        for (Path candidate : candidates) {
            if (Files.isDirectory(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }
}
