package com.milano.quotation.quote;
import com.milano.quotation.common.ApiResponse;
import com.milano.quotation.common.AppException;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@RestController @RequestMapping("/api/v1/fob-pricing")
public class FobPricingController {
    private final FobQuotation pricing;
    public FobPricingController(FobQuotation pricing){this.pricing=pricing;}
    @GetMapping("/{sku}") @PreAuthorize("hasAuthority('PERM_quote')") @Transactional
    ApiResponse<JsonNode> get(@PathVariable String sku,@RequestParam String source,@RequestParam String classification,
                              @RequestParam(defaultValue="false") boolean zeroPointAware){
        var product = pricing.classifiedProduct(sku,source,classification);
        if (!zeroPointAware && FobPricing.zeroPointAdjustment(product)) {
            // The older rebate page assumes 10% whenever invoice type is missing.
            if (product.at("/invoicePricing/verificationRequired").asBoolean())
                throw AppException.conflict("此SKU票点为0%，报价按1%计算，票类型待核实。请保留当前编辑，另开新版报价页查询此SKU。");
            ((tools.jackson.databind.node.ArrayNode) product.path("notices")).add("采购票点为0%，本次计价的1%仅为报价加成，采购资料保持原值。");
        }
        return ApiResponse.ok(product);
    }
}
