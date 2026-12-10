package cn.edu.idle.trade.catalog;

import java.util.List;
import java.util.Map;

public record SelectionRequest(String category, String catalogVersion, String skuId,
                               Map<String, List<String>> selections) {}
