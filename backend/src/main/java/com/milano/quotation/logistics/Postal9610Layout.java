package com.milano.quotation.logistics;

import java.util.List;
import java.util.Map;

/** Reviewed PK0036 layout. Rates and per-parcel charges always come from the uploaded workbook. */
final class Postal9610Layout {
    private Postal9610Layout() {}

    static final List<Double> BOUNDS = List.of(0.0, 0.1, 0.2, 0.7, 5.0);
    static final Map<String,String> REQUIRED = Map.ofEntries(
            Map.entry("A1", "安徽E速宝9610直发(下单代码：PK0036)"),
            Map.entry("F1", "需客户申请提供DXP ID"),
            Map.entry("A2", "重量段"),
            Map.entry("D2", "操作费 （RMB/票）"),
            Map.entry("E2", "运费  （RMB/KG）"),
            Map.entry("A3", "0<W≤0.1KG（首重50g）"),
            Map.entry("A4", "0.1<W≤0.2KG"),
            Map.entry("A5", "0.2<W≤0.7KG"),
            Map.entry("A6", "0.7<W≤5KG"),
            Map.entry("A8", "计费说明：实际重量*公斤数+单件操作费（E速宝面单）"),
            Map.entry("B9", "1）6-12个工作日。"),
            Map.entry("B10", "1）以上为含油，RMB报价。"),
            Map.entry("B11", "1）计费重：包裹实际重量和体积重量相比，取较大者计算(体积重量计算方式为:长*宽*高cm/8000=KG)；最低计费重50g."),
            Map.entry("B12", "2）0.05KG≤ W ≤ 5KG。"),
            Map.entry("B13", "3)材积重量除8000，计全泡。"),
            Map.entry("B14", "1）最小尺寸限制：常规包裹，15×10×2cm。"),
            Map.entry("B15", "2）最大尺寸限制：单边长≤55CM。"),
            Map.entry("B16", "3）不接受圆筒状等不规则产品，若有发货，需额外收取30RMB/票的处理费"),
            Map.entry("B17", "4）单边超45cm，55cm内每票加收30元，单边超55CM不收。三边累计超90CM加收90元/票，超105cm不收。"),
            Map.entry("B18", "1）只接普货。"),
            Map.entry("B21", "1）美国本土通邮，不包括阿拉斯加、波多黎各、夏威夷、关岛、等地区。"),
            Map.entry("B22", "2）不接受PO.BOX和军事地址 。"));
}
