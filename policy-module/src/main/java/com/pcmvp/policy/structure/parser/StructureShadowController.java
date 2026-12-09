package com.pcmvp.policy.structure.parser;

import com.pcmvp.policy.structure.parser.persist.ShadowPersistService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Phase 1 shadow 接口。
 *
 * <p>GET  /api/policies/{id}/structure/shadow?profile=...
 * <p>POST /api/policies/{id}/structure/shadow/persist?profile=...
 * <p>GET  /api/policies/{id}/structure/shadow/nodes
 * <p>GET  /api/policies/structure/shadow/profiles
 *
 * <p>默认开启；设置 app.structure.parser.shadow-enabled=false 可关闭。
 * <p>不写 clause_item，不影响生产预审。
 */
@RestController
@RequestMapping("/api/policies")
public class StructureShadowController {

    private final ShadowParseService service;
    private final ShadowPersistService persistService;

    @Value("${app.structure.parser.shadow-enabled:true}")
    private boolean enabled;

    public StructureShadowController(ShadowParseService service, ShadowPersistService persistService) {
        this.service = service;
        this.persistService = persistService;
    }

    @GetMapping("/{id}/structure/shadow")
    public ShadowParseResult shadow(@PathVariable Long id,
                                    @RequestParam(required = false) String profile) {
        requireEnabled();
        try {
            return service.parsePolicy(id, profile);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @PostMapping("/{id}/structure/shadow/persist")
    public ShadowPersistService.PersistSummary persist(@PathVariable Long id,
                                                       @RequestParam(required = false) String profile) {
        requireEnabled();
        try {
            return persistService.persist(id, profile);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @GetMapping("/{id}/structure/shadow/nodes")
    public ShadowPersistService.PersistedView nodes(@PathVariable Long id) {
        requireEnabled();
        ShadowPersistService.PersistedView view = persistService.latest(id);
        if (view == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no shadow run for policy " + id);
        }
        return view;
    }

    @GetMapping("/structure/shadow/profiles")
    public List<String> profiles() {
        requireEnabled();
        return service.profiles().codes();
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "structure shadow disabled");
        }
    }
}
