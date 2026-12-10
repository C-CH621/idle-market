package cn.edu.idle.ai;

import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.common.DraftRules;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;

/**
 * Semantic fact and safety guardrail for multi-style natural-language listing drafts.
 * Allows natural prose while strictly rejecting missing defects/accessories, altered unknown
 * states, fabricated unselected accessories, wrong config specs, and misleading promises.
 */
final class DraftValidator {
    private final ObjectMapper json;

    DraftValidator(ObjectMapper json) {
        this.json = json.copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    static String line(Fact fact) {
        return DraftRules.factLine(fact);
    }

    DraftText validate(String content, Facts facts) {
        try {
            var root = json.readTree(content);
            if (root == null || !root.isObject() || root.size() != 2
                || !root.path("title").isTextual() || !root.path("description").isTextual()) {
                throw rejected();
            }
            String title = root.path("title").asText().strip();
            String description = root.path("description").asText().strip();
            if (title.isEmpty() || title.length() > 160 || description.length() < 20 || description.length() > 4000) {
                throw rejected();
            }
            var outcome = DraftRules.audit(facts, null, title, description, null, false);
            if (!outcome.passed()) {
                throw rejected();
            }
            return new DraftText(title, description);
        } catch (ModelFailure expected) {
            throw expected;
        } catch (Exception invalid) {
            throw rejected();
        }
    }

    private ModelFailure rejected() {
        return new ModelFailure("DRAFT_INVALID_OR_UNSAFE");
    }
}
