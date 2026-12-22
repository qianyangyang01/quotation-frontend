package com.milano.quotation.logistics;

/** Explicitly reviewed producer versions; publication still revalidates rows and billing. */
final class LogisticsParserCompatibility {
    static final String SEPTEMBER_29 = "wanbang-yanwen-express-2026.09.29-v3";
    private static final java.util.Set<String> REVIEWED_VERSIONS=java.util.Set.of(
        "huahai-minimum-2026.12.21-v44",
        "weight-boundaries-2026.12.21-v43","weight-compat-2026.12.20-v42","jitong-za-ddp-2026.12.16-v41","sf-rate-audit-2026.12.15-v40","sf-import-resilience-2026.12.15-v39","sf-next-discount-2026.12.15-v38","fanzhirun-kuailv-cents-2026.12.11-v37","sf-ph-uniform-2026.12.07-v36","huahai-marked-minimum-2026.12.07-v34","yunsudi-cosmetics-2026.12.01-v32","postal-9610-actual-weight-2026.11.30-v31",
        "wuyou-brazil-general-2026.11.26-v30",
        "wanbang-specialb-sensitive-name-2026.11.21-v26", "yanwen-japan-first-next-2026.11.21-v27", "yunexpress-japan-first-next-2026.11.23-v28", "baizhou-actual-freight-2026.11.24-v29",
        "jitong-custom-minimum-2026.11.19-v25","baizhou-bz503-2026.11.16-v20","fanzhirun-us-2026.11.16-v21","sf-europe-bulky-2026.11.16-v22","fanzhirun-product-blocks-2026.11.18-v23","mutable-product-identities-2026.11.19-v24",
        "kuailv-us-sensitive-2026.11.10-v16","kuailv-us-special-line-2026.11.10-v17","kuailv-eu-special-2026.11.11-v18",
        SEPTEMBER_29,"wanbang-preferred-clothing-2026.11.09-v15","yanwen-october-layout-2026.10.04-v1","shared-source-layout-2026.10.04-v2","shared-source-layout-2026.10.09-v3","shared-source-layout-2026.10.12-v4","rongding-product-cells-2026.10.16-v5","sf-duplicate-operation-fee-2026.10.17-v6","confirmed-source-billing-2026.10.17-v7","qiaojie-carrier-code-2026.10.17-v8","source-effective-date-2026.10.19-v9","tongyou-epacket-2026.10.19-v10","jieyitongda-israel-2026.10.28-v13","sf-sensitive-latest-weight-2026.11.02-v14");
    private LogisticsParserCompatibility() {}

    static String blockingReason(String version) {
        // October changes recognize additional source layouts without changing the persisted
        // pricing contract. Keep the original producer version in both source and audit data.
        if (version == null || version.isBlank()) return "草稿缺少解析器版本，不能自动发布，请重新导入原表";
        if (REVIEWED_VERSIONS.contains(version)||"source-date-reference-2026.10.20-v11".equals(version)||"source-date-reference-2026.10.26-wanbang-preferred-v12".equals(version)||LogisticsSourceParser.VERSION.equals(version)) return "";
        return "草稿解析器版本尚未验证兼容性，请重新导入原表后发布";
    }
}
