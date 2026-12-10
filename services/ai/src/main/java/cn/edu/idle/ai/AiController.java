package cn.edu.idle.ai;

import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.common.RequestTraceFilter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class AiController {
    private final AiService ai;
    private final AdvisorService advisor;
    public AiController(AiService ai, AdvisorService advisor) { this.ai=ai; this.advisor=advisor; }
    @PostMapping("/api/ai/drafts")
    public Draft draft(@RequestBody DraftRequest request) { return ai.draft(request,RequestTraceFilter.requestId()); }
    @PostMapping("/api/ai/drafts/audit")
    public AuditResult audit(@RequestBody AuditRequest request) { return ai.audit(request,RequestTraceFilter.requestId()); }
    @PostMapping("/api/ai/quotes")
    public QuoteCard quote(@RequestBody Selection request) { return ai.quote(request,RequestTraceFilter.requestId()); }
    @PostMapping("/api/ai/advisor")
    public AdvisorResponse advisor(@RequestBody AdvisorRequest request) { return advisor.advise(request,RequestTraceFilter.requestId()); }
    @ExceptionHandler(SelectionRejected.class)
    public ResponseEntity<?> missing(SelectionRejected rejected) { return ResponseEntity.unprocessableEntity().body(rejected.details()); }
}
