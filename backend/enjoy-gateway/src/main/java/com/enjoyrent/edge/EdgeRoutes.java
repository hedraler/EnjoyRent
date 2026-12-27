package com.enjoyrent.edge;

import com.enjoyrent.transport.*;
import com.enjoyrent.discovery.ServiceTargets;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.util.StringUtils;

@Configuration
public class EdgeRoutes {
    @Bean
    ServiceDirectory services(@Value("${MS_ENV}") String env,@Value("${MS_KEY_DIR}") Path keys) {
        return new ServiceDirectory(env,"gateway",keys);
    }
    @Bean
    Trust trust(ServiceDirectory services) throws Exception {return new Trust(services);}

    @Bean
    RouteLocator routes(RouteLocatorBuilder locator, ServiceTargets targets, EdgeIdentity identity,
                        java.util.Optional<EdgeFlow> flow) throws IOException {
        var paths=new java.util.LinkedHashMap<String,String>();
        var builder=locator.routes();
        var lines=new ClassPathResource("routes.tsv").getContentAsString(StandardCharsets.UTF_8).lines().toList();
        int index=0;
        for (String line:lines) {
            if(line.isBlank())continue;
            String[] parts=line.split("\t");
            var method=HttpMethod.valueOf(parts[0]);
            String path=parts[1];
            boolean posts=parts[2].equals("promotion|search");
            for(String name:parts[2].split("[|]")) {
                String uri=targets.route(name,path);
                String id=name+"-"+ ++index;
                paths.put(id,path);
                builder.route(id,r->r.method(method).and().path(false,path)
                        .and().predicate(e -> !posts || name.equals("search")==StringUtils.hasText(
                                e.getRequest().getQueryParams().getFirst("q")))
                        .filters(f->f.preserveHostHeader().filter(identity.forward(name,path))).uri(uri));
            }
        }
        flow.ifPresent(rules->rules.install(paths));
        return builder.build();
    }
}
