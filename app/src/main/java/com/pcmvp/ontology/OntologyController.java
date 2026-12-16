package com.pcmvp.ontology;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/ontology")
public class OntologyController {

    private final OntologyService ontology;

    public OntologyController(OntologyService ontology) {
        this.ontology = ontology;
    }

    @GetMapping("/tree")
    public Object tree() {
        return ontology.tree();
    }

    @PostMapping("/categories")
    public Object createCategory(@RequestBody Map<String, String> body) {
        return ontology.createCategory(body.get("name"));
    }

    @PutMapping("/categories/{id}")
    public Object renameCategory(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ontology.renameCategory(id, body.get("name"));
    }

    @DeleteMapping("/categories/{id}")
    public void deleteCategory(@PathVariable Long id) {
        ontology.deleteCategory(id);
    }

    @PostMapping("/libraries")
    public Object createLibrary(@RequestBody Map<String, Object> body) {
        Object categoryId = body.get("categoryId");
        Long id = categoryId == null ? null : Long.valueOf(categoryId.toString());
        Object description = body.get("description");
        return ontology.createLibrary(id, text(body.get("name")),
                description == null ? null : description.toString(),
                text(body.get("scenario")), text(body.get("leaseSegment")));
    }

    @GetMapping
    public Object list() {
        return ontology.list();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
