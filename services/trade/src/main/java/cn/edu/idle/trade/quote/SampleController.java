package cn.edu.idle.trade.quote;

import java.io.IOException;
import cn.edu.idle.common.RequestTraceFilter;
import org.slf4j.*;
import org.springframework.web.bind.annotation.*;

/** Service-token protected maintenance; Nginx never exposes /internal/. */
@RestController
@RequestMapping("/internal/samples")
public class SampleController {
    private static final Logger LOG = LoggerFactory.getLogger(SampleController.class);
    private final MockPriceStore store;
    public SampleController(MockPriceStore store) { this.store = store; }
    @GetMapping
    public MockPriceStore.Snapshot snapshot() { return store.snapshot(); }
    @PostMapping("/reload")
    public MockPriceStore.Snapshot reload() throws IOException {
        var result = store.reload();
        LOG.info("requestId={} event=samples_reloaded sampleVersion={} count={} source={}",
            RequestTraceFilter.requestId(), result.sampleVersion(), result.count(), result.source());
        return result;
    }
}
