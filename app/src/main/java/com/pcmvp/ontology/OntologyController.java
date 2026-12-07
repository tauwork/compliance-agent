package com.pcmvp.ontology;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ontology")
public class OntologyController {

    private final OntologyService ontology;

    public OntologyController(OntologyService ontology) {
        this.ontology = ontology;
    }

    @GetMapping
    public Object list() {
        return ontology.list();
    }
}
