package com.stockflow.platform;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OpenApiContractTest {
    @Test void allReferencesResolveAndMilestoneTwoBusinessOperationsRequireBearerAuthentication() throws Exception {
        Map<String,Object> document = load();
        assertThat(document.get("openapi")).isEqualTo("3.1.1");
        List<String> references = new ArrayList<>();
        collectReferences(document,references);
        for (String reference : references) resolve(document,reference);

        Map<String,Object> paths = map(document.get("paths"));
        for (var entry : paths.entrySet()) {
            String pathName = entry.getKey().toString();
            if (!List.of("/api/categories", "/api/units", "/api/products", "/api/suppliers",
                    "/api/supplier-offers", "/api/warehouses", "/api/product-warehouse-mappings", "/api/inventory",
                    "/api/purchase-orders", "/api/goods-receipts", "/api/customers", "/api/sales-orders",
                    "/api/warehouse-transfers", "/api/dashboard", "/api/alerts", "/api/reports", "/api/audit", "/api/settings")
                    .stream().anyMatch(pathName::startsWith)) continue;
            Map<String,Object> path = map(entry.getValue());
            for (var operation : path.entrySet()) {
                if (!List.of("get","post","put","patch","delete").contains(operation.getKey())) continue;
                Map<String,Object> details = map(operation.getValue());
                List<Map<String,Object>> security = (List<Map<String,Object>>) details.get("security");
                assertThat(security).as("%s %s security",operation.getKey(),entry.getKey()).isNotNull();
                assertThat(security).anySatisfy(requirement -> assertThat(requirement).containsKey("bearerAuth"));
            }
        }
    }

    private static Map<String,Object> load() throws Exception {
        String source=Files.readString(Path.of("..","docs","api","openapi.yaml"));
        return map(new Yaml(new SafeConstructor(new LoaderOptions())).load(source));
    }

    private static void collectReferences(Object value,List<String> references) {
        if(value instanceof Map<?,?> object) {
            object.forEach((key,child)->{
                if("$ref".equals(key)) references.add(child.toString());
                else collectReferences(child,references);
            });
        } else if(value instanceof List<?> values) values.forEach(child->collectReferences(child,references));
    }

    private static void resolve(Map<String,Object> document,String reference) {
        assertThat(reference).startsWith("#/");
        Object current=document;
        for(String part:reference.substring(2).split("/")) {
            assertThat(current).as("reference %s parent",reference).isInstanceOf(Map.class);
            Map<?,?> parent=(Map<?,?>)current;
            assertThat(parent.containsKey(part)).as("reference %s contains %s",reference,part).isTrue();
            current=parent.get(part);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> map(Object value) { return (Map<String,Object>)value; }
}
