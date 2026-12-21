package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.parsers.DocumentBuilderFactory;

/** Original workbooks are evidence, never executable instructions. No macros/evaluator/network. */
@Service
public class LogisticsSourceParser {
    public static final String VERSION="huahai-minimum-2026.12.21-v44";
    private static final Set<String> HUAHAI_CONFIRMED_UNMARKED_COUNTRIES = Set.of(
            "阿根廷", "塞浦路斯", "印度", "印度尼西亚", "墨西哥", "菲律宾", "新加坡", "土耳其", "俄罗斯", "韩国", "泰国");
    private static final Pattern HUAHAI_MARKED_WEIGHT_CLAUSE = Pattern.compile(
            "(?iu)标记【限制20[\\s\\p{Zs}]*kg】对应的国家可走2-20[\\s\\p{Zs}]*kg的产品，起重2[\\s\\p{Zs}]*kg，具体尺寸另询");
    private static final Pattern HUAHAI_WEIGHT_MARK = Pattern.compile("(?i)限制[\\s\\p{Zs}]*20[\\s\\p{Zs}]*kg");
    private static boolean hasSeparateWeightMark(String value) {
        return HUAHAI_WEIGHT_MARK.matcher(HUAHAI_MARKED_WEIGHT_CLAUSE.matcher(value).replaceAll("")).find();
    }
    private static final String SFYD_COSMETICS="全球专线化妆品";
    public static final long MAX_FILE_BYTES=100L*1024*1024;
    public static final int MAX_PRICE_ROWS_PER_SHEET=500;
    public static final List<String> PROVIDERS=List.of("花海","容鼎","通邮","万邦","云速递","递四方","极通环球","云途","燕文","顺丰","闪电猴","急速国际","顺友","快驴","帆之润","无忧物流");
    public static final List<String> EXTRA_HEADERS=List.of("物流商","渠道名称","货物属性","币种","计费方式","起点包含","终点包含","发货区域","计费进位KG","规则备注","来源表","来源行","待适配原因","干线费每KG","分段进位KG");
    private static final Pattern NUM=Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
    private static final Pattern DATE_METADATA=Pattern.compile("(?i)^(?:(?:生效时间|生效日期|生效日|effective\\s*(?:date|from))\\s*[:：]?\\s*)?(?:19|20)\\d{2}\\s*[-/.年]\\s*\\d{1,2}\\s*[-/.月]\\s*\\d{1,2}\\s*日?(?:\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)?$");
    private static final Pattern DATE_LABEL=Pattern.compile("(?i)^(?:生效时间|生效日期|生效日|effective\\s*(?:date|from))\\s*[:：]?$");
    private static final Pattern RANGE=Pattern.compile("^([0-9.]+)(<=|<)(?:W|重量)(<=|<)([0-9.]+)$",Pattern.CASE_INSENSITIVE);
    private static final Pattern ETA_RANGE=Pattern.compile("(?<![0-9])([0-9]{1,3})\\s*[-—–~～至]\\s*([0-9]{1,3})\\s*(?:个)?(?:工作日|天)(?![0-9])");
    private static final Pattern ETA_CELL=Pattern.compile("(?i)^(?:(?:参考|全段|全程|预计|运输|派送|签收)?时效\\s*[:：]?\\s*)?"
            +"([0-9]{1,3})(?:\\s*(?:-{1,2}|[—–~～至])\\s*([0-9]{1,3}))?\\s*"
            +"((?:个)?(?:工作日|自然日|天|日)|[（(](?:个)?(?:工作日|自然日|天|日)[)）]|(?:business\\s+|working\\s+)?days?)?$");
    private static final List<String> HEADER_FIELDS=List.of("country","countryCode","continent","channel","productCode","minimumWeight","billingStep","weightFrom","weightTo","weightRange","settlementRate","pricePerKg","firstWeightPrice","nextWeightPrice","registrationFee","linehaulPerKg","originRegion","zone","eta","notes");
    private static final Map<String,String> COUNTRIES=countries();
    private final ObjectMapper mapper;
    private final LogisticsWorkbookService standard;
    private final LogisticsParserAliases aliases;
    @Autowired public LogisticsSourceParser(ObjectMapper mapper,LogisticsWorkbookService standard,LogisticsParserAliases aliases){this.mapper=mapper;this.standard=standard;this.aliases=aliases;}
    LogisticsSourceParser(ObjectMapper mapper,LogisticsWorkbookService standard){this(mapper,standard,new LogisticsParserAliases());}

    public synchronized ObjectNode parse(byte[] bytes,String filename) {
        return parse(bytes,filename,new CompanyChannelScope(mapper.createObjectNode().put("enabled",false)));
    }
    public synchronized ObjectNode parse(byte[] bytes,String filename,CompanyChannelScope scope) {
        return parseWorkbook(bytes,filename,scope,false);
    }

    // Only the review workflow can persist blocked channels and show their evidence.
    // Validation and other strict callers must still receive malformed-input exceptions.
    synchronized ObjectNode parseForReview(byte[] bytes,String filename,CompanyChannelScope scope) {
        return parseWorkbook(bytes,filename,scope,true);
    }

    private ObjectNode parseWorkbook(byte[] bytes,String filename,CompanyChannelScope scope,boolean review) {
        if(bytes.length==0 || bytes.length>MAX_FILE_BYTES || filename==null || !filename.toLowerCase(Locale.ROOT).matches(".*\\.xlsx?$"))
            throw AppException.unprocessable("单个物流文件必须是100MB以内的.xls或.xlsx");
        var result=mapper.createObjectNode().put("fileName",filename).put("parserVersion",VERSION);
        var sheets=result.putArray("sheets"); var channels=new LinkedHashMap<String,ObjectNode>();var coverageSheets=new LinkedHashSet<String>();
        result.put("scopeRevision",scope.revision());
        String provider=scope.unrestricted()?provider(filename):scope.providerFromFilename(filename);
        // “邮政” also appears in other carriers' product names. Identify this workbook at file level.
        if(provider.isBlank()&&(filename.contains("安徽邮政")||filename.startsWith("邮政")))provider="邮政";
        boolean cosmeticsOnly=provider.equals("云速递")&&scope.snapshot().path("entries").size()==1
                &&!scope.unrestricted()&&scope.match(provider,SFYD_COSMETICS,"").accepted();
        int postalSheets=0,cosmeticsSheets=0,zaSheets=0;
        boolean zaOnly=!scope.unrestricted() && provider.equals("极通环球") && scope.containsProvider(provider)
                && scope.snapshot().path("entries").valueStream().allMatch(e->ZA_CHANNELS.contains(e.path("channelName").asText()));
        Map<String,String> sfPostalZones=new TreeMap<>();
        AppException sfPostalError=null, sfPriceError=null;
        ObjectNode sfPriceReport=null, sfPostalReport=null;
        boolean sfCd="顺丰".equals(provider)&&scope.match("顺丰",SfPhilippinesTariff.CHANNEL,"").accepted();
        if(provider.isBlank()&&scope.containsProvider(JisuSourceRules.PROVIDER)&&JisuSourceRules.providerEvidence(filename))provider=JisuSourceRules.PROVIDER;
        try(var book=new LogisticsSheetReader(bytes,filename,name->referenceOnlySheet(name)&&!systemMetadataCandidate(name)&&!(sfCd&&name.equals(SfPhilippinesTariff.COVERAGE)),provider.equals("捷易通达"))) {
            while(book.hasNext()) {
                var sheet=book.next();
                if(provider.isBlank())provider=scope.unrestricted()?provider(sheet.getSheetName()):scope.providerFromFilename(sheet.getSheetName());
                var report=sheets.addObject().put("name",sheet.getSheetName()).put("hidden",book.isHidden(sheet));
                boolean zaSheet=provider.equals("极通环球")&&clean(sheet.getSheetName()).equalsIgnoreCase(ZA_DDP);
                if(zaOnly&&!zaSheet) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","本次仅解析南非专线(DDP)特货、敏感");continue;
                }
                if(zaSheet&&ZA_CHANNELS.stream().noneMatch(name->scope.match("极通环球",name,"").accepted())) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","未选择南非DDP渠道");continue;
                }
                if(zaSheet&&(++zaSheets>1||book.isHidden(sheet)))
                    throw AppException.unprocessable("极通环球南非专线(DDP)表重复或隐藏，请核对原表");
                if(cosmeticsOnly&&!SFYD_COSMETICS.equals(sheet.getSheetName())) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","本次仅导入全球专线化妆品工作表");continue;
                }
                if(sfCd&&sheet.getSheetName().equals(SfPhilippinesTariff.CHANNEL))sfPriceReport=report;
                if(sfCd&&sheet.getSheetName().equals(SfPhilippinesTariff.COVERAGE)){
                    sfPostalReport=report;
                    // A carrier workbook can contain a reference for a channel outside this price import.
                    try {
                        if(book.isHidden(sheet)||!coverageSheets.add(SfPhilippinesTariff.COVERAGE))
                            throw AppException.unprocessable("顺丰菲律宾邮编表重复或隐藏");
                        sfPostalZones=SfPhilippinesTariff.deliveryZones(sheet);
                    } catch(AppException exception) {
                        sfPostalError=exception;
                    }
                    report.put("status","reference-only").put("referenceKind","coverage").put("postalCodes",sfPostalZones.size());
                    continue;
                }
                var source=new Source(sheet,scope,book.formulaCells());
                if(provider.equals("邮政")) {
                    if(!sheet.getSheetName().strip().equals("9610直发")) {
                        report.put("status","filtered").put("priceCellsParsed",0).put("message","邮政仅导入美国9610直发");continue;
                    }
                    if(++postalSheets>1||book.isHidden(sheet))throw AppException.unprocessable("邮政9610直发工作表重复或隐藏，需核对原表");
                }
                if(provider.isBlank())provider=providerFromTitles(source);
                if(provider.equals("无忧物流")&&!sheet.getSheetName().trim().equals("无忧物流-标准")) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","用户限定：仅无忧物流-标准中的巴西小包普货；其他工作表保留原文件，不导入");continue;
                }
                if(provider.equals("帆之润")&&fanzhirunHeader(source)<0) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","帆之润按表内渠道名称、产品代码和货物属性识别小包价格区块；其他表保留原文件");continue;
                }
                if(provider.equals("快驴")&&!qiaojieStandardSheet(source)&&!kuailvSelectedSheet(source)) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","快驴仅导入已适配的美国特敏感和欧盟小包特货渠道；其他渠道保留在原文件中");continue;
                }
                if(provider.equals("捷易通达")&&!jieyitongdaSheet(source)) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","捷易通达仅解析以色列敏感1961、以色列敏感(到门)2001");continue;
                }
                if(provider.equals(SunyouSourceRules.PROVIDER)&&!referenceOnlySheet(sheet.getSheetName())&&!qiaojieStandardSheet(source)
                        &&sunyouProduct(source)==null&&!SunyouSourceRules.selectedSheet(sheet.getSheetName())) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","顺友仅导入登记的三个渠道；其他产品及服务费表保留在原文件中");
                    if(sheet.getSheetName().contains("附加费"))report.set("sourceCells",source.raw());
                    continue;
                }
                if(provider.equals(QiaojieSourceRules.PROVIDER)&&!referenceOnlySheet(sheet.getSheetName())
                        &&!qiaojieStandardSheet(source)&&qiaojieProduct(source)==null) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","巧捷仅导入登记的四个渠道");continue;
                }
                if(provider.equals(JisuSourceRules.PROVIDER)&&!referenceOnlySheet(sheet.getSheetName())&&!jisuPriceSheet(source)) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","急速国际仅导入美国邮编敏感货");continue;
                }
                if(provider.isBlank()&&zhengzhouEpacket(source)&&scope.containsProvider("燕文"))provider="燕文";
                if(provider.equals("闪电猴")&&!shandianhouPriceSheet(source)) {
                    report.put("status","filtered").put("priceCellsParsed",0).put("message","闪电猴仅导入登记的三类专线美国价格");continue;
                }
                boolean referenceOnly=referenceOnlySheet(sheet.getSheetName());
                if(referenceOnly&&!systemMetadataCandidate(sheet.getSheetName())) {
                    boolean coverage=coverageReferenceSheet(sheet.getSheetName());
                    if(coverage)coverageSheets.add(sheet.getSheetName().trim());
                    report.put("status","reference-only").put("referenceKind",coverage?"coverage":"documentation")
                            .put("message",coverage?"区域、邮编或派送范围表不作为渠道；关联渠道发布前需人工适配核对":"目录、收寄说明或理赔说明不作为渠道和价格行");
                    continue;
                }
                report.set("channelMatches",source.matches);
                if(!referenceOnly&&source.referenceTable()) {
                    coverageSheets.add(sheet.getSheetName());
                    report.put("status","reference-only").put("referenceKind","coverage").put("message","已识别区域或收寄限制参考表，保留原文件，相关渠道需要核对适用范围");
                    continue;
                }
                if(sheet.getSheetName().contains("云仓")&&java.util.stream.IntStream.rangeClosed(0,Math.min(15,source.lastContentRow)).mapToObj(r->String.join("|",source.rowTexts(r))).anyMatch(t->clean(t).contains("卸柜费用")||clean(t).contains("卸货费用")||t.contains("仓库")&&t.contains("项目"))) {
                    report.put("status","service-reference").put("message","仓储、卸柜或一件代发费用表，保留原始证据，需单独核算，不作为国际运费渠道");
                    report.set("sourceCells",source.raw());continue;
                }
                if(source.text(0,0).equals("MILANO_LOGISTICS_DIFF_V1")||source.text(0,0).equals("MILANO_LOGISTICS_REVIEW_V1"))throw AppException.unprocessable("审核导出文件不能作为价格模板导入");
                if(source.text(0,0).equals("MILANO_LOGISTICS_METADATA_V1")){report.put("status","metadata");continue;}
                if(referenceOnly) {
                    boolean coverage=coverageReferenceSheet(sheet.getSheetName());
                    if(coverage)coverageSheets.add(sheet.getSheetName().trim());
                    report.put("status","reference-only").put("referenceKind",coverage?"coverage":"documentation")
                            .put("message",coverage?"区域、邮编或派送范围表不作为渠道；关联渠道发布前需人工适配核对":"目录、收寄说明或理赔说明不作为渠道和价格行");
                    continue;
                }
                if(source.nonempty==0) { report.put("status","empty").put("message","空表，无价格数据"); continue; }
                var parsed=new LinkedHashMap<String,ObjectNode>();
                boolean recognized=false;
                try {
                if(zaSheet) {
                    parseJitongZa(source,filename,parsed);
                    recognized=true;
                }
                if(provider.equals("邮政"))recognized=parsePostal9610(source,filename,parsed);
                if(provider.equals("云速递")&&sheet.getSheetName().equals(SFYD_COSMETICS)) {
                    if(++cosmeticsSheets>1||book.isHidden(sheet))throw AppException.unprocessable("云速递全球专线化妆品工作表重复或隐藏，需核对原表");
                    parseSfydCosmetics(source,filename,parsed);recognized=true;
                }
                if(provider.equals("无忧物流"))recognized=parseWuyouBrazil(source,filename,parsed);
                for(int r=0;!recognized&&r<=source.lastContentRow;r++) if(source.text(r,0).equals(LogisticsWorkbookService.HEADERS.getFirst()) && source.text(r,1).equals("国家简码")) {
                    parseStandard(source,r,provider,filename,parsed); recognized=true; break;
                }
                if(!recognized&&provider.equals("捷易通达"))recognized=parseJieyitongda(source,filename,parsed);
                if(!recognized&&!provider.equals("捷易通达")) {
                    var sheetChannel=sheetChannelName(source,provider);
                    if(provider.equals("通邮")&&CompanyChannelScope.normalize(sheetChannel).equals(CompanyChannelScope.normalize("TY-E邮宝")))recognized=parseTongyouEpacket(source,filename,parsed);
                    else if((provider.equals("百州")||provider.equals("百洲"))&&baizhouClothingSheet(source))recognized=parseBaizhouClothing(source,provider,filename,parsed);
                    else if(provider.equals("帆之润"))recognized=parseFanzhirun(source,filename,parsed);
                    else if(provider.equals("快驴"))recognized=parseKuailv(source,filename,parsed);
                    else if(provider.equals(SunyouSourceRules.PROVIDER))recognized=parseSunyou(source,filename,parsed);
                    else if(provider.equals(QiaojieSourceRules.PROVIDER)&&qiaojieProduct(source)!=null&&qiaojieProduct(source).perPiece())recognized=parseQiaojiePiece(source,filename,parsed);
                    else if(provider.equals("通邮")&&sheetChannel.toUpperCase(Locale.ROOT).contains("MINI"))recognized=parseIntervalMatrix(source,provider,filename,parsed);
                    else if(provider.equals("通邮") && (sheetChannel.contains("美国专线小包")||sheetChannel.contains("加拿大专线")||sheetChannel.equals("ebay挂号保建品")||sheetChannel.equals("通邮专线特货-澳大利亚"))) recognized=parseMatrix(source,provider,filename,parsed);
                    else recognized=parseTable(source,provider,filename,parsed);
                }
                } catch(AppException invalid) {
                    // A changed SF layout invalidates the entire CD tariff, never a subset of its routes.
                    // Only isolate an already identified channel. Other validation failures stay fatal.
                    if(!review||report!=sfPriceReport||parsed.size()!=1||!Objects.toString(invalid.getMessage(),"").startsWith("顺丰菲律宾"))
                        throw invalid;
                    var cd=parsed.values().iterator().next();
                    if(!SfPhilippinesTariff.CHANNEL.equals(cd.path("channelName").asText()))throw invalid;
                    sfPriceError=invalid;
                    report.set("sourceCells",source.raw());
                    channels.put(identity(cd),cd);
                    continue;
                } catch(PriceRowLimit exceeded) {
                    report.put("status","filtered").put("priceRows",0).put("channels",0).put("errors",0)
                            .put("filteredPriceRows",source.parsedRows.size()).put("message","工作表超过500条价格行，可能存在表格错误，已整张跳过");
                    continue;
                }
                var filtered=report.putArray("filteredFirstNextRows");
                source.filteredFirstNextRows.stream().sorted().forEach(r->filtered.add(r+1));
                var excluded=report.putArray("filteredOtherRows");source.filteredOtherRows.forEach((r,reason)->excluded.addObject().put("row",r+1).put("reason",reason));
                if(!filtered.isEmpty())report.put("message","首重续重已过滤，不解析、不进入发布前检查");
                if(parsed.isEmpty()&&(!filtered.isEmpty()||!excluded.isEmpty())) {
                    if(filtered.isEmpty())report.put("message","已过滤未纳入当前公斤价报价的价格行");
                    report.put("status","filtered").put("priceRows",0).put("channels",0).put("errors",0);
                    continue;
                }
                if(!recognized || parsed.isEmpty()) {
                    var reason=source.pendingExplanation();
                    if(!source.matches.isEmpty()&&parsed.isEmpty()){report.put("status",source.ambiguous?"match-pending":"filtered");continue;}
                    var pending=selected(source,provider.isBlank()?"未识别物流商":provider,sheet.getSheetName().trim(),"",0,parsed,true);
                    if(pending==null){report.put("status",source.ambiguous?"match-pending":"filtered");continue;}
                    report.put("templateStatus","adapter-required").put("message",reason);
                    pending.put("templateStatus","adapter-required");
                    issue(pending,0,"工作表待适配",reason,"error");
                }
                report.set("sourceCells",source.raw());
                var uncovered=report.putArray("unparsedPriceRows");
                var examples=report.putArray("exampleRows");source.exampleRows.stream().sorted().forEach(r->examples.add(r+1));
                var conditional=report.putArray("conditionalPriceRows");var conditionalEvidence=new ArrayList<String>();
                for(var rawRow:sheet) {
                    int r=rawRow.getRowNum();
                    if(source.parsedRows.contains(r)||source.exampleRows.contains(r)||source.filteredFirstNextRows.contains(r)||source.filteredOtherRows.containsKey(r)||source.referenceRows.contains(r))continue;
                    if(source.resolvedTexts(r).stream().anyMatch(t->t.matches("(?s).*(暂时关停|暂停服务|暂停收寄|停止收寄).*"))){source.filteredOtherRows.put(r,"暂停服务");continue;}
                    boolean range=false,number=false;
                    for(var cell:rawRow){if(looksRange(source.text(r,cell.getColumnIndex())))range=true;if(cell.getCellType()==CellType.NUMERIC&&!source.parsingText(cell).isBlank())number=true;}
                    if(range&&number) {
                        int auxiliary=source.auxiliaryRows.getOrDefault(r,source.auxiliaryHeader(r));
                        if(auxiliary>=0){conditional.add(r+1);conditionalEvidence.add(String.join(" | ",source.resolvedTexts(auxiliary))+" / "+String.join(" | ",source.resolvedTexts(r)));}
                        else uncovered.add(r+1);
                    }
                }
                excluded.removeAll();source.filteredOtherRows.forEach((r,reason)->excluded.addObject().put("row",r+1).put("reason",reason));
                if(!conditional.isEmpty())for(var c:parsed.values())for(var value:c.path("rows")) {
                    var row=(ObjectNode)value;pending(row,"附加或重派费用表需适配核对");
                    row.put("notes",row.path("notes").asText()+"\n[附加费用原表区域]\n"+String.join("\n",conditionalEvidence));
                }
                if(!uncovered.isEmpty())for(var c:parsed.values()) {
                    issue(c,0,"未覆盖价格行","存在未完整识别的价格区域，禁止部分替换；原始行号："+uncovered,"error");
                    var finding=(ObjectNode)c.path("issues").get(c.path("issues").size()-1);
                    finding.set("sourceRows",uncovered.deepCopy());
                    var evidence=finding.putArray("sourceEvidence");
                    for(var n:uncovered)evidence.addObject().put("row",n.asInt()).set("rawValues",source.rawRow(n.asInt()-1));
                }
                if(source.ambiguous)for(var channel:parsed.values())issue(channel,0,"渠道匹配待确认","同一工作表存在冲突匹配，先确认渠道归属再导入，防止部分价格覆盖","error");
                applyMinimumWeights(source,parsed);
                for(var channel:parsed.values())ConfirmedSourceBillingRules.apply(channel,report.path("sourceCells"));
                if(provider.equals(JisuSourceRules.PROVIDER))for(var channel:parsed.values())JisuSourceRules.applyMinimum(channel);
                applyFooterEta(source,parsed);
                applyEffectiveDate(source,parsed);
                if(scope.unrestricted())splitDistinctProducts(parsed,provider);
                int rows=0; int errors=0;
                for(var channel:parsed.values()) {
                    finish(channel,provider);
                    for(var finding:channel.path("issues")) {
                        var issue=(ObjectNode)finding;
                        if(issue.path("sourceSheet").asText().isBlank())issue.put("sourceSheet",sheet.getSheetName());
                        if(issue.path("row").asInt()>0&&!issue.has("rawValues"))issue.set("rawValues",source.rawRow(issue.path("row").asInt()-1));
                    }
                    rows+=channel.path("rows").size(); errors+=channel.path("errors").asInt();
                    var key=identity(channel);
                    if(channels.containsKey(key)) {
                        var existing=channels.get(key);
                        ((ArrayNode)existing.path("rows")).addAll((ArrayNode)channel.path("rows"));
                        ((ArrayNode)existing.path("issues")).addAll((ArrayNode)channel.path("issues"));
                        existing.put("errors",existing.path("errors").asInt()+channel.path("errors").asInt());
                        existing.put("quoteReady",existing.path("quoteReady").asBoolean()&&channel.path("quoteReady").asBoolean());
                    } else channels.put(key,channel);
                }
                report.put("priceCellsParsed",source.priceCellsParsed);
                report.put("status",errors>0?"blocked":"parsed").put("priceRows",rows).put("channels",parsed.size()).put("errors",errors);
            }
        } catch(AppException e){throw e;} catch(Exception e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Workbook read failed: {}",filename,e);throw AppException.unprocessable("物流文件无法解析："+e.getClass().getSimpleName());}
        if(provider.equals("邮政")&&postalSheets!=1)throw AppException.unprocessable("邮政原表缺少唯一的9610直发工作表");
        if(zaOnly&&zaSheets!=1)throw AppException.unprocessable("缺少极通环球南非专线(DDP)工作表");
        if(cosmeticsOnly&&cosmeticsSheets!=1)throw AppException.unprocessable("缺少指定的全球专线化妆品工作表");
        if(provider.equals(SunyouSourceRules.PROVIDER))applySunyouReferences(sheets,channels);
        validateRongdingIdentities(sheets,channels);
        var items=result.putArray("channels");
        for(var reference:coverageSheets) {
            var matched=channels.values().stream().filter(channel->referenceAppliesToChannel(reference,channel.path("channelName").asText())).toList();
            var targets=matched.isEmpty()?channels.values():matched;
            for(var channel:targets){
                for(var value:channel.path("rows")){
                    if(reference.equals(SfPhilippinesTariff.COVERAGE)&&SfPhilippinesTariff.applies(value))continue;
                    pending((ObjectNode)value,"原文件含区域、邮编或派送范围表，需适配核对："+reference);
                }
                channel.put("quoteReady",false);
            }
        }
        for(var c:channels.values()) {
            if(provider.equals("顺丰")&&c.path("channelName").asText().equals(SfPhilippinesTariff.CHANNEL)){
                try {
                    if(sfPriceError!=null)throw sfPriceError;
                    if(sfPostalError!=null&&c.path("rows").valueStream().anyMatch(SfPhilippinesTariff::applies))
                        throw sfPostalError;
                    applySfPhilippines(c,sfPostalZones);
                } catch(AppException invalid) {
                    if(!review||sfPriceReport==null)throw invalid;
                    var sourceReport=invalid==sfPostalError&&sfPostalReport!=null?sfPostalReport:sfPriceReport;
                    blockSfReview(c,sfPriceReport,sourceReport,invalid);
                }
            }
            validateMergedSheets(c);
            LogisticsReadiness.apply(c,mapper);
            c.put("contentHash",businessHash((ArrayNode)c.path("rows")));items.add(c);
        }
        // A whole channel may reuse the live version when all billable fields match.
        // Retain a compact source comparison for that batch without changing its price hash.
        if(provider.equals("顺丰"))for(var c:items) {
            var checks=mapper.createArrayNode();
            for(var row:c.path("rows"))if(row.has("sourceOriginalRate") && row.has("rowKey")) {
                var check=checks.addObject();
                for(String field:List.of("rowKey","sourceOriginalRate","sourceOriginalRateCell","sourceSheet",
                        "sourceRow","sourceRateWarning","sourceSettlementRateCell"))
                    if(row.has(field))check.set(field,row.path(field));
            }
            if(!checks.isEmpty())result.withArray("sfRateChecks").addObject()
                    .put("channelName",c.path("channelName").asText()).set("rows",checks);
        }
        int filtered=0,ambiguous=0,matched=0;
        for(var sheet:sheets)for(var match:sheet.path("channelMatches"))switch(match.path("status").asText()){
            case "filtered" -> filtered++;
            case "ambiguous" -> ambiguous++;
            case "matched" -> matched++;
        }
        result.put("priceCellsParsed",sheets.valueStream().mapToInt(sheet->sheet.path("priceCellsParsed").asInt()).sum());
        result.put("filteredChannels",filtered).put("ambiguousChannels",ambiguous).put("matchedChannels",matched);
        return result;
    }

    private void applyEffectiveDate(Source source,Map<String,ObjectNode> channels) {
        var dates=new TreeMap<String,String>();
        String problem="";
        int firstPriceRow=channels.values().stream().flatMap(c->c.path("rows").valueStream())
                .mapToInt(row->row.path("sourceRow").asInt()-1).filter(row->row>=0).min().orElse(0);
        for(int r=0;r<firstPriceRow;r++) {
            // Parsing text deliberately strips date metadata; read original cell evidence here.
            var text=source.rawRow(r).properties().stream().map(e->e.getValue().asText()).collect(java.util.stream.Collectors.joining(" "));
            try {
                var date=LogisticsEffectiveDate.parse(text);
                if(!date.isBlank())dates.putIfAbsent(date,source.sheet.getSheetName()+" 第"+(r+1)+"行："+text.trim());
            }catch(IllegalArgumentException e){problem=e.getMessage();}
        }
        if(dates.size()>1)problem="原表表头存在冲突生效时间，请明确后重新导入";
        for(var channel:channels.values()) {
            if(!problem.isBlank())channel.put("sourceEffectiveDateNote",problem);
            else if(dates.size()==1)for(var value:channel.path("rows")) {
                ((ObjectNode)value).put("effectiveAt",dates.firstKey()).put("sourceEffectiveAtText",dates.firstEntry().getValue());
            }
        }
    }

    private String providerFromTitles(Source source) {
        var candidates=new TreeSet<String>();
        for(int r=0;r<=source.lastContentRow;r++) {
            if(detect(source,r,"")!=null||(source.text(r,0).equals(LogisticsWorkbookService.HEADERS.getFirst())&&source.text(r,1).equals("国家简码")))break;
            for(var text:source.rowTexts(r)) {
                var value=source.scope.unrestricted()?provider(text):source.scope.providerFromFilename(text);
                if(value.isBlank()&&source.scope.containsProvider(JisuSourceRules.PROVIDER)&&JisuSourceRules.providerEvidence(text))value=JisuSourceRules.PROVIDER;
                if(!value.isBlank())candidates.add(value);
            }
        }
        return candidates.size()==1?candidates.first():"";
    }

    private boolean jisuPriceSheet(Source source) {
        Columns columns=null;
        for(int r=0;r<=source.lastContentRow;r++) {
            if(source.text(r,0).equals(LogisticsWorkbookService.HEADERS.getFirst())&&source.text(r,1).equals("国家简码"))return true;
            var header=detect(source,r,JisuSourceRules.PROVIDER);
            if(header!=null&&header.country>=0&&header.code>=0){columns=header;continue;}
            if(columns!=null&&JisuSourceRules.allowedSource(countryCode(source.text(r,columns.country)),source.text(r,columns.code),sourceAttribute(source,r)))return true;
        }
        return false;
    }

    private boolean qiaojieStandardSheet(Source source) {
        for(int r=0;r<=source.lastContentRow;r++)if(source.text(r,0).equals(LogisticsWorkbookService.HEADERS.getFirst())&&source.text(r,1).equals("国家简码"))return true;
        return false;
    }
    private QiaojieSourceRules.Product qiaojieProduct(Source source) {
        var products=new LinkedHashSet<QiaojieSourceRules.Product>();
        var explicit=new LinkedHashSet<QiaojieSourceRules.Product>();
        var named=QiaojieSourceRules.named(source.sheet.getSheetName());if(named!=null)products.add(named);
        if(named!=null&&QiaojieSourceRules.explicitCode(source.sheet.getSheetName(),named))explicit.add(named);
        for(int r=0;r<=source.lastContentRow;r++) {
            if(detect(source,r,QiaojieSourceRules.PROVIDER)!=null)break;
            for(var text:source.rowTexts(r)) {
                var product=QiaojieSourceRules.named(text);
                if(product!=null) {
                    products.add(product);
                    if(QiaojieSourceRules.explicitCode(text,product))explicit.add(product);
                }
            }
        }
        // A bare sheet name identifies the service, not its dated carrier code.
        products.removeIf(p->!explicit.contains(p)&&explicit.stream().anyMatch(e->e.name().equals(p.name())));
        if(products.size()>1)source.ambiguous=true;
        if(products.isEmpty())return null;
        var product=products.iterator().next();
        var codes=titleProductCodes(source,QiaojieSourceRules.PROVIDER);
        explicit.forEach(p->codes.add(p.code()));
        if(codes.size()>1)source.ambiguous=true;
        return new QiaojieSourceRules.Product(product.name(),codes.isEmpty()?"":codes.iterator().next(),product.attribute(),product.perPiece());
    }

    // Discover header columns and approved product identities; worksheet names and row positions are not identifiers.
    private boolean shandianhouPriceSheet(Source source) {
        Columns columns=null;
        var allowed=Set.of("美猴专线普货","美猴专线普货(偏远)","美猴带电专线","美猴带电专线(偏远)","美猴敏感专线","美猴敏感专线(偏远)");
        for(int r=0;r<=source.lastContentRow;r++) {
            if(source.text(r,0).equals(LogisticsWorkbookService.HEADERS.getFirst())&&source.text(r,1).equals("国家简码"))return true;
            var header=detect(source,r,"闪电猴");
            if(header!=null&&header.country>=0&&header.channel>=0){columns=header;continue;}
            if(columns==null||!countryCode(source.text(r,columns.country)).equals("US"))continue;
            var name=source.text(r,columns.channel);var code=columns.code>=0?source.text(r,columns.code):"";
            if(source.scope.unrestricted()) {if(allowed.contains(CompanyChannelScope.normalize(name)))return true;}
            else if(!source.scope.match("闪电猴",name,code).status().equals("filtered"))return true;
        }
        return false;
    }

    private SunyouSourceRules.Product sunyouProduct(Source source) {
        var products=new LinkedHashSet<SunyouSourceRules.Product>();
        for(int r=0;r<=source.lastContentRow;r++) {
            if(source.rowTexts(r).stream().anyMatch(t->clean(t).matches("(?i)单价.*(?:KG|公斤).*")))break;
            for(var text:source.rowTexts(r)){var product=SunyouSourceRules.title(text);if(product!=null)products.add(product);}
        }
        if(products.size()>1)source.ambiguous=true;
        return products.isEmpty()?null:products.iterator().next();
    }

    private static final List<String> KUAILV_CHANNELS=List.of("美国商派-特敏感","美国专线-特敏感");
    private boolean kuailvSelectedSheet(Source source) {
        return kuailvEuropeSheet(source)||KUAILV_CHANNELS.stream().anyMatch(name->kuailvContainsChannel(source,name));
    }
    private boolean kuailvEuropeSheet(Source source) {
        return CompanyChannelScope.normalize(source.sheet.getSheetName()).equals(CompanyChannelScope.normalize(KuailvEuropeSourceRules.TITLE))
                ||kuailvContainsChannel(source,KuailvEuropeSourceRules.TITLE);
    }
    private boolean kuailvContainsChannel(Source source,String channelName) {
        for(int r=0;r<=source.lastContentRow;r++)for(var value:source.rowTexts(r))
            if(CompanyChannelScope.normalize(value).equals(CompanyChannelScope.normalize(channelName)))return true;
        return false;
    }

    private int fanzhirunHeader(Source source) {
        for(int r=0;r<=Math.min(20,source.lastContentRow);r++)
            if(clean(source.text(r,1)).equals("渠道名称")&&clean(source.text(r,3)).equals("重量区间"))return r;
        // A changed required header on a known parcel sheet must still be reported.
        return clean(source.sheet.getSheetName()).matches("美国小包-(?:特惠)?普货")?1:-1;
    }

    /** Product codes are source metadata, not constants. Match the name and code of each isolated block. */
    private boolean parseFanzhirun(Source source,String file,Map<String,ObjectNode> channels) {
        int header=fanzhirunHeader(source);
        var starts=new ArrayList<Integer>();
        String prior="";
        for(int r=header+1;r<=source.lastContentRow;r++) {
            String name=clean(source.text(r,1));
            if(name.contains("小包")&&!name.equals(prior)){starts.add(r);prior=name;}
        }
        for(int i=0;i<starts.size();i++) {
            int start=starts.get(i),end=i+1<starts.size()?starts.get(i+1):source.lastContentRow+1;
            String name=clean(source.text(start,1));
            var codes=new LinkedHashSet<String>();
            for(int r=start;r<end;r++) {
                var match=Pattern.compile("(?i)^(?:代码|产品代码|渠道代码)[:：]?([A-Z0-9_-]+)$").matcher(clean(source.text(r,1)));
                if(match.matches())codes.add(match.group(1).toUpperCase(Locale.ROOT));
            }
            String code=codes.size()==1?codes.iterator().next():"";
            // An unrelated product may share this worksheet and even an erroneous code.
            // Its explicit product name and attribute must never be substituted with the generic sheet title.
            if(!name.matches("美国(?:专线)?小包-?(?:特惠)?普货")) {
                for(int r=start;r<end;r++)if(looksRange(source.text(r,3)))source.filteredOtherRows.put(r,"独立产品区块，非普货渠道："+name);
                continue;
            }
            var target=selected(source,"帆之润",name,code,start,channels);
            if(target==null)continue;
            boolean settleInCents="美国小包-特惠普货".equals(target.path("channelName").asText());
            if(!target.path("rows").isEmpty())issue(target,start+1,"渠道代码","多个价格区块指向同一公司渠道，需核对本次应使用的产品","error");
            if(codes.size()>1)issue(target,start+1,"渠道代码","同一价格区块出现多个产品代码，需核对名称和代码归属","error");
            var headers=List.of("国家","渠道名称","可走货属性","重量区间","KG运费","处理费","参考时效","备注");
            for(int c=0;c<headers.size();c++)if(!clean(source.text(header,c)).equals(headers.get(c)))
                issue(target,header+1,"表头","帆之润价格表缺少必要列："+headers.get(c),"error");
            BigDecimal previous=null;int count=0;
            for(int r=start;r<end;r++) {
                String raw=clean(source.text(r,3));
                boolean priced=!source.text(r,4).isBlank()||!source.text(r,5).isBlank();
                if(raw.isBlank()&&!priced){source.referenceRows.add(r);continue;}
                source.parsedRows.add(r);count++;
                if(!countryCode(source.text(r,0)).equals("US")||!Set.of("普货","只能普货").contains(clean(source.text(r,2))))
                    issue(target,r+1,"国家/属性","普货价格区块的国家或货物属性缺失、不一致","error");
                var bounds=Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)[-~～至]([0-9]+(?:\\.[0-9]+)?)$").matcher(raw);
                if(!bounds.matches()){issue(target,r+1,"重量段","重量范围缺失或不明确","error");continue;}
                var from=new BigDecimal(bounds.group(1));var to=new BigDecimal(bounds.group(2));
                if(from.signum()<0||to.compareTo(from)<0||(previous!=null&&from.subtract(previous).compareTo(new BigDecimal(".001"))!=0))
                    issue(target,r+1,"重量段","逐克计费重量段存在重叠、断档或倒序","error");
                previous=to;
                String note=clean(source.text(r,7));
                var min=Pattern.compile("(?i)([0-9]+(?:\\.[0-9]+)?)(kg|g|公斤|克)起重").matcher(note);
                BigDecimal minimum=null;
                if(min.find()){minimum=new BigDecimal(min.group(1));if(Set.of("g","克").contains(min.group(2).toLowerCase(Locale.ROOT)))minimum=minimum.movePointLeft(3);}
                if(minimum==null||minimum.signum()<=0){issue(target,r+1,"起重","缺少明确的最低计费重量","error");continue;}
                if(count==1&&from.compareTo(minimum)!=0)issue(target,r+1,"重量段","首档下限与最低计费重量不一致","error");
                var volume=Pattern.compile("(?i)cm/([0-9]+)").matcher(note);
                int divisor=volume.find()?Integer.parseInt(volume.group(1)):0;
                if(divisor<=0){issue(target,r+1,"体积","缺少明确的体积重系数","error");continue;}
                var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel",settleInCents ? LogisticsGramPricing.MODEL : LogisticsGramPricing.CEIL_CNY_MODEL)
                        .put("areaName","美国").put("countryCode","US").put("zoneName","").put("originRegion","")
                        .put("allowedMarks",target.path("logisticsAttribute").asText("普货、服装"))
                        .put("weightFromKg",from).put("weightToKg",to).put("weightFromInclusive",true).put("weightToInclusive",true)
                        .put("minChargeWeightKg",minimum).put("volumetric",true).put("volumeDivisor",divisor)
                        .put("sourceProductCode",code).put("sourceCode",code).put("sourceProductName",name)
                        .put("sourceCountryCell",source.address(r,0)).put("sourceWeightRange",source.text(r,3)).put("sourceWeightCell",source.address(r,3))
                        .put("sourcePriceCell",source.address(r,4)).put("sourceFeeCell",source.address(r,5)).put("sourceFeeLabel","处理费")
                        .put("sourceMinimumWeightKind","note").put("sourceMinimumWeightText",source.text(r,7)).put("sourceMinimumWeightCell",source.address(r,7))
                        .put("sourceRoundingConfirmation",settleInCents
                                ? "2026-12-11 用户确认：重量按1g进位，公斤价乘计费重量加一次处理费，运费按人民币分四舍五入"
                                : "沿用已确认渠道计费：重量按1g向上进位，公斤价乘计费重量加一次处理费，合计向上取整到人民币元")
                        .put("sourceServiceConfirmation","沿用已确认渠道服务范围：包税、全邮编、普货和服装")
                        .put("notes","包税、全邮编。重量按1g进位，"+(settleInCents ? "运费合计保留到分。" : "运费合计向上取整到元。")+"起重、体积重和时效以本次原表为准。");
                for(int c:List.of(4,5))if(source.cell(r,c)!=null&&(source.cell(r,c).getCellType()==CellType.FORMULA||source.formulaCells.contains(source.cell(r,c))))
                    issue(target,r+1,"价格","价格公式需先核对，禁止使用缓存结果发布","error");
                numeric(row,"pricePerKg",source,r,4,target,false);numeric(row,"registrationFee",source,r,5,target,false);
                var eta=new Columns();eta.eta=6;eta.headerRow=header;readRowEta(row,target,source,r,eta);
                if(!clean(source.text(r,6)).matches("[0-9]+-[0-9]+(?:自然日|工作日|天)"))issue(target,r+1,"表头","参考时效缺失或单位不明确","error");
                for(int c=8;c<source.width(r);c++)if(!source.text(r,c).isBlank())issue(target,r+1,"价格列","价格区块出现额外计费列，需核对","error");
                add(target,row,source,r,file);
            }
            if(count==0)issue(target,start+1,"价格","渠道区块没有价格行","error");
            var notes=new LinkedHashSet<String>();
            for(int r=header+1;r<=source.lastContentRow;r++)if(source.text(r,1).isBlank()&&source.text(r,3).isBlank())notes.addAll(source.rowTexts(r));
            target.put("sourceNotes",String.join("\n",notes));
        }
        return true;
    }

    /** Product blocks share a header and merged labels, but never share prices or attributes. */
    private boolean baizhouClothingSheet(Source source) {
        if(clean(source.sheet.getSheetName()).equals("BZ-欧美服装专线挂号"))return true;
        for(int r=0;r<=Math.min(20,source.lastContentRow);r++)for(var text:source.rowTexts(r))
            if(clean(text).equals("BZ-欧美服装专线挂号")||clean(text).matches("渠道代码[:：]BZ503"))return true;
        return false;
    }

    /** BZ503 alone: source identity, incomplete unit headers and merged cells are audited explicitly. */
    private boolean parseBaizhouClothing(Source source,String provider,String file,Map<String,ObjectNode> channels) {
        var actualCodes=titleProductCodes(source,provider);
        String actualCode=actualCodes.size()==1?actualCodes.iterator().next():"";
        var target=selected(source,provider,"BZ-欧美服装专线挂号",actualCode,0,channels);
        if(target==null)return true;
        int header=-1;var columns=new HashMap<String,Integer>();var codes=new HashSet<String>();boolean title=false;
        for(int r=0;r<=source.lastContentRow;r++) {
            var found=new HashMap<String,Integer>();
            for(int c=0;c<source.width(r);c++) {
                String label=clean(source.text(r,c)).toUpperCase(Locale.ROOT);
                String key=switch(label){case "国家"->"country";case "分区"->"zone";case "重量段()","重量段(KG)"->"weight";case "运费(RMB/)","运费(RMB/KG)"->"rate";case "挂号费(RMB/票)"->"fee";case "参考时效(工作日)"->"eta";default->"";};
                if(!key.isBlank()&&found.putIfAbsent(key,c)!=null)issue(target,r+1,"表头","BZ503重复列："+label,"error");
                if(header<0) {
                    title|=label.equals("BZ-欧美服装专线挂号");
                    if(label.startsWith("渠道代码:")||label.startsWith("渠道代码："))codes.add(label.replaceFirst("^渠道代码[:：]",""));
                }
            }
            if(found.size()<3)continue;
            if(header>=0){issue(target,r+1,"表头","BZ503出现多组价格表头","error");continue;}
            header=r;columns.putAll(found);
            for(int c=0;c<source.width(r);c++)if(!columns.containsValue(c)&&!source.text(r,c).isBlank())issue(target,r+1,"表头","BZ503出现未适配列："+source.text(r,c),"error");
        }
        if(!title||codes.size()>1)issue(target,0,"渠道身份","服装渠道名称缺失或表头存在多个产品代码","error");
        if(!columns.keySet().containsAll(Set.of("country","weight","rate","fee","eta"))){issue(target,0,"表头","BZ503缺少国家、重量段、运费、挂号费或时效列","error");return true;}
        int country=columns.get("country"),weight=columns.get("weight"),rate=columns.get("rate"),fee=columns.get("fee");
        var previous=new HashMap<String,BigDecimal>();var limits=Map.of("US",30);
        var notes=new LinkedHashSet<String>();boolean reference=false;
        for(int r=header+1;r<=source.lastContentRow;r++) {
            if(source.rowTexts(r).stream().anyMatch(t->clean(t).matches("三[、.]禁限运物品|食品.*等产品[；;]")))reference=true;
            if(reference){source.referenceRows.add(r);notes.addAll(source.rowTexts(r));continue;}
            if(source.rowEmpty(r))continue;
            String rawCountry=source.text(r,country),code=countryCode(rawCountry);
            if(supportedCountryCode(code)&&!code.equals("US")){source.filteredOtherRows.put(r,"用户限定仅美国，不导入其他国家价格："+rawCountry);continue;}
            source.parsedRows.add(r);
            if(!limits.containsKey(code)){issue(target,r+1,"国家","BZ503国家缺失或超出已适配范围："+rawCountry,"error");continue;}
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel",LogisticsGramPricing.MODEL)
                    .put("areaName",countryName(rawCountry)).put("countryCode",code).put("zoneName","").put("originRegion","")
                    .put("sourceProductCode",actualCode).put("sourceCode",actualCode).put("sourceCountry",rawCountry)
                    .put("sourceCountryCell",source.address(r,country)).put("sourceWeightRange",source.text(r,weight))
                    .put("sourceWeightCell",source.address(r,weight)).put("sourcePriceCell",source.address(r,rate)).put("sourceFeeCell",source.address(r,fee))
                    .put("sourceFeeLabel",source.text(header,fee)).put("sourcePriceUnit","RMB/KG")
                    .put("minChargeWeightKg",new BigDecimal(".001")).put("sourceMinimumWeightKind","user-confirmed")
                    .put("sourceMinimumWeightText","2026-11-16 用户确认：1g起计，按1g向上进位")
                    .put("sourceRoundingConfirmation","2026-11-24 用户修正：公斤价乘计费重量加一次挂号费，不向上取整到人民币元；运费按人民币分四舍五入，保留1g计费进位")
                    .put("sourceServiceConfirmation","2026-11-16 用户确认：仅美国、包税、全邮编、只发服装；覆盖原表税费及邮编限制")
                    .put("notes","用户确认：仅美国、包税、全邮编、只发服装；尺寸和特殊包裹条件按实际包裹核对");
            // Country spans A:B in the supplied table; a real, separate zone must never be silently discarded.
            int zone=columns.getOrDefault("zone",-1);
            if(zone>=0&&!source.address(r,zone).equals(source.address(r,country))&&!source.text(r,zone).isBlank())issue(target,r+1,"分区","BZ503出现独立分区，需适配后再导入","error");
            try {
                var raw=clean(source.text(r,weight)).toUpperCase(Locale.ROOT);
                if(!raw.matches("[0-9]+(?:\\.[0-9]+)?-[0-9]+(?:\\.[0-9]+)?(?:KG)?"))throw new IllegalArgumentException("BZ503重量段不明确："+raw);
                var values=raw.replace("KG","").split("-");var lo=new BigDecimal(values[0]);var hi=new BigDecimal(values[1]);
                var prev=previous.put(code,hi);
                if(lo.compareTo(hi)>=0||lo.remainder(new BigDecimal(".001")).signum()!=0||hi.remainder(new BigDecimal(".001")).signum()!=0)throw new IllegalArgumentException("BZ503重量范围无效或不是整克边界");
                if(prev==null?lo.signum()!=0:lo.compareTo(prev)!=0&&lo.subtract(prev).compareTo(new BigDecimal(".001"))!=0)issue(target,r+1,"重量段","BZ503首档缺失、重量重叠或断档，禁止部分替换","error");
                row.put("weightFromKg",lo).put("weightToKg",hi).put("weightFromInclusive",prev!=null&&lo.compareTo(prev)!=0).put("weightToInclusive",true);
            }catch(IllegalArgumentException invalid){issue(target,r+1,"重量段",invalid.getMessage(),"error");continue;}
            numeric(row,"pricePerKg",source,r,rate,target,false);numeric(row,"registrationFee",source,r,fee,target,false);
            var eta=new Columns();eta.eta=columns.get("eta");eta.headerRow=header;readRowEta(row,target,source,r,eta);
            warn(row,"包税及全邮编按用户确认；尺寸和特殊包裹条件需按实际包裹核对");
            add(target,row,source,r,file);
        }
        if(!reference)issue(target,0,"备注","BZ503原表限制说明缺失","error");
        for(var limit:limits.entrySet())if(!previous.containsKey(limit.getKey())||previous.get(limit.getKey()).compareTo(BigDecimal.valueOf(limit.getValue()))!=0)
            issue(target,0,"限重","BZ503缺少国家或最高重量档发生变化："+limit.getKey(),"error");
        target.put("sourceNotes",String.join("\n",notes));
        return true;
    }

    /** This adapter intentionally never falls back to the adjacent non-general/big-parcel tariffs. */
    private void parseSfydCosmetics(Source source,String file,Map<String,ObjectNode> channels) {
        var target=selected(source,"云速递",SFYD_COSMETICS,"SFYD-HZP",0,channels);
        if(target==null)return;
        if(!source.scope.unrestricted()&&(!target.path("channelName").asText().equals(SFYD_COSMETICS)
                ||!target.path("logisticsAttribute").asText().equals("化妆品"))) {
            issue(target,1,"渠道身份","SFYD-HZP须登记为全球专线化妆品，属性为化妆品","error");return;
        }
        target.put("logisticsAttribute","化妆品");
        var headers=List.of("国家/地区","参考时效","分区","重量(KG)","最低计费重","运费(RMB/KG)","挂号费(RMB/票)","是否含税");
        if(!source.text(0,0).equals(SFYD_COSMETICS+"-SFYD-HZP")) {
            issue(target,1,"渠道身份","A1须与全球专线化妆品及SFYD-HZP一致","error");return;
        }
        for(int c=0;c<headers.size();c++)if(!source.text(2,c).equals(headers.get(c))) {
            issue(target,3,"表头",source.address(2,c)+"须为"+headers.get(c),"error");return;
        }
        int footer=3;
        while(footer<=source.lastContentRow&&!source.text(footer,0).equals("渠道说明"))footer++;
        String stepCell="",volumeCell="";
        var notes=new ArrayList<String>();
        for(int r=footer;r<=source.lastContentRow;r++) {
            String note=source.text(r,0);
            if(!note.isBlank())notes.add(note);
            if(note.matches("^(?:[0-9]+、)?以G为单位进位[，；].*"))stepCell=source.address(r,0);
            if(note.contains("包裹实际重量和体积重量相比，取较大者计算")&&note.contains("材积/8000"))volumeCell=source.address(r,0);
        }
        if(stepCell.isEmpty()||volumeCell.isEmpty()) {
            issue(target,0,"计费说明","原表缺少已核验的克进位或材积条款，需复核","error");return;
        }
        target.put("sourceNotes",String.join("\n",notes));
        var effectiveAt="";
        var date=source.cell(5,8);
        if(source.rawText(4,8).equals("生效日期")&&date!=null&&date.getCellType()==CellType.NUMERIC&&DateUtil.isCellDateFormatted(date))
            effectiveAt=date.getLocalDateTimeCellValue().atZone(java.time.ZoneId.of("Asia/Shanghai")).toOffsetDateTime().toString();
        for(int r=3;r<footer;r++) {
            if(source.rowEmpty(r))continue;
            String destination=source.text(r,0);
            String code=countryCode(destination),zone=source.text(r,2);
            if(!supportedCountryCode(code)||!source.text(r,3).matches("[0-9]+(?:\\.[0-9]+)?<W≤[0-9]+(?:\\.[0-9]+)?")) {
                issue(target,r+1,"价格行","国家或左开右闭重量段无效，整张表须核对","error");continue;
            }
            var range=parseRange(source.text(r,3));
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel","per-kg")
                    .put("countryCode",code).put("areaName",countryName(destination)).put("sourceCountry",destination)
                    .put("sourceProductCode","SFYD-HZP").put("allowedMarks","化妆品").put("zoneName",normalizeZone(zone))
                    .put("weightFromKg",range.from).put("weightToKg",range.to).put("weightFromInclusive",false).put("weightToInclusive",true)
                    .put("sourceWeightRange",source.text(r,3)).put("sourceWeightCell",source.address(r,3))
                    .put("sourcePriceCell",source.address(r,5)).put("sourceFeeCell",source.address(r,6)).put("sourceFeeLabel",headers.get(6))
                    .put("billingStepKg",new BigDecimal("0.001")).put("sourceBillingStepCell",stepCell)
                    .put("volumetric",false).put("volumeDivisor",0).put("sourceVolumeDivisor",8000).put("sourceVolumeCell",volumeCell)
                    .put("sourceTaxText",source.text(r,7)).put("sourceRemarks",source.rawText(r,8));
            if(!effectiveAt.isBlank())row.put("effectiveAt",effectiveAt).put("sourceEffectiveAtText","I5:I6 "+source.rawText(5,8));
            String minimum=source.text(r,4);
            if(minimum.isBlank())row.put("sourceMinimumWeightKind","blank-column").put("sourceMinimumWeightCell",source.address(r,4));
            else if(minimum.matches("(?i)[0-9]+(?:\\.[0-9]+)?KG"))
                row.put("minChargeWeightKg",new BigDecimal(minimum.substring(0,minimum.length()-2))).put("sourceMinimumWeightKind","column")
                        .put("sourceMinimumWeightText",minimum).put("sourceMinimumWeightCell",source.address(r,4));
            else issue(target,r+1,"最低计费重","E列重量单位或数值无效","error");
            var eta=parseEtaCell(source.text(r,1),source.address(r,1),headers.get(1));
            if(eta!=null)applyEta(row,eta,"row");
            else issue(target,r+1,"参考时效","B列时效不明确","error");
            for(int c:List.of(5,6)) {
                Cell cell=source.cell(r,c);
                if(cell==null||cell.getRowIndex()!=r||cell.getColumnIndex()!=c||source.formulaCells.contains(cell)
                        ||cell.getCellType()!=CellType.NUMERIC||DateUtil.isCellDateFormatted(cell)||cell.getCellStyle().getDataFormatString().contains("%"))
                    issue(target,r+1,headers.get(c),source.address(r,c)+"须为独立的人民币数值","error");
                else numeric(row,c==5?"pricePerKg":"registrationFee",source,r,c,target,false);
            }
            if(!zone.isBlank())row.put("sourceZoneCell",source.address(r,2)).put("sourceZoneLabel",zone);
            warn(row,"按实重报基础运费；税费按云速递财务配置，尺寸、邮编和条件费用见原表。");
            add(target,row,source,r,file);
        }
    }

    private boolean parsePostal9610(Source source,String file,Map<String,ObjectNode> channels) {
        var target=selected(source,"邮政","9610直发","PK0036",0,channels);
        if(target==null)return true;
        if(!target.path("logisticsAttribute").asText().equals("普货")) {
            issue(target,1,"货物属性","邮政9610直发仅限已确认的普货，请核对公司渠道登记","error");
            return true;
        }
        for(var entry:Postal9610Layout.REQUIRED.entrySet()) {
            var address=new CellReference(entry.getKey());
            var cell=source.sheet.getRow(address.getRow())==null?null:source.sheet.getRow(address.getRow()).getCell(address.getCol());
            if(cell==null||cell.getCellType()!=CellType.STRING||source.formulaCells.contains(cell)
                    ||!CompanyChannelScope.normalize(cell.getStringCellValue()).equals(CompanyChannelScope.normalize(entry.getValue()))) {
                issue(target,address.getRow()+1,"原表结构",entry.getKey()+" 的渠道、重量、费用单位或服务条款变化，需核对原表","error");
            }
        }
        // Reject extra columns, bands and secondary price blocks even when their headers are unfamiliar.
        for(var physicalRow:source.sheet)for(var cell:physicalRow) {
            int r=cell.getRowIndex(),c=cell.getColumnIndex();
            if(source.formatter.formatCellValue(cell).isBlank()&&!source.formulaCells.contains(cell))continue;
            boolean price=r>=2&&r<=5&&(c==3||c==4);
            boolean known=Postal9610Layout.REQUIRED.containsKey(cell.getAddress().formatAsString());
            boolean footer=r>=7&&c<=1&&cell.getCellType()==CellType.STRING&&!source.formulaCells.contains(cell)
                    &&!looksRange(cell.getStringCellValue())&&!NUM.matcher(cell.getStringCellValue().strip()).matches();
            if(!price&&!known&&!footer)
                issue(target,r+1,"原表结构",cell.getAddress()+" 出现未适配的价格或列","error");
        }
        if(!target.path("issues").isEmpty())return true;
        var notes=new ArrayList<String>();
        notes.add(source.text(0,5));
        for(int r=7;r<=21;r++)notes.addAll(source.rowTexts(r).stream().filter(t->!t.isBlank()).toList());
        target.put("sourceNotes",String.join("\n",notes));
        for(int r=2;r<=5;r++) {
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel","per-kg")
                    .put("areaName","美国").put("countryCode","US").put("zoneName","").put("originRegion","").put("allowedMarks","普货")
                    .put("weightFromKg",Postal9610Layout.BOUNDS.get(r-2)).put("weightToKg",Postal9610Layout.BOUNDS.get(r-1))
                    .put("weightFromInclusive",false).put("weightToInclusive",true).put("minChargeWeightKg",0.05)
                    .put("volumetric",false).put("volumeDivisor",0).put("sourceVolumeDivisor",8000).put("maxSideCm",55).put("sourceMaxDimensionSumCm",105)
                    .put("minLengthCm",15).put("minWidthCm",10).put("minHeightCm",2)
                    .put("sourceMinimumWeightKind","note").put("sourceMinimumWeightCell","B11").put("sourceMinimumWeightText",source.text(10,1))
                    .put("sourceProductCode","PK0036").put("sourceCountryCell","B21").put("sourceWeightCell",source.address(r,0))
                    .put("sourceWeightRange",source.text(r,0)).put("sourcePriceCell",source.address(r,4)).put("sourceFeeCell",source.address(r,3))
                    .put("sourceFeeLabel",source.text(1,3)).put("etaMinDays",6).put("etaMaxDays",12).put("sourceEtaCell","B9")
                    .put("notes",target.path("sourceNotes").asText());
            boolean valid=true;
            for(int c:List.of(3,4)) {
                var cell=source.cell(r,c);
                if(cell==null||cell.getColumnIndex()!=c||cell.getRowIndex()!=r||cell.getCellType()!=CellType.NUMERIC
                        ||source.formulaCells.contains(cell)||DateUtil.isCellDateFormatted(cell)||cell.getCellStyle().getDataFormatString().contains("%")
                        ||cell.getNumericCellValue()<0||(c==4&&cell.getNumericCellValue()==0)) {
                    issue(target,r+1,c==3?"操作费":"公斤价",new CellReference(r,c).formatAsString()+" 缺少有效原始金额","error");
                    valid=false;
                } else numeric(row,c==3?"registrationFee":"pricePerKg",source,r,c,target,false);
            }
            if(valid) {
                warn(row,"基础运费按实重报价，最低50g。寄件前核对尺寸加费、美国本土派送范围和DXP ID。");
                add(target,row,source,r,file);
            }
        }
        return true;
    }

    private boolean parseWuyouBrazil(Source source,String file,Map<String,ObjectNode> channels) {
        var target=selected(source,"无忧物流","无忧物流-标准-巴西小包普货","",0,channels);
        if(target==null)return true;
        target.put("logisticsAttribute","普货");
        var brazil=new ArrayList<Integer>();
        for(int r=0;r<=source.lastContentRow;r++) {
            if(source.text(r,2).equalsIgnoreCase("BR")||source.text(r,0).equals("巴西")||source.text(r,1).equalsIgnoreCase("Brazil"))brazil.add(r);
            else source.filteredOtherRows.put(r,"范围限定：非巴西普货价格行或说明，不导入");
        }
        if(brazil.size()!=1){issue(target,0,"巴西价格","必须且只能识别一组巴西价格，禁止缺失或重复价格组","error");return true;}
        int r=brazil.getFirst();source.parsedRows.add(r);
        if(!source.text(r,0).equals("巴西")||!source.text(r,1).equalsIgnoreCase("Brazil")||!source.text(r,2).equals("BR"))
            issue(target,r+1,"国家","巴西中英文名称和BR代码必须一致","error");
        String billing=source.text(7,0),limits=source.text(8,0);
        if(!clean(billing).contains("小包1g起重，按克计费")||!clean(limits).contains("小包普货计费")
                ||!clean(limits).contains("不含有电池/非液体化妆品")||!clean(limits).contains("<=60cm")||!clean(limits).contains("长+宽+高<=90cm")
                ||!clean(limits).replace("＜","<").contains("<=2kg"))
            issue(target,9,"小包计费规则","原表小包1g计费、普货属性、2kg及60/90cm限制缺失或变化，须重新适配","error");
        if(r<3||!source.text(r-3,3).equals("小包普货计费")||!source.text(r-3,11).equals("小包非普货计费"))
            issue(target,r+1,"价格区块","小包普货/非普货表头位置变化，禁止猜测列归属","error");
        String[] bands={"0~200g(含)","200~300g(含)","300~500g(含)","500~2000g(含)"};
        double[] bounds={0,.2,.3,.5,2};
        target.put("sourceNotes",billing+"\n"+limits+"\n仅巴西小包普货；其他国家、非普货、大包均排除。包裹尺寸须在发货前核对。");
        for(int i=0;i<4;i++) {
            int col=3+2*i;
            if(!clean(source.text(r-2,col)).equals(bands[i])
                    ||!clean(source.text(r-1,col)).equals("配送服务费元(RMB)/KG*每1g计重")
                    ||!clean(source.text(r-1,col+1)).equals("挂号服务费元(RMB)/包裹"))
                issue(target,r+1,"普货表头","重量档或费用单位变化："+source.address(r-2,col)+"，须重新适配","error");
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel",LogisticsGramPricing.MODEL)
                    .put("areaName","巴西").put("countryCode","BR").put("zoneName","").put("originRegion","")
                    .put("weightFromKg",bounds[i]).put("weightToKg",bounds[i+1]).put("weightFromInclusive",false).put("weightToInclusive",true)
                    .put("minChargeWeightKg",.001).put("billingStepKg",.001).put("allowedMarks","普货").put("prohibitedMarks","带电、非液体化妆品")
                    .put("prohibitGeneralCargo",false).put("volumetric",false).put("volumeDivisor",0).put("maxSideCm",60)
                    .put("sourceMaxDimensionSumCm",90).put("notes",target.path("sourceNotes").asText())
                    .put("sourceWeightRange",source.text(r-2,col)).put("sourceWeightCell",source.address(r-2,col))
                    .put("sourceCountryCell",source.address(r,2)).put("sourcePriceCell",source.address(r,col))
                    .put("sourceFeeCell",source.address(r,col+1)).put("sourceFeeLabel",source.text(r-1,col+1))
                    .put("sourceMinimumWeightKind","note").put("sourceMinimumWeightCell",source.address(7,0))
                    .put("sourceMinimumWeightText",billing).put("sourceRuleCell",source.address(8,0));
            numeric(row,"pricePerKg",source,r,col,target,false);numeric(row,"registrationFee",source,r,col+1,target,false);
            // Excel numbers have 15 significant digits; retain source evidence while removing binary serialization tails.
            for(String field:List.of("pricePerKg","registrationFee"))if(row.path(field).isNumber()) {
                row.put("sourceRaw"+field,row.path(field).asText());
                row.put(field,row.path(field).decimalValue().round(new java.math.MathContext(15)).stripTrailingZeros());
            }
            if(row.path("pricePerKg").asDouble()<=0)issue(target,r+1,"pricePerKg","普货配送服务费必须大于0","error");
            warn(row,"仅普货：不含电池/非液体化妆品；实际及申报重量均不超过2kg；单边≤60cm、长宽高之和≤90cm，尺寸须按实际包裹核对");
            add(target,row,source,r,file);
        }
        return true;
    }

    private boolean parseKuailv(Source source,String file,Map<String,ObjectNode> channels) {
        if(kuailvEuropeSheet(source))return parseKuailvEurope(source,file,channels);
        for(var name:KUAILV_CHANNELS)if(kuailvContainsChannel(source,name))parseKuailvChannel(source,file,channels,name);
        source.parsedRows.forEach(source.filteredOtherRows::remove);
        return true;
    }

    private boolean parseKuailvEurope(Source source,String file,Map<String,ObjectNode> channels) {
        var target=selected(source,"快驴",KuailvEuropeSourceRules.NAME,"",0,channels);
        if(target==null)return true;
        int header=-1,country=-1,weight=-1,rate=-1,fee=-1;
        for(int r=0;r<=source.lastContentRow;r++) {
            var columns=new HashMap<String,Integer>();
            for(int c=0;c<source.width(r);c++) {
                String label=java.text.Normalizer.normalize(source.text(r,c),java.text.Normalizer.Form.NFKC).replaceAll("\\s+","").toUpperCase(Locale.ROOT);
                String key=switch(label){case "国家"->"country";case "重量"->"weight";case "单价(RMB/KG)"->"rate";case "挂号费(RMB/票)"->"fee";default->"";};
                if(!key.isBlank()&&columns.putIfAbsent(key,c)!=null)issue(target,r+1,"表头","欧洲小包重复关键列："+label,"error");
            }
            if(columns.size()<3)continue;
            if(header>=0){issue(target,r+1,"表头","欧洲小包存在多组价格表头","error");continue;}
            header=r;country=columns.getOrDefault("country",-1);weight=columns.getOrDefault("weight",-1);rate=columns.getOrDefault("rate",-1);fee=columns.getOrDefault("fee",-1);
            for(int c=0;c<source.width(r);c++)if(!columns.containsValue(c)&&!source.text(r,c).isBlank())
                issue(target,r+1,"表头","欧洲小包出现未适配列："+source.text(r,c),"error");
        }
        if(header<0||country<0||weight<0||rate<0||fee<0){issue(target,0,"表头","欧洲小包必须包含国家、重量、单价(RMB/KG)、挂号费(RMB/票)，禁止缺列补零","error");return true;}
        var minima=new HashMap<String,BigDecimal>();var minimumCells=new HashMap<String,String>();
        var previous=new HashMap<String,BigDecimal>();var notes=new LinkedHashSet<String>();
        boolean reference=false;
        for(int r=header+1;r<=source.lastContentRow;r++) {
            if(source.resolvedTexts(r).stream().anyMatch(t->clean(t).equals("渠道须知")))reference=true;
            if(reference){source.referenceRows.add(r);notes.addAll(source.rowTexts(r));continue;}
            if(source.rowEmpty(r))continue;
            String rawCountry=source.text(r,country),code=countryCode(rawCountry);
            if(KuailvEuropeSourceRules.EXCLUDED.contains(code)){source.filteredOtherRows.put(r,"用户限定欧盟国家，排除非欧盟目的地："+rawCountry);continue;}
            source.parsedRows.add(r);
            if(!KuailvEuropeSourceRules.EU.contains(code)){issue(target,r+1,"国家","欧洲小包国家缺失或不在确认的欧盟范围："+rawCountry,"error");continue;}
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel",LogisticsGramPricing.MODEL)
                    .put("areaName",countryName(rawCountry)).put("countryCode",code).put("zoneName","").put("originRegion","")
                    .put("sourceCountry",rawCountry).put("sourceCountryCode",code).put("sourceCountryCell",source.address(r,country))
                    .put("sourceWeightRange",source.text(r,weight)).put("sourceWeightCell",source.address(r,weight))
                    .put("sourcePriceCell",source.address(r,rate)).put("sourceFeeCell",source.address(r,fee)).put("sourceFeeLabel",source.text(header,fee))
                    .put("volumetric",true).put("volumeDivisor",10000)
                    .put("notes","用户指定：仅欧盟、保健品、免税、可发种子。原表尺寸、邮编、偏远和特殊操作费用说明保留供核对。")
                    .put("sourceRoundingConfirmation","2026-12-11 用户确认：重量按1g进位，公斤价乘计费重量加一次挂号费，运费按人民币分四舍五入")
                    .put("sourceEtaConfirmation","2026-11-11 用户确认：时效没有就不写，不借用美国时效");
            try {
                var band=KuailvEuropeSourceRules.band(source.text(r,weight));
                if(band.minimum()!=null){
                    var existing=minima.putIfAbsent(code,band.minimum());
                    if(existing!=null&&existing.compareTo(band.minimum())!=0)issue(target,r+1,"起重","同一国家首重冲突","error");
                    minimumCells.putIfAbsent(code,source.address(r,weight));
                }
                var minimum=minima.get(code);
                if(minimum==null)issue(target,r+1,"起重","国家首档缺少明确首重，不借用其他国家规则","error");
                else row.put("minChargeWeightKg",minimum).put("sourceMinimumWeightKind","column-inherited")
                        .put("sourceMinimumWeightCell",minimumCells.get(code)).put("sourceMinimumWeightText","原表首重(KG)="+minimum);
                var prev=previous.put(code,band.to());
                if(prev!=null&&(band.from().compareTo(prev)<0||band.from().subtract(prev).compareTo(new BigDecimal("0.001"))>0))
                    issue(target,r+1,"重量段","欧洲小包重量档位重叠或不连续，禁止遗漏价格后发布","error");
                if(prev==null&&minimum!=null&&band.from().compareTo(minimum)>0)issue(target,r+1,"重量段","欧洲小包首档不覆盖起重","error");
                row.put("weightFromKg",band.from()).put("weightToKg",band.to()).put("weightFromInclusive",prev==null||band.from().compareTo(prev)!=0).put("weightToInclusive",true);
            }catch(IllegalArgumentException e){issue(target,r+1,"重量段",e.getMessage(),"error");continue;}
            numeric(row,"pricePerKg",source,r,rate,target,false);numeric(row,"registrationFee",source,r,fee,target,false);
            if(row.path("pricePerKg").asDouble()<=0)issue(target,r+1,"单价","欧洲小包公斤价必须大于0","error");
            if(code.equals("MT"))row.put("sourceWeightConfirmation","2026-11-11 用户确认：马耳他按价格行0–20kg计费，覆盖原表须知2kg限制");
            if(code.equals("RO"))row.put("sourceFeeConfirmation","2026-11-11 用户确认：没有手续费，按照价格行计费，不加原表须知中的5欧手续费");
            warn(row,"原表尺寸、邮编、偏远及特殊操作费用需按实际包裹核对");
            add(target,row,source,r,file);
        }
        if(!reference)issue(target,0,"渠道须知","欧洲小包缺少渠道须知，须核对附加费和限制","error");
        target.put("sourceNotes",String.join("\n",notes));
        return true;
    }
    private boolean parseKuailvChannel(Source source,String file,Map<String,ObjectNode> channels,String channelName) {
        var target=selected(source,"快驴",channelName,"",0,channels);
        if(target==null)return true;
        target.put("logisticsAttribute","保健品"); // Explicit user mapping, independent of supplier prose.
        int header=-1,name=-1,weight=-1,rate=-1,fee=-1,eta=-1,attribute=-1;
        for(int r=0;r<=source.lastContentRow;r++) {
            var found=new HashMap<String,Integer>();
            for(int c=0;c<source.width(r);c++) {
                String label=java.text.Normalizer.normalize(source.text(r,c),java.text.Normalizer.Form.NFKC).replaceAll("\\s+","").toLowerCase(Locale.ROOT);
                String key=switch(label) {
                    case "渠道名","渠道名称" -> "name";
                    case "重量段(kg)","重量区间(kg)" -> "weight";
                    case "运费(元/kg)","单价(rmb/kg)" -> "rate";
                    case "处理费(元/票)","挂号费(rmb/票)" -> "fee";
                    case "时效(自然日)" -> "eta";
                    case "发货属性" -> "attribute";
                    default -> "";
                };
                // Merged header children repeat the anchor, not a second pricing column.
                if(!key.isBlank()&&source.cell(r,c)!=null&&source.cell(r,c).getColumnIndex()==c&&source.cell(r,c).getRowIndex()==r&&!source.parsingText(source.cell(r,c)).isBlank()
                        &&found.putIfAbsent(key,c)!=null)issue(target,r+1,"表头","快驴重复关键列："+label,"error");
            }
            if(!found.containsKey("name")||!found.containsKey("weight"))continue;
            if(header>=0){issue(target,r+1,"表头","快驴存在多组价格表头，需核对后导入","error");continue;}
            header=r;name=found.get("name");weight=found.get("weight");rate=found.getOrDefault("rate",-1);
            fee=found.getOrDefault("fee",-1);eta=found.getOrDefault("eta",-1);attribute=found.getOrDefault("attribute",-1);
            for(int c=0;c<source.width(r);c++) {
                var label=source.text(r,c);
                if(c!=rate&&c!=fee&&label.matches("(?s).*(?:运费|单价|处理费|挂号费|附加费|燃油费|首重|续重).*"))
                    issue(target,r+1,"计费列","快驴出现未适配计费列："+label,"error");
            }
        }
        if(header<0||rate<0||fee<0) {
            issue(target,0,"表头","快驴必须包含渠道名、重量段(KG)、运费(元/kg)、处理费(元/票)，禁止缺列补零","error");return true;
        }
        var notes=new LinkedHashSet<String>();boolean reference=false;boolean minimum=false;boolean rounding=false;boolean noExtraFee=false;
        for(int r=header+1;r<=source.lastContentRow;r++) {
            String label=source.text(r,name);
            if(clean(label).equals("渠道说明"))reference=true;
            if(reference) {
                source.referenceRows.add(r);
                String note=String.join(" | ",new LinkedHashSet<>(source.resolvedTexts(r)));notes.add(note);
                if(note.replaceAll("\\s+","").contains("起重均为1g"))minimum=true;
                for(var text:source.rowTexts(r)) {
                    var normalized=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC).replaceAll("\\s+","");
                    if(normalized.matches("(?s)^起重均为1g,计费向上取整(?:,计费向上取整)?;.*"))rounding=true;
                }
                if(note.contains("附加费")) {
                    if(source.resolvedTexts(r).stream().anyMatch(t->t.trim().equals("无")))noExtraFee=true;
                    else issue(target,r+1,"附加费","快驴附加费说明发生变化，须适配后导入","error");
                }
                continue;
            }
            if(source.rowEmpty(r))continue;
            if(!CompanyChannelScope.normalize(label).equals(CompanyChannelScope.normalize(channelName))) {
                if(label.isBlank()&&(!source.text(r,weight).isBlank()||!source.text(r,rate).isBlank()||!source.text(r,fee).isBlank()))
                    issue(target,r+1,"渠道","价格行缺少明确渠道归属，禁止按上一行猜测","error");
                source.filteredOtherRows.put(r,"非当前指定的"+channelName+"渠道");continue;
            }
            source.parsedRows.add(r);
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel",LogisticsGramPricing.MODEL)
                    .put("areaName","美国").put("countryCode","US").put("zoneName","").put("originRegion","")
                    .put("sourceCountry",channelName+"渠道目的地").put("sourceCountryCode","US")
                    .put("sourceChannel",label).put("sourceChannelCell",source.address(r,name))
                    .put("sourceWeightRange",source.text(r,weight)).put("sourceWeightCell",source.address(r,weight))
                    .put("sourcePriceCell",source.address(r,rate)).put("sourceFeeCell",source.address(r,fee))
                    .put("sourceFeeLabel",source.text(header,fee)).put("sourceCargoAttribute",source.text(r,attribute));
            try {
                var range=parseRange(source.text(r,weight));
                row.put("weightFromKg",range.from).put("weightToKg",range.to)
                        .put("weightFromInclusive",range.includeFrom).put("weightToInclusive",range.includeTo);
            } catch(IllegalArgumentException e){issue(target,r+1,"重量段",e.getMessage(),"error");continue;}
            numeric(row,"pricePerKg",source,r,rate,target,false);numeric(row,"registrationFee",source,r,fee,target,false);
            if(eta>=0){var transit=parseEta(source.text(r,eta),source.address(r,eta));if(transit!=null)applyEta(row,transit,"row");}
            row.put("notes","按用户指定映射为保健品；原表发货属性："+source.text(r,attribute));
            row.put("sourceRoundingConfirmation","2026-12-11 用户确认：重量按1g进位，公斤价乘计费重量加一次处理费，运费按人民币分四舍五入");
            add(target,row,source,r,file);
        }
        target.put("sourceNotes",String.join("\n",notes));
        if(!minimum)issue(target,0,"起重","快驴缺少已核对的1g起重说明或说明发生变化，需重新核对","error");
        if(!rounding)issue(target,0,"计费规则","快驴计费取整说明缺失或发生变化，不能套用已确认规则","error");
        if(!noExtraFee)issue(target,0,"附加费","快驴缺少已核对的无附加费说明，需重新核对","error");
        var ordered=new ArrayList<JsonNode>();target.path("rows").forEach(ordered::add);
        ordered.sort(Comparator.comparingDouble(r->r.path("weightFromKg").asDouble()));
        BigDecimal previous=BigDecimal.ZERO;
        for(var row:ordered) {
            var start=row.path("weightFromKg").decimalValue();var gap=start.subtract(previous);
            if(gap.signum()<0||gap.compareTo(new BigDecimal("0.001"))>0)
                issue(target,row.path("sourceRow").asInt(),"重量段","快驴重量档位不连续或重叠，禁止部分价格替换","error");
            previous=row.path("weightToKg").decimalValue();
        }
        for(var value:target.path("rows"))if(minimum)((ObjectNode)value).put("minChargeWeightKg",new BigDecimal("0.001"))
                .put("sourceMinimumWeightKind","note").put("sourceMinimumWeightText","原表：起重均为1g");
        return true;
    }

    private boolean parseSunyou(Source source,String file,Map<String,ObjectNode> channels) {
        var product=sunyouProduct(source);
        if(product==null)return false;
        var sourceCodes=titleProductCodes(source,SunyouSourceRules.PROVIDER);
        String actualCode=sourceCodes.size()==1?sourceCodes.iterator().next():"";
        var target=selected(source,SunyouSourceRules.PROVIDER,product.name(),actualCode,0,channels);
        if(target==null)return true;
        if(sourceCodes.size()>1)issue(target,0,"产品代码","同一渠道标题包含多个产品代码，需核对归属","error");
        int header=-1,rate=-1,fee=-1,limit=-1,code=-1,country=-1,minimum=-1,minimumHeader=-1,english=-1;
        for(int r=0;r<=source.lastContentRow;r++) {
            int foundRate=-1,foundFee=-1,foundLimit=-1;
            for(int c=0;c<source.width(r);c++) {
                var label=clean(source.text(r,c));
                if(label.matches("(?i)单价[（(]元/KG[)）]"))foundRate=c;
                if(label.matches("处理费[（(]元/件[)）]"))foundFee=c;
                if(label.matches("(?i)限重[（(]KG[)）]"))foundLimit=c;
            }
            if(foundRate<0||foundFee<0||foundLimit<0)continue;
            rate=foundRate;fee=foundFee;limit=foundLimit;header=r;
            for(int h=r;h<=Math.min(r+2,source.lastContentRow);h++)for(int c=0;c<source.width(h);c++) {
                if(clean(source.text(h,c)).equals("代码"))code=c;
                if(clean(source.text(h,c)).equals("中文"))country=c;
                if(clean(source.text(h,c)).equals("英文"))english=c;
                if(clean(source.text(h,c)).matches("(?i)(?:最低计费重量|最小计费重量|起重)[（(]?(?:KG|G|公斤|千克|克)[)）]?")){minimum=c;minimumHeader=h;}
            }
            for(int c=0;c<source.width(r);c++) {
                var label=clean(source.text(r,c));
                if(c!=rate&&c!=fee&&c!=limit&&c!=minimum&&label.matches("(?s).*(?:运费|单价|处理费|附加费|首重|续重|进位).*"))
                    issue(target,r+1,"计费列","顺友出现新的计费列，禁止忽略："+label,"error");
            }
            break;
        }
        if(header<0||code<0||country<0) {
            issue(target,0,"表头","顺友必须包含国家代码、中文、单价(元/KG)、处理费(元/件)和限重(KG)","error");return true;
        }
        var previous=new HashMap<String,BigDecimal>();var notes=new LinkedHashSet<String>();boolean reference=false;
        for(int r=header+1;r<=source.lastContentRow;r++) {
            if(referenceSection(source,r))reference=true;
            if(reference&&source.text(r,code).equals("代码")&&source.text(r,rate).equals(source.text(header,rate))
                    &&source.text(r,fee).equals(source.text(header,fee))&&source.text(r,limit).equals(source.text(header,limit)))reference=false;
            if(reference){source.referenceRows.add(r);notes.add(String.join(" | ",new LinkedHashSet<>(source.resolvedTexts(r))));continue;}
            String countryCode=source.text(r,code).trim().toUpperCase(Locale.ROOT),label=source.text(r,country);
            if(countryCode.equals("代码")||source.rowEmpty(r))continue;
            boolean priceCandidate=countryCode.matches("[A-Z]{2}");
            for(int c:List.of(rate,fee,limit)) {
                var value=source.text(r,c);if(!value.isBlank()&&!value.equals(source.text(r,code)))priceCandidate=true;
            }
            if(!priceCandidate){notes.add(String.join(" | ",new LinkedHashSet<>(source.resolvedTexts(r))));continue;}
            source.parsedRows.add(r);
            String zone="";var zoneMatch=Pattern.compile("[（(]([1-9一二三四五六七八九][0-9]*)区[)）]$").matcher(label);
            if(zoneMatch.find()){zone=normalizeZone(zoneMatch.group(1)+"区");label=label.substring(0,zoneMatch.start()).trim();}
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel","per-kg")
                .put("areaName",label).put("countryCode",countryCode).put("zoneName",zone)
                .put("sourceProductCode",actualCode).put("sourceCountry",source.text(r,country))
                .put("sourceCountryCode",countryCode).put("sourceWeightRange",source.text(r,limit))
                .put("sourceWeightCell",source.address(r,limit)).put("sourceFeeLabel",source.text(header,fee))
                .put("sourcePriceCell",source.address(r,rate)).put("sourceFeeCell",source.address(r,fee));
            // Read all critical numbers through the same cached-formula/error checks as other adapters.
            numeric(row,"weightToKg",source,r,limit,target,false);source.priceCellsParsed--;
            if(!row.has("weightToKg"))continue;
            var end=row.path("weightToKg").decimalValue();var key=countryCode+"|"+zone;
            var start=previous.getOrDefault(key,BigDecimal.ZERO);
            row.put("weightFromKg",start).put("weightFromInclusive",false).put("weightToInclusive",true)
                .put("sourceWeightKind","consecutive-upper-limits");
            if(end.compareTo(start)<=0)issue(target,r+1,"限重","同一国家/分区限重必须严格递增，禁止重复或倒序价格档位","error");
            else previous.put(key,end);
            var rowNotes=new LinkedHashSet<String>();
            for(int c=0;c<source.width(r);c++)if(c!=rate&&c!=fee&&c!=limit&&c!=code&&c!=country&&c!=minimum&&c!=english) {
                var value=source.text(r,c);if(!value.isBlank())rowNotes.add(value);
            }
            var note=String.join(" | ",rowNotes);
            if(note.matches("(?s).*(关闭|暂停|关停|停收|停止收寄).*")) {
                source.filteredOtherRows.put(r,"原表标记关闭/暂停服务："+note);continue;
            }
            numeric(row,"pricePerKg",source,r,rate,target,false);numeric(row,"registrationFee",source,r,fee,target,false);
            if(minimum>=0) {
                numeric(row,"minChargeWeightKg",source,r,minimum,target,false);source.priceCellsParsed--;
                if(row.has("minChargeWeightKg")) {
                    var unit=clean(source.text(minimumHeader,minimum)).toUpperCase(Locale.ROOT);
                    if(!unit.matches(".*(?:KG|公斤|千克).*"))row.put("minChargeWeightKg",row.path("minChargeWeightKg").decimalValue().movePointLeft(3));
                    row.put("sourceMinimumWeightKind","column").put("sourceMinimumWeightCell",source.address(r,minimum))
                        .put("sourceMinimumWeightText",source.text(minimumHeader,minimum)+"="+source.text(r,minimum));
                }
            }
            row.put("notes",note);add(target,row,source,r,file);
        }
        target.put("sourceNotes",String.join("\n",notes));
        if(notes.stream().anyMatch(n->n.matches("(?s).*(?:进位|向上取整|续重).*")))
            issue(target,0,"计费规则","顺友新增进位或续重说明，需适配后再导入，禁止继续按实际重量计费","error");
        return true;
    }

    private void applySunyouReferences(ArrayNode sheets,Map<String,ObjectNode> channels) {
        for(var channel:channels.values()) {
            if(!channel.path("channelName").asText().equals("顺速宝(特货)"))continue;
            var reference=channel.putArray("sourceSupplementarySheets");
            for(var sheet:sheets)if(sheet.path("name").asText().contains("附加费"))reference.add(sheet.deepCopy());
            if(!reference.isEmpty())for(var value:channel.path("rows"))warn((ObjectNode)value,"顺速宝特货另有附加费、禁运品类和不通邮邮编说明，请核对原表附加费页；基础运费不包含条件性费用");
        }
    }

    private ObjectNode selected(Source source,String provider,String name,String code,int row,Map<String,ObjectNode> channels) {
        return selected(source,provider,name,code,row,channels,false);
    }

    private CompanyChannelScope.Match sheetIdentity(Source source,String provider,String name,String code) {
        if(source.scope.unrestricted())return source.scope.match(provider,name,code);
        var identity=source.titleIdentities.computeIfAbsent(provider,p->titleIdentity(source,p));
        var title=identity.evidence().isEmpty()?null:identity.decision();
        if(title!=null&&title.status().equals("ambiguous"))return title;
        // The worksheet is only a fallback, so its name must not contradict an explicit product code.
        var byCode=source.scope.match(provider,"",code);
        if(byCode.status().equals("ambiguous"))return byCode;
        if(byCode.entry()!=null) {
            if(title!=null&&title.entry()!=null&&!title.entry().path("id").equals(byCode.entry().path("id")))
                return new CompanyChannelScope.Match("ambiguous","表内标题与产品代码指向不同渠道",null);
            return byCode;
        }
        return title!=null?title:source.scope.match(provider,name,code);
    }

    private String sheetChannelName(Source source,String provider) {
        var decision=sheetIdentity(source,provider,source.sheet.getSheetName().trim(),"");
        return decision.accepted()&&decision.entry()!=null?decision.entry().path("channelName").asText():source.sheet.getSheetName().trim();
    }

    private ObjectNode selected(Source source,String provider,String name,String code,int row,Map<String,ObjectNode> channels,boolean sheetFallback) {
        // An explicit Rongding code must never be replaced by a worksheet/title fallback.
        var decision=provider.equals("容鼎")&&!code.isBlank()?source.scope.matchSourceCell(provider,name,code)
                :sheetFallback?sheetIdentity(source,provider,name,code):source.scope.matchSourceCell(provider,name,code);
        TitleIdentity title=sheetFallback?source.titleIdentities.get(provider):null;
        var key=CompanyChannelScope.normalize(provider)+"|"+CompanyChannelScope.normalize(name)+"|"+CompanyChannelScope.normalize(code);
        if(source.matchKeys.add(key)){
            var report=source.matches.addObject().put("providerName",provider).put("channelName",name).put("productCode",code)
                    .put("sourceRow",row+1).put("status",decision.status()).put("reason",decision.reason());
            if(decision.entry()!=null)report.put("companyChannelId",decision.entry().path("id").asText());
            if(title!=null&&!title.evidence().isEmpty()) {
                report.put("matchMethod","header-title").set("titleEvidence",title.evidence().deepCopy());
                if(decision.entry()!=null)report.put("matchedChannelName",decision.entry().path("channelName").asText());
            }
        }
        if(!decision.accepted()) {source.parsedRows.add(row);source.ambiguous|=decision.status().equals("ambiguous");return null;}
        String canonical=decision.entry()==null?name:decision.entry().path("channelName").asText();
        if(provider.equals("极通环球")&&ZA_CHANNELS.contains(canonical)&&!clean(source.sheet.getSheetName()).equalsIgnoreCase(ZA_DDP))
            throw AppException.unprocessable("南非DDP渠道仅允许从南非专线(DDP)表更新");
        var target=channel(provider,canonical,channels);CompanyChannelScope.identify(target,decision);
        if(LogisticsProductIdentity.codeConflict(provider,canonical,code))issue(target,row+1,"渠道身份","名称与产品代码指向不同产品，需核对归属","error");
        if(!source.scope.unrestricted()&&!source.scope.match(provider,name,"").accepted()&&LogisticsProductIdentity.nameAttributeConflict(name,canonical))
            issue(target,row+1,"货物属性","仅代码匹配，但原表名称与登记渠道的货物属性不同","error");
        return target;
    }

    private String sourceAttribute(Source source,int row) {
        if(source.attributeColumns==null) {
            source.attributeColumns=new HashMap<>();int column=-1;
            for(int r=0;r<=source.lastContentRow;r++) {
                for(int c=0;c<source.width(r);c++)if(Set.of("货物属性","可走货属性","产品属性","渠道属性").contains(clean(source.text(r,c))))column=c;
                source.attributeColumns.put(r,column);
            }
        }
        return source.text(row,source.attributeColumns.getOrDefault(row,-1));
    }

    private void validateRongdingIdentities(ArrayNode sheets,Map<String,ObjectNode> channels) {
        var matchedNames=new HashSet<String>();var rejected=new ArrayList<ObjectNode>();
        for(var sheet:sheets)for(var value:sheet.path("channelMatches")) {
            if(!value.path("providerName").asText().equals("容鼎"))continue;
            var match=(ObjectNode)value;
            if(match.path("status").asText().equals("matched"))matchedNames.add(CompanyChannelScope.normalize(match.path("channelName").asText()));
            else {var evidence=match.deepCopy();evidence.put("sourceSheet",sheet.path("name").asText());rejected.add(evidence);}
        }
        for(var match:rejected) {
            if(!match.path("status").asText().equals("ambiguous")&&!matchedNames.contains(CompanyChannelScope.normalize(match.path("channelName").asText())))continue;
            for(var channel:channels.values()) {
                if(!channel.path("providerName").asText().equals("容鼎"))continue;
                issue(channel,match.path("sourceRow").asInt(),"容鼎渠道身份冲突","同一原表存在冲突或同名价格组中混入未登记代码，禁止部分价格替换："+match.path("reason").asText(),"error");
                var finding=(ObjectNode)channel.path("issues").get(channel.path("issues").size()-1);
                finding.put("sourceSheet",match.path("sourceSheet").asText()).set("sourceIdentity",match.deepCopy());
            }
        }
    }

    private record TitleIdentity(CompanyChannelScope.Match decision,ArrayNode evidence) {}
    private TitleIdentity titleIdentity(Source source,String provider) {
        var hits=new LinkedHashMap<String,CompanyChannelScope.Match>();
        var evidence=mapper.createArrayNode();boolean ambiguous=false,priceHeader=false;
        // Scan title/header cells before the first price header, never price rows or footer notes.
        for(int r=0;r<=Math.min(39,source.lastContentRow);r++) {
            if(provider.equals("通邮")&&hits.values().stream().anyMatch(hit->hit.entry().path("channelName").asText().equals("TY-E邮宝"))
                    &&source.rowTexts(r).stream().anyMatch(text->text.replaceAll("\\s","").matches("运费[（(]元/[kK][gG][)）]"))
                    &&source.rowTexts(r).stream().anyMatch(text->text.replaceAll("\\s","").matches("处理费[（(]元/票[)）]"))){priceHeader=true;break;}
            if(detect(source,r,provider)!=null||source.text(r,0).equals(LogisticsWorkbookService.HEADERS.getFirst())&&source.text(r,1).equals("国家简码")){priceHeader=true;break;}
            for(int c=0;c<Math.min(80,source.width(r));c++) {
                var text=source.text(r,c).trim();
                if(text.isBlank()||text.length()>500||!source.address(r,c).equals(new CellReference(r,c).formatAsString()))continue;
                var candidates=new LinkedHashSet<String>();candidates.add(text);
                candidates.addAll(Arrays.asList(text.split("[/／|｜\\r\\n;；]+")));
                for(var candidate:candidates) {
                    var label=candidate.trim();
                    var match=source.scope.matchTitles(provider,List.of(label));
                    if(match==null)continue;
                    ambiguous|=match.status().equals("ambiguous");
                    if(match.entry()!=null)hits.put(match.entry().path("id").asText(),match);
                    evidence.addObject().put("cell",source.address(r,c)).put("text",text).put("matchedText",label);
                }
            }
        }
        if(!priceHeader)return new TitleIdentity(new CompanyChannelScope.Match("filtered","未找到可关联的价格表头",null),mapper.createArrayNode());
        if(ambiguous||hits.size()>1)return new TitleIdentity(new CompanyChannelScope.Match("ambiguous","页内标题匹配多个公司渠道，需确认归属",null),evidence);
        var match=hits.isEmpty()?new CompanyChannelScope.Match("filtered","页内标题未匹配登记渠道",null):hits.values().iterator().next();
        return new TitleIdentity(match,evidence);
    }

    private static boolean referenceOnlySheet(String sheetName) {
        var name=clean(sheetName);
        if(Set.of("产品税率参考表","欧洲国家对应税率表","部分HS原关税").contains(name))return true;
        return postalReferenceSheet(name)||Set.of("墨西哥邮编","usps分区&Y2最优落地点参考","欧盟国家对应税率表参考","查询与赔偿方案","国家二字码","部分国家州城市对应关系","国家分组-澳洲邮编","澳大利亚分区","爱尔兰HPRA要求").contains(name)||name.matches("(?i).*(目录|派送范围|价格区域对应|禁运|禁限运|违禁品|处罚条款|异形件|说明|免责声明|须知|货物交接要求|托运条款|税率参照|VAT.*税率|禁塑令|VAT费率|揽收区域|理赔标准|赔偿标准|名牌录|可承运品类|无签收轨迹|WpsReserved_CellImgList|清单$|附件$).*");
    }
    private static boolean postalReferenceSheet(String name) {
        if(Set.of("英国皇邮偏远表","美国附属岛屿邮编","南非尾程邮编","服装服务邮编").contains(name))return true;
        return name.matches(".*((邮编|邮政编码).*(分区|可达|不可达|偏远|无服务)|(分区|分组|通达|可达|不可达|偏远|不提供服务|无服务|可发货).*(邮编|邮政编码)).*");
    }
    private static boolean systemMetadataCandidate(String sheetName) {return clean(sheetName).equals("填写说明");}
    private static byte[] filterReferenceSheetData(byte[] bytes,String filename) throws Exception {
        if(!filename.toLowerCase(Locale.ROOT).endsWith(".xlsx"))return bytes;
        byte[] workbookXml=null,relationshipsXml=null;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for(ZipEntry entry;(entry=zip.getNextEntry())!=null;) {
                if(entry.getName().equals("xl/workbook.xml"))workbookXml=zip.readAllBytes();
                else if(entry.getName().equals("xl/_rels/workbook.xml.rels"))relationshipsXml=zip.readAllBytes();
            }
        }
        if(workbookXml==null||relationshipsXml==null)return bytes;
        var factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);factory.setFeature("http://xml.org/sax/features/external-general-entities",false);factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var builder=factory.newDocumentBuilder();
        var relationships=builder.parse(new ByteArrayInputStream(relationshipsXml));var targets=new HashMap<String,String>();
        var relationshipNodes=relationships.getElementsByTagNameNS("*","Relationship");
        for(int i=0;i<relationshipNodes.getLength();i++){var element=(org.w3c.dom.Element)relationshipNodes.item(i);targets.put(element.getAttribute("Id"),element.getAttribute("Target"));}
        var workbook=builder.parse(new ByteArrayInputStream(workbookXml));var stripped=new HashSet<String>();var sheetNodes=workbook.getElementsByTagNameNS("*","sheet");
        for(int i=0;i<sheetNodes.getLength();i++){
            var element=(org.w3c.dom.Element)sheetNodes.item(i);var sheetName=element.getAttribute("name");
            if(!referenceOnlySheet(sheetName)||systemMetadataCandidate(sheetName))continue;
            var relation=element.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships","id");var target=targets.get(relation);if(target==null||target.isBlank())continue;
            var normalized=normalizeWorkbookTarget(target);if(!normalized.isBlank())stripped.add(normalized);
        }
        var output=new java.io.ByteArrayOutputStream(bytes.length);var emptySheet="<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData/></worksheet>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try(var input=new ZipInputStream(new ByteArrayInputStream(bytes));var zip=new ZipOutputStream(output)) {
            for(ZipEntry entry;(entry=input.getNextEntry())!=null;){var copy=new ZipEntry(entry.getName());if(entry.getTime()>=0)copy.setTime(entry.getTime());zip.putNextEntry(copy);if(!entry.isDirectory()){if(stripped.contains(entry.getName()))zip.write(emptySheet);else if(entry.getName().matches("xl/worksheets/sheet[0-9]+\\.xml"))LogisticsWorksheetCompactor.copy(input,zip);else input.transferTo(zip);}zip.closeEntry();}
        }
        return output.toByteArray();
    }
    private static String normalizeWorkbookTarget(String target) {
        var raw=target.replace('\\','/');if(raw.contains(":"))return "";
        while(raw.startsWith("/"))raw=raw.substring(1);
        var parts=new ArrayDeque<String>();if(!raw.startsWith("xl/"))parts.add("xl");
        for(var part:raw.split("/")) {
            if(part.isBlank()||part.equals("."))continue;
            if(part.equals("..")){if(parts.isEmpty())return "";parts.removeLast();}
            else parts.add(part);
        }
        var normalized=String.join("/",parts);
        return normalized.startsWith("xl/worksheets/")&&normalized.endsWith(".xml")?normalized:"";
    }
    private static boolean coverageReferenceSheet(String sheetName) {
        var name=clean(sheetName);
        return postalReferenceSheet(name)||Set.of("墨西哥邮编","澳大利亚分区","usps分区&Y2最优落地点参考").contains(name)||name.matches(".*(派送范围|价格区域对应|揽收区域|禁运|禁限运|违禁品|异形件|可承运品类|无签收轨迹).*");
    }
    private static boolean referenceAppliesToChannel(String reference,String channel) {
        var ref=clean(reference).replaceAll("(?i)(不提供服务的|可达区域|偏远|邮编|邮政编码|及分区|分区|派送范围|清单)","").replaceAll("[^\\p{L}\\p{N}]","").toLowerCase(Locale.ROOT);
        var candidate=clean(channel).replaceAll("[^\\p{L}\\p{N}]","").replaceAll("^(花海|容鼎|通邮|万邦|云速递|递四方|极通环球|云途|燕文|顺丰)","").toLowerCase(Locale.ROOT);
        return ref.length()>=2&&candidate.length()>=4&&(ref.contains(candidate)||candidate.contains(ref));
    }

    private static void applySfPhilippines(ObjectNode c,Map<String,String> sfPostalZones) {
        var zoneRates=new HashMap<String,ObjectNode>();
        for(var value:c.path("rows"))if(SfPhilippinesTariff.applies(value)){
            var rate=(ObjectNode)value;String zone=rate.path("zoneName").asText();
            if(zoneRates.putIfAbsent(zone,rate)!=null)throw AppException.unprocessable("顺丰菲律宾第"+rate.path("sourceRow").asInt()+"行分区价重复："+zone);
            var zips=new ArrayList<String>();for(var entry:sfPostalZones.entrySet())if(entry.getValue().equals(zone))zips.add(entry.getKey());
            if(zips.isEmpty())throw AppException.unprocessable("顺丰菲律宾缺少可达邮编："+zone);
            rate.put("zonePostalCode",String.join(",",zips));
        }
        if((!zoneRates.isEmpty()||!sfPostalZones.isEmpty())&&!zoneRates.keySet().equals(SfPhilippinesTariff.ZONES))
            throw AppException.unprocessable("顺丰菲律宾须完整核对四个分区");
        if (!zoneRates.isEmpty()) {
            var priceSource = zoneRates.get("PH-4");
            for (var rate : zoneRates.values()) {
                rate.set("firstWeightPrice", priceSource.get("firstWeightPrice"));
                rate.set("nextWeightPrice", priceSource.get("nextWeightPrice"));
                rate.put("priceSourceZone", "PH-4");
                rate.set("priceSourceRow", priceSource.get("sourceRow"));
            }
        }
    }

    private void blockSfReview(ObjectNode cd,ObjectNode priceReport,ObjectNode sourceReport,AppException failure) {
        String[] parts=failure.getMessage().split("。",2);
        String message=parts[0];
        String action=parts.length>1&&!parts[1].isBlank()?parts[1]:
                "请核对 PH-1 至 PH-4 的价格、可达邮编和分区，对照原表修正后重新上传。";
        var loc=Pattern.compile("([A-Z]{1,3})([1-9][0-9]{0,6})|第([1-9][0-9]{0,6})行").matcher(message);
        int row=0;
        String location="";
        if(loc.find()) {
            location=loc.group();
            row=Integer.parseInt(loc.group(3)!=null?loc.group(3):loc.group(2));
        }
        priceReport.put("status","blocked").put("priceRows",0).put("priceCellsParsed",0)
                .put("channels",1).put("errors",1);
        sourceReport.put("templateStatus","adapter-required").put("message",message)
                .put("errorLocation",location).put("errorAction",action);
        cd.putArray("rows");
        cd.putArray("issues");
        cd.put("validRows",0).put("errors",1).put("templateStatus","adapter-required").put("parserVersion",VERSION);
        issue(cd,row,"菲律宾首续重及邮编",message+"。"+action,"error");
        ((ObjectNode)cd.path("issues").get(0)).put("sourceSheet",sourceReport.path("name").asText());
    }

    private void validateMergedSheets(ObjectNode channel) {
        var rows=new ArrayList<JsonNode>();channel.path("rows").forEach(rows::add);
        for(int i=0;i<rows.size();i++)for(int j=i+1;j<rows.size();j++) {
            var a=rows.get(i);var b=rows.get(j);
            if(a.path("sourceSheet").equals(b.path("sourceSheet")))continue;
            boolean sameScope=true;
            for(var field:List.of("countryCode","areaName","zoneName","originRegion"))if(!a.path(field).equals(b.path(field)))sameScope=false;
            if(!sameScope)continue;
            double from=Math.max(a.path("weightFromKg").asDouble(),b.path("weightFromKg").asDouble());
            double to=Math.min(a.path("weightToKg").asDouble(),b.path("weightToKg").asDouble());
            if(from<to || (from==to && includes(a,from) && includes(b,from))) {
                issue(channel,b.path("sourceRow").asInt(),"跨表重量段","同一渠道不同工作表的重量档位重叠，必须核对后才能覆盖价格","error");
                var finding=(ObjectNode)channel.path("issues").get(channel.path("issues").size()-1);
                finding.put("sourceSheet",b.path("sourceSheet").asText()).put("rowKey",b.path("rowKey").asText())
                        .put("relatedSourceSheet",a.path("sourceSheet").asText()).put("relatedSourceRow",a.path("sourceRow").asInt()).put("relatedRowKey",a.path("rowKey").asText());
                channel.put("errors",channel.path("errors").asInt()+1).put("quoteReady",false);
            }
        }
    }
    private static boolean includes(JsonNode row,double value) {
        return (value>row.path("weightFromKg").asDouble()||row.path("weightFromInclusive").asBoolean())
                &&(value<row.path("weightToKg").asDouble()||row.path("weightToInclusive").asBoolean());
    }

    private void parseStandard(Source source,int header,String fallback,String file,Map<String,ObjectNode> channels) {
        var headers=new HashMap<String,Integer>();
        for(int c=0;c<100;c++) headers.put(source.text(header,c),c);
        if(!source.scope.unrestricted()){
            boolean any=false;
            for(int r=header+1;r<=source.lastContentRow;r++)if(!source.rowEmpty(r)){
                var provider=defaultText(value(source,r,headers,"物流商"),fallback);
                var name=defaultText(value(source,r,headers,"渠道名称"),source.sheet.getSheetName());
                var code=defaultText(value(source,r,headers,"原产品代码"),value(source,r,headers,"产品代码"));
                boolean sheetFallback=value(source,r,headers,"渠道名称").isBlank();
                if((sheetFallback?sheetIdentity(source,provider,name,code):source.scope.match(provider,name,code)).accepted())any=true;
                else selected(source,provider,name,code,r,channels,sheetFallback);
            }
            if(!any)return;
        }
        for(int c=0;c<LogisticsWorkbookService.HEADERS.size();c++)if(!source.text(header,c).equals(LogisticsWorkbookService.HEADERS.get(c)))throw AppException.unprocessable("标准模板列头不完整或顺序错误："+source.sheet.getSheetName());
        for(int r=header+1;r<=source.lastContentRow;r++) {
            if(source.rowEmpty(r))continue;
            var pricingModel=value(source,r,headers,"计费方式");
            final int sourceRowIndex=r;
            if(pricingModel.equals("first-next")||pricingModel.contains("首重")||pricingModel.contains("续重")
                    ||List.of("首重","首重价","续重","续重单价").stream().anyMatch(label->hasFirstNextValue(value(source,sourceRowIndex,headers,label)))) {
                source.filteredFirstNextRows.add(r);continue;
            }
            if(!pricingModel.equals(LogisticsPiecePricing.MODEL)&&(pricingModel.equals("interval")||hasFirstNextValue(value(source,r,headers,"区间运费")))){source.filteredOtherRows.put(r,"整票档位价");continue;}
            var name=value(source,r,headers,"渠道名称"); var prov=value(source,r,headers,"物流商");
            var effectiveProvider=prov.isBlank()?fallback:prov;
            if(effectiveProvider.equals(QiaojieSourceRules.PROVIDER)&&!QiaojieSourceRules.allowed(name,
                    defaultText(value(source,r,headers,"原产品代码"),value(source,r,headers,"产品代码")))) {
                source.filteredOtherRows.put(r,"巧捷仅限登记的四个渠道");continue;
            }
            if(effectiveProvider.equals(JisuSourceRules.PROVIDER)&&!JisuSourceRules.allowedStandard(
                    defaultText(value(source,r,headers,"国家简码"),countryCode(value(source,r,headers,"区域名称"))),name,
                    defaultText(value(source,r,headers,"原产品代码"),value(source,r,headers,"产品代码")))) {
                source.filteredOtherRows.put(r,"急速国际仅限美国邮编敏感货");continue;
            }
            var sourceOrigin=value(source,r,headers,"发货区域");
            if(excludeSouthChinaPrice(effectiveProvider,sourceOrigin)){source.parsedRows.add(r);continue;}
            if(effectiveProvider.equals("闪电猴")&&!defaultText(value(source,r,headers,"国家简码"),countryCode(value(source,r,headers,"区域名称"))).equals("US")){source.filteredOtherRows.put(r,"闪电猴仅限美国");continue;}
            var target=selected(source,effectiveProvider,name.isBlank()?source.sheet.getSheetName():name,defaultText(value(source,r,headers,"原产品代码"),value(source,r,headers,"产品代码")),r,channels,name.isBlank());
            if(target==null)continue;
            if(QiaojieSourceRules.usOnly(target.path("channelName").asText(),defaultText(value(source,r,headers,"原产品代码"),value(source,r,headers,"产品代码")),target.path("companyChannelId").asText())
                    && !defaultText(value(source,r,headers,"国家简码"),countryCode(value(source,r,headers,"区域名称"))).trim().equalsIgnoreCase("US")) {
                source.filteredOtherRows.put(r,QiaojieSourceRules.US_ONLY_REASON);continue;
            }
            if(target.path("providerName").asText().isBlank())issue(target,r+1,"物流商","标准表需填写物流商","error");
            var row=mapper.createObjectNode();
            for(int c=0;c<LogisticsWorkbookService.KEYS.length;c++) {
                var key=LogisticsWorkbookService.KEYS[c]; var text=source.text(r,c);
                if(Set.of(0,1,4,5,28,32,33,34,35,36).contains(c)) row.put(key,text);
                else if(Set.of(29,30,31,37).contains(c))row.put(key,flag(text));
                else numeric(row,key,source,r,c,target,true);
            }
            row.put("weightFromInclusive",flag(value(source,r,headers,"起点包含")));
            row.put("weightToInclusive",!headers.containsKey("终点包含")||flag(value(source,r,headers,"终点包含")));
            row.put("currency",defaultText(value(source,r,headers,"币种"),"CNY"));
            row.put("pricingModel",defaultText(value(source,r,headers,"计费方式"),row.path("intervalPrice").asDouble()>0?"interval":row.path("firstWeightPrice").asDouble()>0?"first-next":"per-kg"));
            applyOriginPolicy(row,effectiveProvider,sourceOrigin); row.put("notes",value(source,r,headers,"规则备注"));
            row.put("sourceProductCode",defaultText(value(source,r,headers,"原产品代码"),value(source,r,headers,"产品代码")));
            row.put("sourceCode",row.path("sourceProductCode").asText()).put("sourceFeeLabel","挂号费");
            if(row.path("etaMinDays").asInt()>0&&row.path("etaMaxDays").asInt()>=row.path("etaMinDays").asInt())row.put("etaSource","source-row");
            if(headers.containsKey("计费进位KG"))numeric(row,"billingStepKg",source,r,headers.get("计费进位KG"),target,true);
            var stepBands=value(source,r,headers,"分段进位KG");
            if(!stepBands.isBlank()) {
                try {row.set("billingStepBands",LogisticsStepPricing.importBands(stepBands));}
                catch(IllegalArgumentException error){issue(target,r+1,"分段进位KG",error.getMessage(),"error");}
            }
            pending(row,value(source,r,headers,"待适配原因"));
            if(headers.containsKey("干线费每KG"))numeric(row,"linehaulPerKg",source,r,headers.get("干线费每KG"),target,true);
            if(source.scope.unrestricted())target.put("logisticsAttribute",defaultText(value(source,r,headers,"货物属性"),"普货"));
            add(target,row,source,r,file);
        }
    }

    private boolean parseQiaojiePiece(Source source,String file,Map<String,ObjectNode> channels) {
        var product=qiaojieProduct(source);Columns columns=null;boolean recognized=false;
        var prior=new HashMap<String,BigDecimal>();var minima=new HashMap<String,BigDecimal>();
        boolean reference=false;
        for(int r=0;r<=source.lastContentRow;r++) {
            if(referenceSection(source,r)){columns=null;reference=true;source.referenceRows.add(r);continue;}
            var candidate=new Columns();candidate.headerRow=r;candidate.feeHeaderRow=r;
            for(int col=0;col<Math.min(source.width(r),80);col++) {
                var text=clean(source.text(r,col));
                if(aliases.matches(QiaojieSourceRules.PROVIDER,"country",text))candidate.country=col;
                else if(aliases.matches(QiaojieSourceRules.PROVIDER,"countryCode",text))candidate.countryCode=col;
                else if(aliases.matches(QiaojieSourceRules.PROVIDER,"productCode",text))candidate.code=col;
                else if(text.equals("重量")||text.equalsIgnoreCase("重量(KG)"))candidate.weight=col;
                else if(aliases.matches(QiaojieSourceRules.PROVIDER,"minimumWeight",text))candidate.minimum=col;
                else if(aliases.matches(QiaojieSourceRules.PROVIDER,"eta",text))candidate.eta=col;
                else if(aliases.matches(QiaojieSourceRules.PROVIDER,"registrationFee",text))candidate.fee=col;
                else if(text.matches("(?i)运费[(](?:RMB|CNY)/(?:件|票)[)]")||(text+clean(source.text(r+1,col))).matches("(?i)运费(?:[(](?:RMB|CNY)/(?:件|票)[)])+")) {
                    if(candidate.rate>=0)source.ambiguous=true;
                    candidate.rate=col;
                }
                else if(aliases.matches(QiaojieSourceRules.PROVIDER,"notes",text))candidate.notes.add(col);
            }
            if(candidate.country>=0&&candidate.weight>=0&&candidate.rate>=0&&candidate.minimum>=0&&candidate.fee>=0) {
                columns=candidate;recognized=true;reference=false;continue;
            }
            if(columns==null){if(reference)source.referenceRows.add(r);continue;}
            var point=source.text(r,columns.weight);var amount=source.text(r,columns.rate);
            var code=columns.countryCode>=0?source.text(r,columns.countryCode):countryCode(source.text(r,columns.country));
            // Unit lines and footer prose are not price rows; numeric/invalid cells inside a country block are.
            if(!code.matches("[A-Z]{2}")&&!point.matches("[0-9]+(?:\\.[0-9]+)?"))continue;
            if(point.isBlank()&&amount.isBlank())continue;
            var productCode=columns.code>=0?source.text(r,columns.code):product.code();
            var target=selected(source,QiaojieSourceRules.PROVIDER,product.name(),productCode,r,channels);if(target==null)continue;
            var row=mapper.createObjectNode().put("pricingModel",LogisticsPiecePricing.MODEL).put("currency","CNY")
                    .put("areaName",countryName(source.text(r,columns.country))).put("countryCode",code).put("zoneName","")
                    .put("sourceProductCode",productCode).put("sourceCode",productCode).put("sourceWeightRange",point)
                    .put("weightFromInclusive",false).put("weightToInclusive",true).put("pricePerKg",0)
                    .put("sourceFeeLabel",source.text(columns.headerRow,columns.fee)).put("sourcePriceUnit","RMB/件")
                    .put("normalizationNote","用户确认：按0.5kg向上进位，匹配档位整票价，不再乘重量");
            try {
                var to=new BigDecimal(point);var from=to.subtract(LogisticsPiecePricing.STEP);
                if(from.signum()<0||to.remainder(LogisticsPiecePricing.STEP).signum()!=0)throw new IllegalArgumentException();
                if(from.compareTo(prior.getOrDefault(code,BigDecimal.ZERO))!=0)issue(target,r+1,"重量段","0.5kg整票档位缺失、重复或顺序错误，禁止部分替换","error");
                prior.put(code,to);row.put("weightFromKg",from).put("weightToKg",to);
                var rawMinimum=source.text(r,columns.minimum);
                if(!rawMinimum.isBlank())minima.put(code,new BigDecimal(rawMinimum));
                var minimum=minima.get(code);
                if(minimum==null||minimum.compareTo(LogisticsPiecePricing.STEP)!=0)throw new IllegalArgumentException();
                row.put("minChargeWeightKg",minimum).put("sourceMinimumWeightKind",rawMinimum.isBlank()?"column-inherited":"column")
                        .put("sourceMinimumWeightCell",source.address(r,columns.minimum)).put("sourceMinimumWeightText","最低计费重(KG)="+minimum);
            }catch(IllegalArgumentException invalid){issue(target,r+1,"重量段/最低计费重","整票渠道须为0.5kg起重及连续0.5kg档位","error");continue;}
            numeric(row,"intervalPrice",source,r,columns.rate,target,false);numeric(row,"registrationFee",source,r,columns.fee,target,false);
            readRowEta(row,target,source,r,columns);
            var notes=new LinkedHashSet<String>();for(int col:columns.notes)if(!source.text(r,col).isBlank())notes.add(source.text(r,col));
            row.put("notes",String.join("\n",notes));add(target,row,source,r,file);
        }
        return recognized;
    }

    private boolean parseTongyouEpacket(Source source,String file,Map<String,ObjectNode> channels) {
        var target=selected(source,"通邮","TY-E邮宝","",0,channels);if(target==null)return true;
        int country=-1,rate=-1,fee=-1,header=-1;BigDecimal limit=null,side=null,sum=null;
        var prefixes=new LinkedHashSet<String>();var notes=new LinkedHashSet<String>();
        for(int r=0;r<=source.lastContentRow;r++)for(int c=0;c<source.width(r);c++) {
            var text=source.text(r,c);if(text.isBlank())continue;
            var compact=text.replaceAll("\\s","");
            if(compact.equals("路向")||compact.equals("国家"))country=c;
            if(compact.matches("运费[（(]元/[kK][gG][)）]")){rate=c;header=r;}
            if(compact.matches("处理费[（(]元/票[)）]"))fee=c;
            var weight=Pattern.compile("单票限重([0-9]+(?:\\.[0-9]+)?)(?:公斤|KG|kg)").matcher(compact);
            if(weight.find()) {var value=new BigDecimal(weight.group(1));if(limit!=null&&limit.compareTo(value)!=0)issue(target,r+1,"限重","单票限重说明冲突","error");limit=value;}
            var sideMatch=Pattern.compile("单边长度[≤≦]([0-9]+(?:\\.[0-9]+)?)cm").matcher(compact);
            if(sideMatch.find())side=new BigDecimal(sideMatch.group(1));
            var sumMatch=Pattern.compile("长\\+宽\\+高[≤≦]([0-9]+(?:\\.[0-9]+)?)cm").matcher(compact);
            if(sumMatch.find())sum=new BigDecimal(sumMatch.group(1));
            var postal=Pattern.compile("仅支持([0-9/／、,，]+)开头的邮编").matcher(compact);
            if(postal.find())for(var prefix:postal.group(1).split("[/／、,，]")) {
                if(!prefix.matches("[0-9]{2}"))issue(target,r+1,"邮编","邮编前缀必须为两位数字","error");else prefixes.add(prefix);
            }
            if(compact.matches("^[0-9]+[、，,.．].*")){notes.add(text);source.referenceRows.add(r);}
        }
        target.put("sourceNotes",String.join("\n",notes));
        if(country<0||rate<0||fee<0||limit==null||limit.signum()<=0||prefixes.size()<2) {
            issue(target,0,"TY-E邮宝规则","缺少路向、公斤价、每票处理费、单票限重或明确邮编范围，禁止猜测","error");return true;
        }
        int count=0;
        for(int r=header+1;r<=source.lastContentRow;r++) {
            var destination=source.text(r,country);
            if(source.referenceRows.contains(r)||destination.isBlank())continue;
            if(source.text(r,rate).isBlank()&&source.text(r,fee).isBlank())continue;
            if(!destination.matches("西班牙(?:[（(]偏远邮编[)）])?")){issue(target,r+1,"路向","TY-E邮宝当前仅适配西班牙偏远邮编，发现其他价格行","error");continue;}
            count++;
            var base=mapper.createObjectNode().put("areaName","西班牙").put("countryCode","ES").put("currency","CNY").put("pricingModel","per-kg")
                    .put("weightFromKg",0).put("weightToKg",limit).put("weightFromInclusive",false).put("weightToInclusive",true)
                    .put("sourceWeightRange","单票限重"+limit+"公斤").put("notes",String.join("\n",notes))
                    .put("allowedMarks","普货、带电、化妆品").put("sourceFeeLabel","处理费（元/票）").put("sourcePriceUnit","元/kg");
            numeric(base,"pricePerKg",source,r,rate,target,false);numeric(base,"registrationFee",source,r,fee,target,false);
            if(side!=null)base.put("maxSideCm",side);
            if(sum!=null)base.put("maxLengthWidthHeightSumCm",sum);
            for(var prefix:prefixes) {var row=base.deepCopy();row.put("zoneName","邮编"+prefix+"开头").put("zonePostalPrefix",prefix);add(target,row,source,r,file);}
        }
        if(count!=1)issue(target,0,"价格行","TY-E邮宝应有一条西班牙价格行；缺失或重复需复核","error");
        return true;
    }

    private static final String ZA_DDP="南非专线(DDP)";
    private static final String ZA_SPECIAL="极通环球-南非专线(DDP)-特货", ZA_SENSITIVE="极通环球-南非专线(DDP)-敏感";
    private static final Set<String> ZA_CHANNELS=Set.of(ZA_SPECIAL,ZA_SENSITIVE);
    private static final Pattern ZA_RANGE=Pattern.compile("([0-9]+(?:\\.[0-9]+)?)<W(?:≤|<=)([0-9]+(?:\\.[0-9]+)?)");
    private static AppException zaInvalid(int row,String reason) {
        return AppException.unprocessable("极通环球南非专线(DDP) 第"+(row+1)+"行："+reason+"，请核对原表");
    }
    // The same product codes occur on unrelated sheets. Bind by qualified directory name only.
    private void parseJitongZa(Source source,String file,Map<String,ObjectNode> channels) {
        int header=-1,first=-1,title=-1;
        var fields=new HashMap<String,Integer>();
        for(int r=0;r<=source.lastContentRow;r++) {
            for(var cell:source.sheet.getRow(r)==null?List.<Cell>of():source.sheet.getRow(r)) {
                String value=clean(source.parsingText(cell));
                if(value.equalsIgnoreCase(ZA_DDP)) {
                    if(title>=0)throw zaInvalid(r,"重复标题");
                    title=r;
                }
                if(value.equals("渠道代码")) {
                    if(header>=0)throw zaInvalid(r,"重复表头");
                    header=r;first=cell.getColumnIndex();
                }
            }
            if(first>=0) {
                var label=clean(source.text(r,first+1));
                if(Set.of("参考时效","记泡方式","重量要求","尺寸要求").contains(label)
                        &&fields.put(label,r)!=null)throw zaInvalid(r,"重复的"+label);
            }
        }
        if(title<0||header<=title||fields.size()!=4||Collections.min(fields.values())<=header)throw zaInvalid(Math.max(header,0),"表头、DDP标题或服务说明不完整");
        var labels=List.of("渠道代码","重量区间","运费(CNY/KG)","挂号费(CNY/ITEM)");
        for(int i=0;i<labels.size();i++)if(!clean(source.text(header,first+i)).equalsIgnoreCase(labels.get(i)))
            throw zaInvalid(header,"应为"+labels.get(i));
        int weight=fields.get("重量要求"),volume=fields.get("记泡方式"),etaRow=fields.get("参考时效"),detail=first+2;
        if(!clean(source.text(weight,detail)).matches("(?i)最小计费重量0\\.1kg[，,]最大重量不超过15kg[；;。]?"))
            throw zaInvalid(weight,"100g起重或15kg上限有变");
        if(!clean(source.text(volume,detail)).matches("体积重和实重取大值[，,]记泡系数6000[；;。]?"))
            throw zaInvalid(volume,"计泡规则有变");
        var eta=parseEtaCell(source.text(etaRow,detail),source.address(etaRow,detail),"参考时效");
        if(eta==null)throw zaInvalid(etaRow,"参考时效不明确");
        source.referenceRows.add(etaRow);
        var last=new HashMap<String,BigDecimal>();
        var blocks=new HashMap<String,String>();
        var notes=new ArrayList<String>();
        for(int r=header+1;r<=source.lastContentRow;r++) {
            String label=clean(source.text(r,first)),band=clean(source.text(r,first+1));
            if(source.rowEmpty(r))continue;
            if(label.startsWith("备注")||label.equals("服务说明")||r>=Collections.min(fields.values())) {
                if(ZA_RANGE.matcher(band).matches()||label.startsWith("极通环球-南非专线"))throw zaInvalid(r,"服务说明区域混入价格");
                notes.add(String.join(" ",source.rowTexts(r)));continue;
            }
            if(label.equalsIgnoreCase("极通环球-南非专线-普货JT-HQ-MDPH")) {
                source.filteredOtherRows.put(r,"南非DDP普货不在本次范围");continue;
            }
            boolean special=label.equalsIgnoreCase("极通环球-南非专线-特货JT-HQ-MDTH");
            if(!special&&!label.equalsIgnoreCase("极通环球-南非专线-敏感JT-HQ-MDZM"))
                throw zaInvalid(r,"渠道名称与产品代码不匹配");
            String name=special?ZA_SPECIAL:ZA_SENSITIVE,code=special?"JT-HQ-MDTH":"JT-HQ-MDZM";
            String block=source.address(r,first);
            if(!blocks.computeIfAbsent(name,k->block).equals(block))throw zaInvalid(r,"产品区块重复或合并范围异常");
            var target=selected(source,"极通环球",name,"",r,channels,false);
            if(target==null){source.filteredOtherRows.put(r,"未选择该南非DDP渠道");continue;}
            String attribute=special?"化妆品":"保健品";
            if(!target.path("channelName").asText().equals(name)||(!source.scope.unrestricted()&&!target.path("logisticsAttribute").asText().equals(attribute)))
                throw zaInvalid(r,"公司渠道或货物属性不一致");
            target.put("logisticsAttribute",attribute);
            var match=ZA_RANGE.matcher(band);
            if(!match.matches())throw zaInvalid(r,"应为左开右闭重量段");
            var from=new BigDecimal(match.group(1));var to=new BigDecimal(match.group(2));
            if(from.compareTo(last.getOrDefault(name,BigDecimal.ZERO))!=0||to.compareTo(from)<=0
                    ||to.compareTo(new BigDecimal("0.1"))<0)throw zaInvalid(r,"重量段不连续或重叠");
            last.put(name,to);
            for(int c=first;c<=first+3;c++) {
                var cell=source.cell(r,c);
                if(cell==null||source.formulaCells.contains(cell)||cell.getCellType()==CellType.FORMULA
                        ||(c>first&&(cell.getRowIndex()!=r||cell.getColumnIndex()!=c))
                        ||(c>=detail&&!source.rateEvidence(r,c).matches("[0-9]+(?:\\.[0-9]+)?")))
                    throw zaInvalid(r,"缺价、公式、合并或非数值单元格 "+source.address(r,c));
            }
            var row=mapper.createObjectNode().put("areaName","南非").put("countryCode","ZA").put("sourceCountry","南非")
                    .put("currency","CNY").put("pricingModel","per-kg").put("sourceProductCode",code).put("sourceProductCell",block)
                    .put("allowedMarks",special?"化妆品、带电":"保健品").put("prohibitGeneralCargo",true)
                    .put("weightFromKg",from).put("weightToKg",to).put("weightFromInclusive",false).put("weightToInclusive",true)
                    .put("sourceWeightRange",band).put("sourceWeightCell",source.address(r,first+1))
                    .put("sourcePriceCell",source.address(r,detail)).put("sourceFeeCell",source.address(r,detail+1))
                    .put("sourceFeeLabel",labels.get(3)).put("sourceTaxText","南非专线(DDP)")
                    .put("minChargeWeightKg",new BigDecimal("0.1")).put("sourceMinimumWeightKind","note")
                    .put("sourceMinimumWeightCell",source.address(weight,detail)).put("sourceMinimumWeightText",source.text(weight,detail))
                    .put("sourceVolumeDivisor",6000).put("sourceVolumeCell",source.address(volume,detail))
                    .put("volumetric",false).put("volumeDivisor",0).put("sourceDimensions",source.text(fields.get("尺寸要求"),detail));
            numeric(row,"pricePerKg",source,r,detail,target,false);
            numeric(row,"registrationFee",source,r,detail+1,target,false);
            if(row.path("pricePerKg").asDouble()<=0||row.path("registrationFee").asDouble()<=0)throw zaInvalid(r,"公斤价或挂号费非正数");
            applyEta(row,eta,"footer");
            warn(row,"南非DDP基础报价按实重，100g起计。出货核对体积重（长宽高厘米乘积/6000，取大）、尺寸、地址、收件人ID及查验费。");
            add(target,row,source,r,file);
        }
        for(var name:ZA_CHANNELS)if(source.scope.match("极通环球",name,"").accepted()
                &&last.getOrDefault(name,BigDecimal.ZERO).compareTo(BigDecimal.valueOf(15))!=0)
            throw zaInvalid(header,name+"未完整覆盖0至15kg");
        for(var target:channels.values())target.put("sourceNotes",String.join("\n",notes));
    }

    private static final String BAND_NUMBER = "([0-9]+(?:\\.[0-9]+)?)";
    private static final Pattern BATTERY_BAND = Pattern.compile("(?i)^"+BAND_NUMBER+"\\s*<\\s*W\\s*(?:≤|<=)\\s*"+BAND_NUMBER+"$");
    private static final Pattern BATTERY_MISSING_LT = Pattern.compile("(?i)^"+BAND_NUMBER+"\\s*W\\s*(?:≤|<=)\\s*"+BAND_NUMBER+"$");

    // Only infer the missing operator. Both numbers must already be present and independently corroborated.
    private String batteryBand(Source source, int r, Columns c, String raw) {
        var current = BATTERY_MISSING_LT.matcher(raw);
        if (!current.matches() || r <= 0 || r >= source.lastContentRow || c.weight < 0 || c.country < 0
                || c.code < 0 || c.rate < 0 || c.fee < 0) return raw;
        String country = source.text(r,c.country);
        if (!supportedCountryCode(countryCode(country))) return raw;
        for (int n=r-1; n<=r+1; n++) {
            if (!country.equals(source.text(n,c.country))
                    || !JitongPureBatteryRules.CODE.equals(JitongPureBatteryRules.code(source.text(n,c.code)))
                    || (c.zone>=0 && !source.text(n,c.zone).equals(source.text(r,c.zone)))
                    || (c.origin>=0 && !source.text(n,c.origin).equals(source.text(r,c.origin)))
                    || source.text(n,c.rate).isBlank() || source.text(n,c.fee).isBlank()
                    || source.cell(n,c.weight)==null || source.cell(n,c.weight).getCellType()!=CellType.STRING
                    || source.cell(n,c.weight).getRowIndex()!=n) return raw;
        }
        var left = BATTERY_BAND.matcher(source.text(r-1,c.weight));
        var right = BATTERY_BAND.matcher(source.text(r+1,c.weight));
        if (!left.matches() || !right.matches()) return raw;
        var from = new BigDecimal(current.group(1));
        var to = new BigDecimal(current.group(2));
        if (from.compareTo(to)>=0 || from.compareTo(new BigDecimal(left.group(2)))!=0
                || to.compareTo(new BigDecimal(right.group(1)))!=0
                || from.compareTo(new BigDecimal(left.group(1)))<=0 || to.compareTo(new BigDecimal(right.group(2)))>=0) return raw;
        return current.group(1)+"<W≤"+current.group(2);
    }

    private boolean jitongBatterySheet(Source source) {
        if(JitongPureBatteryRules.named(source.sheet.getSheetName()))return true;
        for(int r=0;r<=Math.min(20,source.lastContentRow);r++) {
            if(detect(source,r,"极通环球")!=null)break;
            for(var text:source.rowTexts(r))if(JitongPureBatteryRules.named(text))return true;
        }
        return false;
    }

    private YunexpressAdditionalRules.Product yunexpressAdditional(Source source) {
        var identity=source.titleIdentities.computeIfAbsent("云途",p->titleIdentity(source,p));
        if(identity.decision()!=null&&identity.decision().accepted()&&identity.decision().entry()!=null) {
            var matched=YunexpressAdditionalRules.named(identity.decision().entry().path("channelName").asText());
            if(matched!=null)return matched;
        }
        var product=YunexpressAdditionalRules.named(source.sheet.getSheetName());if(product!=null)return product;
        for(int r=0;r<=Math.min(39,source.lastContentRow);r++) {
            if(detect(source,r,"云途")!=null)break;
            for(var text:source.rowTexts(r)){product=YunexpressAdditionalRules.named(text);if(product!=null)return product;}
        }
        return null;
    }

    private boolean tongyouStandardSensitive(Source source) {
        if(CompanyChannelScope.normalize(source.sheet.getSheetName()).equals("标准挂号类-敏感"))return true;
        for(int r=0;r<=Math.min(20,source.lastContentRow);r++) {
            if(detect(source,r,"通邮")!=null)break;
            for(var text:source.rowTexts(r))if(CompanyChannelScope.normalize(text).equals("标准挂号类-敏感"))return true;
        }
        return false;
    }

    private YanwenWanbangAdditionalRules.Product yanwenWanbangAdditional(Source source,String provider) {
        var product=YanwenWanbangAdditionalRules.named(provider,source.sheet.getSheetName());if(product!=null)return product;
        for(int r=0;r<=source.lastContentRow;r++) {
            if(detect(source,r,provider)!=null)break;
            for(var text:source.rowTexts(r)){product=YanwenWanbangAdditionalRules.named(provider,text);if(product!=null)return product;}
        }
        return null;
    }

    private static final Map<String,String> JYTD_PRODUCTS=Map.of("以色列敏感","1961","以色列敏感(到门)","2001");
    private static String jytdName(String text) {
        var normalized=CompanyChannelScope.normalize(text);
        return JYTD_PRODUCTS.keySet().stream().filter(n->CompanyChannelScope.normalize(n).equals(normalized)).findFirst().orElse("");
    }
    private boolean jieyitongdaSheet(Source source) {
        if(CompanyChannelScope.normalize(source.sheet.getSheetName()).equals("以色列专线"))return true;
        for(var row:source.sheet)for(var cell:row) {
            var text=source.parsingText(cell);
            if(text.equals("以色列专线")||!jytdName(text).isBlank())return true;
        }
        return false;
    }
    /** Exact product identities, independent of sheet/column order. Never forward-fill prices. */
    private boolean parseJieyitongda(Source source,String file,Map<String,ObjectNode> channels) {
        var headers=new LinkedHashMap<String,Integer>();int header=-1;
        var labels=Map.ofEntries(Map.entry("目的国","country"),Map.entry("国家","country"),
                Map.entry("渠道名称","name"),Map.entry("产品id","code"),Map.entry("产品代码","code"),
                Map.entry("重量范围","weight"),Map.entry("重量段","weight"),Map.entry("精度单位","step"),
                Map.entry("公斤单价(元/公斤)","rate"),Map.entry("挂号费/票","fee"),
                Map.entry("渠道属性","attribute"),Map.entry("时效","eta"),Map.entry("单号规则","tracking"));
        var duplicate=new HashSet<String>();
        for(int r=0;r<=source.lastContentRow;r++) {
            var candidate=new LinkedHashMap<String,Integer>();var duplicates=new HashSet<String>();
            for(int c=0;c<source.width(r);c++) {
                String key=labels.get(CompanyChannelScope.normalize(source.text(r,c)));
                if(key!=null&&candidate.putIfAbsent(key,c)!=null)duplicates.add(key);
            }
            if(candidate.containsKey("name")&&candidate.containsKey("code")) {
                headers=candidate;duplicate=duplicates;header=r;break;
            }
        }
        var required=Set.of("country","name","code","weight","step","rate","fee");
        if(header<0||!headers.keySet().containsAll(required)||!duplicate.isEmpty()) {
            for(var product:JYTD_PRODUCTS.entrySet()) {
                var target=selected(source,"捷易通达",product.getKey(),product.getValue(),Math.max(0,header),channels);
                if(target!=null)issue(target,Math.max(0,header)+1,"表头","捷易通达必需表头缺失或重复，禁止部分价格替换","error");
            }
            return true;
        }
        var notes=new LinkedHashSet<String>();var noteCells=new LinkedHashSet<String>();
        boolean footer=false;
        for(int r=header+1;r<=source.lastContentRow;r++) {
            if(source.rowTexts(r).stream().anyMatch(t->clean(t).matches("(?:渠道|服务)说明[:：]?")))footer=true;
            if(footer) {
                source.referenceRows.add(r);
                for(var cell:source.sheet.getRow(r)==null?List.<Cell>of():source.sheet.getRow(r)) {
                    var text=source.parsingText(cell);if(!text.isBlank()){notes.add(text);noteCells.add(cell.getAddress().formatAsString());}
                }
                continue;
            }
            var name=jytdName(source.text(r,headers.get("name")));
            var code=source.text(r,headers.get("code"));
            var byCode=JYTD_PRODUCTS.entrySet().stream().filter(e->e.getValue().equals(code)).map(Map.Entry::getKey).findFirst().orElse("");
            if(name.isBlank()&&byCode.isBlank()) {source.filteredOtherRows.put(r,"非指定的1961/2001渠道，不解析价格");continue;}
            var canonical=name.isBlank()?byCode:name;
            var target=selected(source,"捷易通达",canonical,"",r,channels);
            if(target==null)continue;
            if(source.scope.unrestricted())target.put("logisticsAttribute","带电、化妆品、保健品");
            for(var field:required) {
                var cell=source.cell(r,headers.get(field));
                if(cell!=null&&cell.getCellType()==CellType.FORMULA)
                    issue(target,r+1,field,"关键字段含公式，不能仅依赖缓存价格，请提供确认后的数值","error");
            }
            if(!canonical.equals(name)||!byCode.isBlank()&&!canonical.equals(byCode)||source.scope.match("捷易通达",canonical,code).status().equals("ambiguous")) {
                issue(target,r+1,"产品代码","完整渠道名称缺失或名称与产品ID指向不同渠道","error");
                source.parsedRows.add(r);continue;
            }
            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel","per-kg")
                    .put("sourceProductCode",code).put("sourceCode",code).put("sourceChannelName",source.text(r,headers.get("name")));
            var country=source.text(r,headers.get("country"));
            boolean israel=Set.of("il以色列","以色列","il").contains(CompanyChannelScope.normalize(country));
            row.put("sourceCountry",country).put("countryCode",israel?"IL":"").put("areaName",israel?"以色列":country);
            if(!israel)issue(target,r+1,"国家","以色列渠道目的国缺失或不是IL","error");
            var weight=source.text(r,headers.get("weight"));
            row.put("sourceWeightRange",weight).put("sourceWeightCell",source.address(r,headers.get("weight")));
            try {
                var range=parseRange(weight);
                row.put("weightFromKg",range.from).put("weightToKg",range.to).put("weightFromInclusive",range.includeFrom).put("weightToInclusive",range.includeTo);
            } catch(IllegalArgumentException invalid) {
                issue(target,r+1,"重量段","无效或缺失重量范围，禁止部分价格替换","error");source.parsedRows.add(r);continue;
            }
            numeric(row,"pricePerKg",source,r,headers.get("rate"),target,false);
            numeric(row,"registrationFee",source,r,headers.get("fee"),target,false);
            row.put("sourcePriceCell",source.address(r,headers.get("rate"))).put("sourceFeeCell",source.address(r,headers.get("fee")))
                    .put("sourceFeeLabel",source.text(header,headers.get("fee")));
            var precision=source.text(r,headers.get("step"));
            var step=Pattern.compile("(?i)^([0-9]+(?:\\.[0-9]+)?)\\s*(kg|g|公斤|千克|克)$").matcher(precision);
            if(!step.matches())issue(target,r+1,"计费进位","精度单位缺失或无效，禁止默认不进位","error");
            else {
                var unit=LogisticsMinimumWeight.kilograms(step.group(1),step.group(2));
                if(unit.signum()<=0)issue(target,r+1,"计费进位","精度单位必须大于零","error");
                row.put("sourceBillingStepKg",unit);
            }
            row.put("sourceBillingStepText",precision).put("sourceBillingStepCell",source.address(r,headers.get("step")));
            var etaColumns=new Columns();etaColumns.eta=headers.getOrDefault("eta",-1);etaColumns.headerRow=header;readRowEta(row,target,source,r,etaColumns);
            var rowNotes=new LinkedHashSet<String>();
            for(var field:List.of("attribute","tracking"))if(headers.containsKey(field))rowNotes.add(source.text(r,headers.get(field)));
            row.put("notes",String.join("\n",rowNotes));add(target,row,source,r,file);
        }
        var sourceNotes=String.join("\n",notes);
        for(var target:channels.values()) {
            target.put("sourceNotes",sourceNotes);
            var rows=new ArrayList<ObjectNode>();for(var value:target.path("rows"))rows.add((ObjectNode)value);
            rows.sort(Comparator.comparingDouble(r->r.path("weightFromKg").asDouble()));
            var minimum=LogisticsMinimumWeight.fromNotes(sourceNotes,"IL");
            if(minimum.kg()==null||minimum.conflict())issue(target,0,"最低计费重量","原表缺少明确起重或起重说明冲突","error");
            var bands=mapper.createArrayNode();BigDecimal previousStep=null,previousEnd=null;
            for(var row:rows) {
                if(minimum.kg()!=null&&!minimum.conflict()) {
                    row.put("minChargeWeightKg",minimum.kg()).put("sourceMinimumWeightKind","note")
                            .put("sourceMinimumWeightText",minimum.evidence()).put("sourceMinimumWeightCell",String.join(",",noteCells));
                    if(previousEnd==null&&row.path("weightFromKg").decimalValue().compareTo(minimum.kg())!=0)
                        issue(target,row.path("sourceRow").asInt(),"重量段","首档与原表起重不一致，可能缺失价格行","error");
                }
                if(previousEnd!=null&&row.path("weightFromKg").decimalValue().compareTo(previousEnd)!=0)
                    issue(target,row.path("sourceRow").asInt(),"重量段","价格档位重叠或缺失，禁止部分价格替换","error");
                if(row.path("sourceBillingStepKg").isNumber()) {
                    var unit=row.path("sourceBillingStepKg").decimalValue();
                    if(previousStep==null||unit.compareTo(previousStep)!=0)bands.addObject()
                            .put("aboveKg",previousStep==null?BigDecimal.ZERO:row.path("weightFromKg").decimalValue()).put("stepKg",unit);
                    previousStep=unit;
                }
                previousEnd=row.path("weightToKg").decimalValue();
                row.put("weightFromInclusive",rows.getFirst()==row).put("billingStepKg",0);
                row.put("notes",row.path("notes").asText()+"\n[表级规则]\n"+sourceNotes);
                warn(row,"基础运费按公斤价加每票费；软包装免泡、盒装计泡、尺寸限制、超尺寸费用及收寄要求请核对原表");
            }
            // All tiers share one rounding schedule: row-specific steps can create two matches near 2kg.
            for(var row:rows)row.set("billingStepBands",bands.deepCopy());
            var limit=Pattern.compile((target.path("channelName").asText().contains("到门")?"到门":"自提")+"渠道限重\\s*([0-9.]+)\\s*kg",Pattern.CASE_INSENSITIVE).matcher(sourceNotes);
            if(!limit.find()||previousEnd==null||previousEnd.compareTo(new BigDecimal(limit.group(1)))!=0)
                issue(target,0,"最大重量","末档与原表渠道限重不一致或限重说明缺失，禁止遗漏末档价格","error");
        }
        return true;
    }

    private boolean parseTable(Source source,String provider,String file,Map<String,ObjectNode> channels) {
        Columns columns=null; boolean recognized=false; String section=source.sheet.getSheetName().trim();
        boolean jitongBattery=provider.equals("极通环球")&&jitongBatterySheet(source);
        Columns kilogramColumns=null;String firstNextCountry="";
        if(jitongBattery)section=JitongPureBatteryRules.NAME;
        boolean tongyouSensitive=provider.equals("通邮")&&tongyouStandardSensitive(source);
        if(tongyouSensitive)section="标准挂号类-敏感";
        var yunexpress=provider.equals("云途")?yunexpressAdditional(source):null;
        if(yunexpress!=null)section=yunexpress.name();
        if(yunexpress!=null&&yunexpress.code().equals(YunexpressJapanFirstNext.CODE))parseYunexpressJapanFirstNext(source,file,channels);
        var yanwenWanbang=yanwenWanbangAdditional(source,provider);
        if(yanwenWanbang!=null)section=yanwenWanbang.name();
        var qiaojie=provider.equals(QiaojieSourceRules.PROVIDER)?qiaojieProduct(source):null;
        if(qiaojie!=null)section=qiaojie.name();
        boolean zhengzhou=provider.equals("燕文")&&zhengzhouEpacket(source);
        if(zhengzhou)section="中邮郑州线下E邮宝";
        var yanwenEta=provider.equals("燕文")?yanwenEtaExtractor(source):null;
        int auxiliary=-1;boolean example=false,reference=false,sourceNotes=false;
        var allNotes=new LinkedHashSet<String>();
        for(int r=0;r<=source.lastContentRow;r++) {
            if(source.parsedRows.contains(r))continue;
            var rowText=String.join("|",source.rowTexts(r).stream().filter(value->!value.isBlank()).toList());
            if(rowText.isBlank()&&source.width(r)>0)rowText=String.join("|",source.resolvedTexts(r));
            if(rowText.isBlank())continue;
            if(provider.equals("顺丰")&&source.sheet.getSheetName().equals(SfPhilippinesTariff.CHANNEL)){
                if(rowText.contains("首重")&&rowText.contains("续重")) {
                    var phHeader=sfPhSection(source,r);
                    if(phHeader!=null) {
                        columns=phHeader;recognized=true;auxiliary=-1;example=false;sourceNotes=false;continue;
                    }
                }
                if(sfPhilippinesRow(source,r,columns)){
                    parseSfPhilippines(source,r,columns,channels,file);
                    continue;
                }
            }
            if(referenceSection(source,r)) {
                columns=null;sourceNotes=true;source.referenceRows.add(r);continue;
            }
            if(rowText.contains("邮编分区")||rowText.contains("对应邮编"))reference=true;
            if(reference){if(detect(source,r,provider)!=null)reference=false;else{source.referenceRows.add(r);continue;}}
            if(rowText.contains("试算重量")&&rowText.contains("试算运费")){example=true;columns=null;continue;}
            if(source.auxiliaryHeading(r)&&detect(source,r,provider)==null) {
                if(!rowText.matches("(?s).*(运费/kg|运费/KG|结算运费|首重).*")){auxiliary=r;example=false;columns=null;continue;}
            }
            if(provider.equals("极通环球")) {
                int end=parseHorizontalZones(source,r,provider,file,channels);
                if(end>=r){r=end;columns=null;recognized=true;continue;}
            }
            var header=detect(source,r,provider);
            if(header!=null && (header.country>=0||provider.equals("容鼎")||header.firstPrice>=0||header.nextPrice>=0||!inferredCountry(source.sheet.getSheetName()).isBlank())){
                if(jitongBattery) {
                    if(header.rate>=0&&header.country>=0&&header.firstPrice<0&&header.nextPrice<0)kilogramColumns=header;
                    else if(kilogramColumns!=null&&(header.firstPrice>=0||header.nextPrice>=0))firstNextCountry=countryCode(source.text(r,kilogramColumns.country));
                }
                columns=header;recognized=true;auxiliary=-1;example=false;sourceNotes=false;continue;
            }
            if(columns==null)for(var text:source.rowTexts(r))if(text.length()>20)allNotes.add(text);
            if(example){if(source.rowEmpty(r))example=false;else source.exampleRows.add(r);continue;}
            if(auxiliary>=0){source.auxiliaryRows.put(r,auxiliary);continue;}
            if(provider.equals("顺丰") && source.text(r,1).matches(".*[①②③④].*专线.*"))section=source.text(r,1).replaceAll("^[①②③④\\s]+","").trim();
            if(columns==null) {if(sourceNotes)source.referenceRows.add(r);continue;}
            if(jitongBattery&&kilogramColumns!=null&&!firstNextCountry.isBlank()) {
                var destination=countryCode(source.text(r,kilogramColumns.country));
                if(supportedCountryCode(destination)&&!destination.equals(firstNextCountry)) {columns=kilogramColumns;firstNextCountry="";}
            }
            if(source.resolvedTexts(r).stream().anyMatch(t->t.matches("(?s).*(暂时关停|暂停服务|暂停收寄|停止收寄).*"))){source.filteredOtherRows.put(r,"暂停服务");continue;}
            if(!columns.fixedWeight.isBlank()&&aliases.matches(provider,"country",source.text(r,columns.country)))continue;
            if((columns.firstPrice>=0||columns.nextPrice>=0)&&(columns.rate<0
                    ||hasFirstNextValue(source.text(r,columns.firstPrice))||hasFirstNextValue(source.text(r,columns.nextPrice)))) {
                if(parseYanwenJapanFirstNext(source,r,provider,file,section,columns,channels))continue;
                if(yunexpress!=null)for(var text:source.rowTexts(r))if(text.length()>20)allNotes.add(text);
                if(!source.rowEmpty(r))source.filteredFirstNextRows.add(r);
                continue;
            }
            // Apply destination scope before touching price/weight cells, including malformed excluded rows.
            if(qiaojie!=null&&QiaojieSourceRules.usOnly(qiaojie.name(),qiaojie.code(),"")) {
                var destination=defaultText(columns.countryCode>=0?source.text(r,columns.countryCode):"",countryCode(columns.country>=0?source.text(r,columns.country):""));
                if(!destination.trim().equalsIgnoreCase("US")) {
                    selected(source,provider,qiaojie.name(),qiaojie.code(),r,channels);
                    source.filteredOtherRows.put(r,QiaojieSourceRules.US_ONLY_REASON);continue;
                }
            }
            int weightColumn=sfSensitiveWeightColumn(source,r,provider,columns);
            var weight=!columns.fixedWeight.isBlank()?columns.fixedWeight:columns.from>=0?
                    source.numberText(r,columns.from)+(columns.boundsInGrams?"G":"")+"-"+source.numberText(r,columns.to)+(columns.boundsInGrams?"G":""):
                    columns.to>=0?"0-"+source.numberText(r,columns.to)+(columns.boundsInGrams?"G":""):source.text(r,weightColumn);
            String verifiedWeight = jitongBattery ? batteryBand(source,r,columns,weight) : weight;
            if(!looksRange(verifiedWeight)) {
                // A copied/mistitled workbook heading must not hide a missing clothing price band.
                var rowProduct=YanwenWanbangAdditionalRules.named(provider,columns.channel>=0?source.text(r,columns.channel):"");
                if(rowProduct!=null&&rowProduct.code().equals("EUSLPHFZ-P")&&columns.rate>=0
                        &&!source.text(r,columns.rate).isBlank()&&columns.country>=0
                        &&supportedCountryCode(countryCode(source.text(r,columns.country)))) {
                    var target=selected(source,provider,rowProduct.name(),columns.code>=0?source.text(r,columns.code):"",r,channels);
                    if(target!=null)issue(target,r+1,"重量段","价格行缺少有效重量范围，禁止部分替换","error");
                }
                if(weightColumn!=columns.weight) {
                    var target=selected(source,provider,section,"",r,channels,section.equals(source.sheet.getSheetName().trim()));
                    if(target!=null)issue(target,r+1,"重量段","最新价格组缺少有效重量范围，禁止回退旧重量段："+source.address(r,weightColumn),"error");
                }
                if(provider.equals("容鼎")&&rongdingPriceRowEvidence(source,r,columns)) {
                    var target=selected(source,provider,source.text(r,columns.channel),source.text(r,columns.code),r,channels);
                    if(target!=null)issue(target,r+1,"重量段","容鼎价格行缺少有效重量范围，禁止部分价格替换","error");
                }
                if((tongyouSensitive||jitongBattery||yunexpress!=null||yanwenWanbang!=null)&&columns.rate>=0&&!source.text(r,columns.rate).isBlank()&&columns.country>=0
                        &&supportedCountryCode(countryCode(source.text(r,columns.country)))) {
                    var target=selected(source,provider,section,"",r,channels,section.equals(source.sheet.getSheetName().trim()));
                    if(target!=null)issue(target,r+1,"重量段","价格行缺少有效重量范围，禁止部分替换","error");
                }
                if(qiaojie!=null&&columns.rate>=0&&!source.text(r,columns.rate).isBlank()
                        &&columns.countryCode>=0&&source.text(r,columns.countryCode).matches("[A-Z]{2}")) {
                    var target=selected(source,provider,qiaojie.name(),qiaojie.code(),r,channels);
                    if(target!=null)issue(target,r+1,"重量段","巧捷价格行缺少有效重量范围，禁止部分价格替换","error");
                }
                for(var text:source.rowTexts(r)) if(text.length()>20)allNotes.add(text);
                continue;
            }
            var countryRaw=columns.country>=0?source.text(r,columns.country):provider.equals("容鼎")?"美国":inferredCountry(source.sheet.getSheetName());
            if(provider.equals("闪电猴")&&!countryCode(countryRaw).equals("US")){source.filteredOtherRows.put(r,"闪电猴仅限美国");continue;}
            var name=columns.channel>=0?source.text(r,columns.channel):section;
            if(provider.equals(JisuSourceRules.PROVIDER)) {
                if(!JisuSourceRules.allowedSource(countryCode(countryRaw),columns.code>=0?source.text(r,columns.code):"",sourceAttribute(source,r))) {
                    source.filteredOtherRows.put(r,"急速国际仅限美国邮编敏感货，普货及其他国家不导入");continue;
                }
                name=JisuSourceRules.CHANNEL;
            }
            if(provider.equals("云速递") && section.contains("美国商派"))name=section+"-"+countryRaw;
            if(name.isBlank())name=section;
            var sourceOrigin=columns.origin>=0?source.text(r,columns.origin):"";
            if(excludeSouthChinaPrice(provider,sourceOrigin)){source.parsedRows.add(r);continue;}
            var productCode=columns.code>=0?source.text(r,columns.code):qiaojie!=null?qiaojie.code():"";
            if(jitongBattery)productCode=JitongPureBatteryRules.code(productCode);
            if(yunexpress!=null){var codes=titleProductCodes(source,"云途");productCode=codes.size()==1?codes.iterator().next():"";}
            if(yanwenWanbang!=null&&provider.equals("燕文"))productCode=zhengzhouProductCode(source);
            var originalProductName=name;
            boolean confirmedSensitiveName=confirmedWanbangSensitiveName(source,provider,name,productCode,countryCode(countryRaw));
            if(confirmedSensitiveName)name="欧洲优选专线敏感";
            boolean sheetFallback=(columns.channel<0||source.text(r,columns.channel).isBlank())&&section.equals(source.sheet.getSheetName().trim());
            var target=selected(source,provider,name,productCode,r,channels,sheetFallback);
            if(target==null)continue;
            if(provider.equals("通邮")&&noQuoteMarker(source,r,columns.rate)
                    &&source.rowTexts(r).stream().anyMatch(t->clean(t).equals("暂停"))) {
                skipUnavailableQuote(source,target,r,"原表明确暂停且未提供公斤价，已跳过，不参与报价",columns.rate);
                source.filteredOtherRows.put(r,"暂停且无报价");
                continue;
            }
            var additional=YanwenWanbangAdditionalRules.named(provider,target.path("channelName").asText());

            if(additional!=null&&provider.equals("燕文")&&Set.of("440","557").contains(additional.code())&&columns.fee<0)
                issue(target,r+1,"处理费","燕文快递缺少处理费列，禁止按零费用导入","error");
            if(YanwenWanbangAdditionalRules.requiresWanbangPriceColumns(additional)) {
                if(columns.weight>=0&&weightColumnRank(source.text(columns.headerRow,columns.weight))==1)
                    issue(target,r+1,"重量段","万邦专线缺少计价重量段，不能以重量限制代替","error");
                if(columns.fee<0)issue(target,r+1,"操作费","万邦专线缺少操作费列，禁止按零费用导入","error");
            }

            var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel","per-kg");
            if(confirmedSensitiveName) {
                row.put("sourceProductName",originalProductName).put("sourceProductNameCell",source.address(r,columns.channel))
                        .put("sourceIdentityCorrectionRule","wanbang-sensitive-gr-bg-cy-20261121")
                        .put("sourceIdentityConfirmation","用户于2026-11-21确认：希腊、保加利亚、塞浦路斯均为敏感专线；后续同类误填按敏感专线识别")
                        .put("normalizationNote","原表产品名称误写为欧洲优选服装专线，按已确认的敏感工作表、ECSL-P代码及国家归属识别为欧洲优选专线敏感");
                warn(row,"原表产品名称误写为服装专线，已按用户确认识别为敏感专线");
            }
            for(var label:columns.blockingFeeHeaders)pending(row,"未知价格附加费“"+label+"”未映射到公斤价或每票费");
            var rawCode=columns.countryCode>=0?source.text(r,columns.countryCode):countryCode(countryRaw);
            String sourceContinent=columns.continent>=0?source.text(r,columns.continent):"";
            String normalizedCode=rawCode.replaceFirst("^([A-Z]{2})-[1-9][0-9]*$","$1");
            if(!supportedCountryCode(normalizedCode))normalizedCode=countryCode(countryRaw);
            row.put("areaName",countryName(countryRaw)); row.put("countryCode",normalizedCode).put("sourceCountryCode",rawCode);
            row.put("sourceCountry",countryRaw).put("sourceCode",columns.code>=0?source.text(r,columns.code):"");
            row.put("sourceProductCode",row.path("sourceCode").asText());
            if(jitongBattery)row.put("sourceProductCode",productCode);
            if(yunexpress!=null)row.put("sourceProductCode",productCode);
            if(additional!=null)row.put("sourceProductCode",productCode);
            if(qiaojie!=null)row.put("sourceProductCode",productCode);
            if(zhengzhou&&row.path("sourceProductCode").asText().isBlank())row.put("sourceProductCode",zhengzhouProductCode(source));
            applyOriginPolicy(row,provider,sourceOrigin);
            String zoneName=columns.zone>=0?defaultText(source.text(r,columns.zone),zone(countryRaw)):zone(countryRaw);
            if(rawCode.matches("[A-Z]{2}-[1-9][0-9]*"))zoneName=rawCode.substring(3)+"区";
            var embeddedZone=Pattern.compile("^([1-9一二三四五六七八九]区)[（(](.*)[)）]$").matcher(clean(weight));
            String parseWeight=verifiedWeight;
            if (!verifiedWeight.equals(weight)) {
                String note="原表重量段 "+weight+" 缺少小于号，按同一线路前后档核对为 "+verifiedWeight;
                row.put("normalizationNote",note).put("sourceWeightCorrectionRule","jitong-battery-missing-lt")
                        .put("sourceWeightCell",source.address(r,weightColumn));
                warn(row,note);
            }
            if(embeddedZone.matches()){zoneName=embeddedZone.group(1);parseWeight=embeddedZone.group(2);}
            if(provider.equals("万邦")||provider.equals("云速递")) {
                for(int c=0;c<source.width(r);c++) {
                    var label=source.text(r,c);var found=Pattern.compile("([1-9一二三四五六七八九]区(?:[.、,，][1-9一二三四五六七八九]区)*)").matcher(label);
                    if(found.find() && (label.contains("区报价")||clean(label).matches("[1-9一二三四五六七八九]区(?:[.、,，][1-9一二三四五六七八九]区)*"))) {
                        zoneName=found.group(1);row.put("sourceZoneLabel",label).put("sourceZoneCell",source.address(r,c));
                    }
                    if(provider.equals("万邦")) {
                        var minimum=Pattern.compile("(?i)([0-9.]+)G起重").matcher(label);
                        if(minimum.find())row.put("minChargeWeightKg",Double.parseDouble(minimum.group(1))/1000);
                    }
                }
            }
            row.put("zoneName",normalizeZone(zoneName));
            if(provider.equals("顺丰")&&countryCode(countryRaw).equals("NZ")&&clean(parseWeight).equalsIgnoreCase("1,001-5KG")) {
                parseWeight="1.001-5KG";row.put("normalizationNote","用户确认：新西兰1,001-5KG表示1.001-5KG");
            }
            if(parseWeight.contains("(")||parseWeight.contains("（"))pending(row,"重量范围附带首续重条件，需核对完整规则");
            try { var range=parseRange(parseWeight.contains("以内")?parseWeight:parseWeight.replaceAll("[（(].*$","")); row.put("weightFromKg",range.from).put("weightToKg",range.to).put("weightFromInclusive",range.includeFrom).put("weightToInclusive",range.includeTo); }
            catch(IllegalArgumentException e){issue(target,r+1,"重量段",e.getMessage(),"error");continue;}
            row.put("sourceWeightRange",weight);
            if(provider.equals("顺丰")){
                if(weightColumn>=0)row.put("sourceWeightCell",source.address(r,weightColumn));
                sfPrice(row,source,r,columns,target);
                if(weightColumn!=columns.weight) {
                    row.put("sourceWeightSelection","latest-price-group");
                    if(sfPriceCellBlank(source.cell(r,columns.settlement))) {
                        issue(target,r+1,"pricePerKg","最新价格组缺少折后运费，禁止回退旧价："+source.address(r,columns.settlement),"error");
                        pending(row,"最新价格组缺少折后运费");
                    }
                }
            }
            else numeric(row,"pricePerKg",source,r,columns.rate,target,false);
            if(provider.equals("顺丰")&&columns.fees.size()>1)sfRegistrationFee(row,source,r,columns,target);
            else {
                numeric(row,"registrationFee",source,r,columns.fee,target,false);
                row.put("sourceFeeLabel",columns.fee>=0?source.text(columns.feeHeaderRow,columns.fee):"");
            }
            if(columns.minimum>=0) {
                var raw=source.text(r,columns.minimum);
                var headerText=source.text(columns.headerRow,columns.minimum);
                if(raw.isBlank())row.put("sourceMinimumWeightKind","blank-column").put("sourceMinimumWeightCell",source.address(r,columns.minimum));
                else try {
                    var minimumMatch=Pattern.compile("(?i)^([0-9]+(?:\\.[0-9]+)?)\\s*(KG|G|公斤|千克|克)?$").matcher(raw.trim());
                    if(!minimumMatch.matches())throw new IllegalArgumentException();
                    var unit=minimumMatch.group(2);
                    if(unit==null)unit=headerText.matches("(?i).*(?:KG|公斤|千克).*")?"KG":headerText.matches("(?i).*(?:[（(]G[)）]|克).*")?"G":"KG";
                    row.put("minChargeWeightKg",LogisticsMinimumWeight.kilograms(minimumMatch.group(1),unit))
                            .put("sourceMinimumWeightKind","column").put("sourceMinimumWeightCell",source.address(r,columns.minimum)).put("sourceMinimumWeightText",headerText+"="+raw);
                } catch(Exception invalid) {
                    issue(target,r+1,"minChargeWeightKg","最低计费重量列包含无效重量："+raw,"error");
                    pending(row,"最低计费重量列无效，需核对");
                }
            }
            if(source.wholeSheetMinimum>0)row.put("minChargeWeightKg",Math.max(row.path("minChargeWeightKg").asDouble(),source.wholeSheetMinimum));
            if(columns.step>=0)numeric(row,"billingStepKg",source,r,columns.step,target,true);
            if(columns.linehaul>=0) {
                numeric(row,"linehaulPerKg",source,r,columns.linehaul,target,!zhengzhou);
                if(zhengzhou) {
                    if(!source.text(columns.headerRow,columns.linehaul).toUpperCase(Locale.ROOT).matches(".*(?:KG|公斤|千克).*")
                            || !row.path("linehaulPerKg").isNumber() || !row.path("pricePerKg").isNumber()) {
                        issue(target,r+1,"干线费","郑州干线费须为有效的人民币每KG金额，不能按每票费叠加","error");
                        continue;
                    }
                    row.set("sourcePricePerKg",row.path("pricePerKg").deepCopy());
                    row.set("sourceLinehaulPerKg",row.path("linehaulPerKg").deepCopy());
                    row.put("pricePerKg",row.path("pricePerKg").decimalValue().add(row.path("linehaulPerKg").decimalValue()));
                    row.put("linehaulPerKg",0).put("normalizationNote","用户确认：郑州线下E邮宝公斤费包含干线费（元/KG），处理费单独计入");
                } else if(row.path("linehaulPerKg").asDouble()>0)pending(row,"干线费需要明确计费叠加规则");
            } else if(zhengzhou) {
                issue(target,r+1,"干线费","郑州线下E邮宝缺少干线费每KG列，不能默认为零","error");
            }
            readRowEta(row,target,source,r,columns);
            if(yanwenEta!=null)yanwenEta.apply(row,target,r+1,sourceContinent);
            var notes=new LinkedHashSet<String>();
            if(provider.equals("极通环球")){notes.add(columns.code>=0?source.text(r,columns.code):"");pending(row,"同表含多个下单产品及附加操作费，价格仅供管理，需人工确认适用产品");}
            for(int c:columns.notes) {var note=source.text(r,c);if(!note.isBlank()&&!note.equals("/"))notes.add(note);}
            row.put("notes",String.join("\n",notes));
            if(provider.equals(JisuSourceRules.PROVIDER))row.put("sourceWeightCell",source.address(r,columns.weight));
            if(provider.equals("闪电猴")) {
                var billingNote=row.path("notes").asText();
                var minimum=Pattern.compile("(?i)([0-9]+(?:\\.[0-9]+)?)\\s*(KG|G|公斤|千克|克)\\s*起重").matcher(billingNote);
                if(minimum.find()&&billingNote.contains("按克计费")) {
                    double value=Double.parseDouble(minimum.group(1));
                    row.put("minChargeWeightKg",minimum.group(2).matches("(?i)KG|公斤|千克")?value:value/1000).put("billingStepKg",0.001);
                } else pending(row,"闪电猴最低计费重量与计费进位需核对");
                var volume=Pattern.compile("(?i)(?:长[*×]宽[*×]高|L[*×]W[*×]H)/(\\d+)").matcher(billingNote.replaceAll("\\s+",""));
                if(volume.find())row.put("volumeDivisor",Integer.parseInt(volume.group(1))).put("volumetric",true);
                normalizeShandianhouBoundary(row,target);
            }
            for(int c=0;c<source.width(r);c++)if(source.text(r,c).matches("(?s).*(暂时关停|暂停服务|暂停收寄|停止收寄).*")) {
                pending(row,"原表标记暂停服务，禁止自动报价");row.put("notes",row.path("notes").asText()+"\n[服务状态]"+source.text(r,c));
            }
            add(target,row,source,r,file);
        }
        for(var c:channels.values()) {
            c.put("sourceNotes",String.join("\n",allNotes));
            if(yunexpress!=null) {
                var codes=titleProductCodes(source,"云途");
                if(codes.size()>1)issue(c,0,"产品代码","同一渠道标题包含多个产品代码，需核对归属","error");
                var stepPattern=Pattern.compile(yunexpress.large()?"所有国家[^\\n]*以1[Gg]为单位进位":"加拿大[^\\n]*以1[Gg]为单位进位");
                var step=stepPattern.matcher(String.join("\n",allNotes));boolean hasStep=step.find();String evidence=hasStep?step.group():"";
                for(var value:c.path("rows"))if(yunexpress.large()||value.path("countryCode").asText().equals("CA")) {
                    var row=(ObjectNode)value;
                    if(!hasStep)issue(c,row.path("sourceRow").asInt(),"计费进位","云途渠道的1g进位原文缺失或变化，需重新核对","error");
                    else row.put("pricingModel",LogisticsGramPricing.MODEL).put("sourceBillingStepKg",0.001).put("sourceBillingStepText",evidence);
                }
            }
            if(provider.equals(JisuSourceRules.PROVIDER))JisuSourceRules.apply(c);
            // Unknown conditional pricing must not silently become zero surcharges.
            var important=String.join("\n",allNotes);
            if(important.matches("(?s).*(免泡|半泡|倍.*[泡重]|干线费|附加费|进位|起重|最低|起收|计费|体积|材积|燃油).*")) {
                var businessNotes=allNotes.stream().filter(n->n.matches("(?s).*(免泡|半泡|倍.*[泡重]|干线费|附加费|进位|起重|最低|起收|计费|体积|材积|燃油).*"))
                        .sorted().toList();
                for(var row:c.path("rows")) {
                    pending((ObjectNode)row,"表尾计费/适用规则需适配核对");
                    ((ObjectNode)row).put("notes",row.path("notes").asText()+"\n[表级规则]\n"+String.join("\n",businessNotes));
                }
            }
            var reviewNotes=allNotes.stream().filter(n->n.matches("(?s).*(邮编|尺寸|申报|关税|税费|备注|说明).*"))
                    .sorted().toList();
            if(!reviewNotes.isEmpty())for(var row:c.path("rows"))warn((ObjectNode)row,"原表普通尺寸、邮编或说明需要人工复核");
        }
        return recognized;
    }
    /** Confirmed supplier copy/paste error. Never makes product codes globally authoritative. */
    private boolean confirmedWanbangSensitiveName(Source source,String provider,String name,String code,String country) {
        if(!provider.equals("万邦")||!Set.of("GR","BG","CY").contains(country)
                ||!CompanyChannelScope.normalize(source.sheet.getSheetName()).equals("万邦优选专线敏感")
                ||!CompanyChannelScope.normalize(name).equals("欧洲优选服装专线")
                ||!CompanyChannelScope.normalize(code).equals("ecsl-p"))return false;
        var expected=source.scope.match(provider,"欧洲优选专线敏感",code);
        if(!expected.accepted()||expected.entry()==null
                ||!expected.entry().path("channelName").asText().equals("万邦优选专线敏感"))return false;
        var title=source.titleIdentities.computeIfAbsent(provider,p->titleIdentity(source,p));
        return !title.evidence().isEmpty()&&title.decision().accepted()&&title.decision().entry()!=null
                &&title.decision().entry().path("id").equals(expected.entry().path("id"));
    }
    private boolean parseMatrix(Source source,String provider,String file,Map<String,ObjectNode> channels) {
        var sheetChannel=sheetChannelName(source,provider);
        int header=-1;
        for(int r=0;r<=source.lastContentRow;r++)if(source.text(r,1).contains("运费")&&source.text(r,2).contains("费")){header=r;break;}
        if(header<0)return false;
        for(int c=1;c<source.width(header);c+=2) {
            if(!source.text(header,c).contains("运费"))continue;
            String name="";
            for(int h=header-1;h>=0;h--){var label=source.text(h,c);if(label.contains("专线")&&!label.contains("生效")){name=label;break;}}
            if(name.isBlank())for(int h=header-1;h>=0;h--){var label=source.text(h,c);if(!label.isBlank()){name=label;break;}}
            if(name.isBlank())name=source.sheet.getSheetName()+"-"+CellReference.convertNumToColString(c);
            boolean zoned=name.matches("[1-9一二三四五六七八九]区");String zone=zoned?normalizeZone(name):"";
            boolean sheetFallback=zoned||sheetChannel.equals("ebay挂号保建品");
            if(sheetFallback)name=source.sheet.getSheetName();
            var target=selected(source,provider,name,"",header,channels,sheetFallback);
            if(target==null){for(int r=header+1;r<=source.lastContentRow;r++)source.parsedRows.add(r);continue;}
            for(int r=header+1;r<=source.lastContentRow;r++) {
                if(referenceSection(source,r)||source.text(r,0).contains("邮编分区")||source.text(r,0).equals("分区")){for(int i=r;i<=source.lastContentRow;i++)source.referenceRows.add(i);break;}
                var text=source.text(r,0);if(!looksRange(text))continue;
                var destination=sheetChannel.contains("加拿大")?"加拿大":sheetChannel.contains("澳大利亚")?"澳大利亚":"美国";
                var row=mapper.createObjectNode().put("areaName",destination).put("zoneName",zone)
                        .put("countryCode",countryCode(destination)).put("currency","CNY").put("pricingModel","per-kg");
                try{var range=parseRange(text);row.put("weightFromKg",range.from).put("weightToKg",range.to).put("weightFromInclusive",range.includeFrom).put("weightToInclusive",range.includeTo);}
                catch(IllegalArgumentException e){issue(target,r+1,"重量段",e.getMessage(),"error");continue;}
                if(provider.equals("通邮")&&noQuoteMarker(source,r,c)&&noQuoteMarker(source,r,c+1)) {
                    skipUnavailableQuote(source,target,r,"本渠道运费、处理费均为无报价标记，已跳过此档，不参与报价",c,c+1);
                    continue;
                }
                numeric(row,"pricePerKg",source,r,c,target,false);numeric(row,"registrationFee",source,r,c+1,target,false);
                row.put("sourceFeeLabel",source.text(header,c+1));
                pending(row,"横向渠道表的收寄条件和表尾附加规则待核对");add(target,row,source,r,file);
            }
        }
        return true;
    }

    /** Only explicit literal markers are exclusions; blanks, formulas and partial prices still fail validation. */
    private boolean noQuoteMarker(Source source,int row,int column) {
        var cell=source.cell(row,column);
        return cell!=null&&!source.formulaCells.contains(cell)&&cell.getCellType()==CellType.STRING
                &&Set.of("-","—","–").contains(source.text(row,column).trim());
    }

    private void skipUnavailableQuote(Source source,ObjectNode target,int row,String reason,int... columns) {
        // A matrix exclusion belongs to this channel only. Other channel columns in the same row still parse.
        source.parsedRows.add(row);
        String cells=Arrays.stream(columns).mapToObj(c->source.address(row,c)).collect(java.util.stream.Collectors.joining("、"));
        issue(target,row+1,"无报价已跳过",reason+"（"+cells+"）","warning");
    }

    private boolean parseIntervalMatrix(Source source,String provider,String file,Map<String,ObjectNode> channels) {
        int header=-1;for(int r=0;r<source.lastContentRow;r++)if(clean(source.text(r,0)).matches("重量段(?:/)?KG")){header=r;break;}
        if(header<0)return false;boolean recognized=false;
        for(int c=1;c<Math.min(source.width(header),80);c++) {
            var name=source.text(header,c);if(name.isBlank()||!source.text(header+1,c).matches("(?i).*(运费|价格).*(票|件).*"))continue;
            double previous=0;
            for(int r=header+2;r<=source.lastContentRow;r++) {
                var raw=clean(source.numberText(r,0));if(!raw.matches("[0-9.]+"))continue;double upper=Double.parseDouble(raw);if(upper<=previous)continue;
                source.filteredOtherRows.put(r,"整票档位价");previous=upper;recognized=true;
            }
        }
        return recognized;
    }

    /** A country block can contain horizontal zone headers with a rate/fee pair per zone. */
    private int parseHorizontalZones(Source source,int header,String provider,String file,Map<String,ObjectNode> channels) {
        int weight=-1,country=-1;var zones=new LinkedHashMap<Integer,String>();
        for(int c=0;c<source.width(header);c++) {
            String text=clean(source.text(header,c));
            if(text.equals("重量区间")||text.equals("重量段"))weight=c;
            if(!countryCode(text).isBlank()&&countryName(text).equals(text))country=c;
            if(text.matches("[1-9一二三四五六七八九]区")&&source.address(header,c).equals(new CellReference(header,c).formatAsString()))zones.put(c,normalizeZone(text));
        }
        if(weight<0||country<0||zones.size()<2)return -1;
        int end=source.mergeEndRow(header,country);
        if(end<=header+1)return -1;
        boolean jitongBattery=provider.equals("极通环球")&&jitongBatterySheet(source);
        var sourceCode=jitongBattery?JitongPureBatteryRules.code(String.join("\n",source.resolvedTexts(header))):"";
        var target=selected(source,provider,jitongBattery?JitongPureBatteryRules.NAME:source.sheet.getSheetName().trim(),sourceCode,header,channels,!jitongBattery);
        if(target==null){for(int r=header;r<=end;r++)source.parsedRows.add(r);return end;}

        for(var zone:zones.entrySet()) {
            int rate=zone.getKey(),fee=rate+1;
            if(!source.text(header+1,rate).contains("运费")||!source.text(header+1,fee).contains("挂号费")) {
                issue(target,header+2,"分区表头","横向分区必须有各自运费和挂号费列","error");return end;
            }
            for(int r=header+2;r<=end;r++) {
                String rawWeight=source.text(r,weight);if(source.rowEmpty(r))continue;
                var row=mapper.createObjectNode().put("areaName",countryName(source.text(header,country))).put("countryCode",countryCode(source.text(header,country)))
                        .put("zoneName",zone.getValue()).put("currency","CNY").put("pricingModel","per-kg").put("sourceWeightRange",rawWeight)
                        .put("sourceZoneLabel",source.text(header,rate)).put("sourceZoneCell",source.address(header,rate));
                if(jitongBattery)row.put("sourceProductCode",sourceCode);
                try{var range=parseRange(rawWeight);row.put("weightFromKg",range.from).put("weightToKg",range.to).put("weightFromInclusive",range.includeFrom).put("weightToInclusive",range.includeTo);}
                catch(IllegalArgumentException e){issue(target,r+1,"重量段",e.getMessage(),"error");continue;}
                numeric(row,"pricePerKg",source,r,rate,target,false);numeric(row,"registrationFee",source,r,fee,target,false);
                row.put("sourceFeeLabel",source.text(header+1,fee));
                row.put("notes",String.join("\n",new LinkedHashSet<>(source.resolvedTexts(header))));
                pending(row,"分区、不同下单产品及附加操作费需核对，暂不开放自动报价");
                add(target,row,source,r,file);
            }
        }
        return end;
    }

    private void parseYunexpressJapanFirstNext(Source source,String file,Map<String,ObjectNode> channels) {
        // Inspect the dedicated Japan section independently: damaged first/next headers
        // must never fall back to the preceding kilogram-price header or the old filter.
        Map<String,Integer> headers=Map.of();Set<String> duplicateHeaders=Set.of();int headerRow=-1;
        var sourceBands=new HashSet<String>();ObjectNode selectedTarget=null;int japanRows=0;
        for(int r=0;r<=source.lastContentRow;r++) {
            if(headerRow>=0&&referenceSection(source,r))break;
            var found=new HashMap<String,Integer>();var duplicates=new HashSet<String>();
            for(int col=0;col<source.width(r);col++) {
                String label=clean(source.text(r,col));
                String field=label.equals("首重")?"first":label.equals("续重")?"next":
                    aliases.firstMatch("云途",label,List.of("country","weightRange","minimumWeight","billingStep","eta","zone"));
                if(!field.isBlank()&&found.put(field,col)!=null)duplicates.add(field);
            }
            if(found.containsKey("country")){headers=found;duplicateHeaders=duplicates;headerRow=r;continue;}
            boolean japan=headers.containsKey("country")&&countryCode(source.text(r,headers.get("country"))).equals("JP");
            if(!japan)japan=source.rowTexts(r).stream().anyMatch(t->Set.of("日本","JP").contains(t.trim()));
            if(!japan)continue;
            var codes=titleProductCodes(source,"云途");var code=codes.size()==1?codes.iterator().next():"";
            var target=selected(source,"云途",YunexpressJapanFirstNext.NAME,code,r,channels,true);
            source.parsedRows.add(r);if(target==null)continue;selectedTarget=target;japanRows++;
            try {
                if(!code.equals(YunexpressJapanFirstNext.CODE))throw new IllegalArgumentException("云途日本须有唯一产品代码BKPHR，不能猜测渠道归属");
                var required=List.of("country","weightRange","minimumWeight","billingStep","first","next");
                if(!headers.keySet().containsAll(required)||required.stream().anyMatch(duplicateHeaders::contains))
                    throw new IllegalArgumentException("云途日本表头缺失或重复：须有国家、重量(KG)、最低计费重(KG)、进位制(KG)、首重、续重");
                for(String key:List.of("weightRange","minimumWeight","billingStep"))
                    if(!clean(source.text(headerRow,headers.get(key))).toUpperCase(Locale.ROOT).matches(".*(?:KG|公斤|千克).*"))
                        throw new IllegalArgumentException("云途日本重量与进位列须明确KG单位，禁止套用默认单位");
                if(headers.containsKey("zone")&&!source.text(r,headers.get("zone")).isBlank())throw new IllegalArgumentException("云途日本出现分区价格，须重新核对");
                var range=parseRange(source.text(r,headers.get("weightRange")));
                var row=mapper.createObjectNode().put("areaName","日本").put("countryCode","JP").put("sourceCountry","日本").put("sourceCountryCode","JP")
                    .put("sourceProductCode",code).put("sourceCode",code).put("currency","CNY").put("zoneName","")
                    .put("weightFromKg",range.from).put("weightToKg",range.to).put("weightFromInclusive",range.includeFrom).put("weightToInclusive",range.includeTo)
                    .put("sourceWeightRange",source.text(r,headers.get("weightRange")));
                for(var pair:Map.of("sourceFirstWeightKg","minimumWeight","sourceNextWeightKg","billingStep","sourceFirstWeightPrice","first","sourceNextWeightPrice","next").entrySet())
                    numeric(row,pair.getKey(),source,r,headers.get(pair.getValue()),target,false);
                row.put("sourceFirstWeightCell",source.address(r,headers.get("minimumWeight"))).put("sourceNextWeightCell",source.address(r,headers.get("billingStep")))
                    .put("sourceFirstPriceCell",source.address(r,headers.get("first"))).put("sourceNextPriceCell",source.address(r,headers.get("next")))
                    .put("sourceWeightCell",source.address(r,headers.get("weightRange"))).put("sourceMinimumWeightKind","column");
                var eta=new Columns();eta.headerRow=headerRow;eta.eta=headers.getOrDefault("eta",-1);readRowEta(row,target,source,r,eta);
                var expanded=YunexpressJapanFirstNext.expand(row);
                if(!sourceBands.add(range.from+":"+range.to))throw new IllegalArgumentException("云途日本重量段重复，禁止选择其中一套价格");
                for(var price:expanded)add(target,price,source,r,file);
            } catch(IllegalArgumentException failure){issue(target,r+1,"云途日本首续重",failure.getMessage(),"error");}
        }
        if(japanRows>0&&(japanRows!=2||!sourceBands.equals(Set.of("0.0:2.0","2.0:5.0"))))
            issue(selectedTarget,0,"云途日本首续重","日本两档必须完整且唯一：0<W≤2kg及2<W≤5kg，禁止漏行后部分更新","error");
    }

    private boolean parseYanwenJapanFirstNext(Source source,int r,String provider,String file,String section,Columns columns,Map<String,ObjectNode> channels) {
        if(!provider.equals("燕文")||!YanwenJapanFirstNext.CHANNELS.contains(section)
                ||!countryCode(source.text(r,columns.country)).equals("JP"))return false;
        var code=zhengzhouProductCode(source);
        var target=selected(source,provider,section,code,r,channels,section.equals(source.sheet.getSheetName().trim()));
        if(target==null)return true;
        source.parsedRows.add(r);
        try {
            int first=-1,next=-1;
            for(int col=0;col<source.width(columns.headerRow);col++) {
                var label=clean(source.text(columns.headerRow,col));
                if(label.equals("首重"))first=col;
                if(label.equals("续重"))next=col;
            }
            if(first<0||next<0||columns.firstPrice<0||columns.nextPrice<0||columns.fee<0||columns.weight<0)
                throw new IllegalArgumentException("日本首续重缺少首重、续重、价格、处理费或重量段列，禁止猜测默认值");
            var row=mapper.createObjectNode().put("areaName","日本").put("countryCode","JP").put("sourceCountry","日本")
                .put("sourceCountryCode","JP").put("sourceProductCode",code).put("currency","CNY").put("zoneName","")
                .put("sourceWeightRange",source.text(r,columns.weight)).put("sourceFeeLabel",source.text(columns.headerRow,columns.fee));
            var range=parseRange(source.text(r,columns.weight));
            row.put("weightFromKg",range.from).put("weightToKg",range.to).put("weightToInclusive",range.includeTo);
            numeric(row,"sourceFirstWeightKg",source,r,first,target,false);
            numeric(row,"sourceNextWeightKg",source,r,next,target,false);
            numeric(row,"sourceFirstWeightPrice",source,r,columns.firstPrice,target,false);
            numeric(row,"sourceNextWeightPrice",source,r,columns.nextPrice,target,false);
            numeric(row,"registrationFee",source,r,columns.fee,target,false);
            if(!row.path("registrationFee").isNumber()||row.path("registrationFee").asDouble()<0)
                throw new IllegalArgumentException("日本首续重处理费缺失或无效");
            row.put("sourceFirstWeightCell",source.address(r,first)).put("sourceNextWeightCell",source.address(r,next))
                .put("sourceFirstPriceCell",source.address(r,columns.firstPrice)).put("sourceNextPriceCell",source.address(r,columns.nextPrice))
                .put("sourceWeightCell",source.address(r,columns.weight));
            readRowEta(row,target,source,r,columns);
            for(var expanded:YanwenJapanFirstNext.expand(row))add(target,expanded,source,r,file);
        } catch(IllegalArgumentException failure) {issue(target,r+1,"日本首续重",failure.getMessage(),"error");}
        return true;
    }

    private static int weightColumnRank(String label) {
        if(label.contains("重量段")||label.contains("重量区间")||label.contains("重量范围"))return 3;
        if(label.contains("限制"))return 1;
        return 2;
    }

    private Columns detect(Source source,int r,String provider) {
        var c=new Columns();c.headerRow=r;c.feeHeaderRow=r;int last=source.width(r);
        for(int col=0;col<Math.min(last,80);col++) {
            String t=clean(source.text(r,col)); String lower=t.toLowerCase(Locale.ROOT);
            if(t.matches("运费|单价|公斤价")&&clean(source.text(r+1,col)).matches("(?i)[(（]?(RMB|CNY|元)/(KG|公斤|千克)[)）]?"))t+=clean(source.text(r+1,col));
            if(provider.equals("顺丰") && t.matches("折扣|折扣率")) {
                if(c.discount>=0)c.ambiguousSfPrice=true;
                c.discount=col;
            }
            var field=t.length()>60?"":aliases.firstMatch(provider,t,HEADER_FIELDS);
            // An explicit net-price column must never silently fall back to list price.
            if(provider.equals("顺丰") && !field.equals("settlementRate") && t.length()<=60
                    && t.matches("(?i).*(折后|折扣后|结算).*(价|费|金额|RMB|CNY|元).*"))c.unknownSfSettlement.add(col);
            switch(field){
                case "country"->c.country=col;case "countryCode"->c.countryCode=col;case "continent"->c.continent=col;case "channel"->c.channel=col;case "productCode"->c.code=col;
                case "weightFrom"->{c.from=col;if(t.contains("克"))c.boundsInGrams=true;}case "weightTo"->{c.to=col;if(t.contains("克"))c.boundsInGrams=true;}
                case "minimumWeight"->c.minimum=col;case "billingStep"->c.step=col;case "weightRange"->{if(c.weight<0||weightColumnRank(t)>weightColumnRank(source.text(r,c.weight)))c.weight=col;}case "pricePerKg"->c.rate=col;
                case "settlementRate"->{if(c.settlement>=0)c.ambiguousSfPrice=true;c.settlement=col;}case "registrationFee"->{c.fee=col;c.fees.add(col);}
                case "firstWeightPrice"->{c.firstPrice=col;c.firstKg=firstNumber(t,0.5);}case "nextWeightPrice"->{c.nextPrice=col;c.nextKg=firstNumber(t,0.5);}
                case "linehaulPerKg"->c.linehaul=col;case "originRegion"->c.origin=col;case "zone"->c.zone=col;case "eta"->c.eta=col;case "notes"->c.notes.add(col);default->{}
            }
            if(!field.equals("registrationFee")&&t.matches(".*(附加费|燃油费|超尺寸费|重派费|服务费).*")&&!t.matches(".*(备注|说明).*"))c.blockingFeeHeaders.add(t);
        }
        if(c.rate<0&&c.firstPrice<0&&(c.weight>=0||(c.from>=0&&c.to>=0)))for(int col=0;col<Math.min(source.width(r+1),80);col++) {
            String t=clean(source.text(r+1,col));var field=t.length()>60?"":aliases.firstMatch(provider,t,List.of("pricePerKg","firstWeightPrice","nextWeightPrice","registrationFee"));
            if(field.equals("pricePerKg"))c.rate=col;if(field.equals("registrationFee")){if(c.feeHeaderRow!=r+1)c.fees.clear();c.fee=col;c.feeHeaderRow=r+1;c.fees.add(col);}
            if(field.equals("firstWeightPrice")){c.firstPrice=col;c.firstKg=firstNumber(t,0.5);}if(field.equals("nextWeightPrice")){c.nextPrice=col;c.nextKg=firstNumber(t,0.5);}
            if(!field.equals("registrationFee")&&t.matches(".*(附加费|燃油费|超尺寸费|重派费|服务费).*")&&!t.matches(".*(备注|说明).*"))c.blockingFeeHeaders.add(t);
        }
        if(c.country>=0&&c.weight<0&&c.from<0)for(int col=0;col<Math.min(last,80);col++)if(looksRange(source.text(r,col))) {
            for(int priceCol=col;priceCol<=Math.min(col+1,79);priceCol++) {
                String next=clean(source.text(r+1,priceCol));if(next.contains("运费")&&next.toLowerCase(Locale.ROOT).contains("kg")){c.fixedWeight=source.text(r,col);c.rate=priceCol;c.fee=priceCol+1;break;}
            }
            if(!c.fixedWeight.isBlank())break;
        }
        // Other providers keep their existing original-price behavior.
        // Two-level 4PX headers place fee/rate on the row below the country/weight header.
        if(c.weight>=0 && c.country>=0 && c.rate<0 && aliases.matches(provider,"pricePerKg",source.text(r+1,5))) {c.rate=5;c.fee=6;c.feeHeaderRow=r+1;}
        // Rongding has a title-defined destination rather than a country column.
        if(provider.equals("顺友")&&c.country>=0) {
            for(int col=0;col<Math.min(source.width(r+1),80);col++) {
                if(clean(source.text(r+1,col)).equals("中文"))c.country=col;
                if(clean(source.text(r+1,col)).equals("代码"))c.countryCode=col;
            }
        }
        if(c.country>=0&&c.rate>=0&&c.weight<0&&c.to<0&&c.fixedWeight.isBlank())c.fixedWeight=source.explicitWholeSheetWeight();
        return ((c.firstPrice>=0&&c.nextPrice>=0&&(c.country>=0||c.zone>=0))||(c.weight>=0 || c.to>=0||!c.fixedWeight.isBlank()) && (c.rate>=0 || c.firstPrice>=0 || (provider.equals("顺丰")&&c.settlement>=0)))?c:null;
    }
    private void normalizeShandianhouBoundary(ObjectNode row,ObjectNode target) {
        // The first endpoint is eligible; billing applies the explicitly stated minimum before matching.
        var lower=row.path("weightFromKg").decimalValue();
        var minimum=row.path("minChargeWeightKg");
        if(minimum.isNumber()&&minimum.asDouble()>0&&lower.compareTo(minimum.decimalValue())==0) {
            row.put("weightFromInclusive",true);
            return;
        }
        // Source tables express adjacent gram tiers as 200g / 201g. Retain rawValues for audit.
        for(var previous:target.path("rows")) {
            if(!previous.path("countryCode").asText().equals(row.path("countryCode").asText())
                    ||!previous.path("sourceProductCode").asText().equals(row.path("sourceProductCode").asText())
                    ||!previous.path("zoneName").asText().equals(row.path("zoneName").asText()))continue;
            var upper=previous.path("weightToKg").decimalValue();
            if(previous.path("weightToInclusive").asBoolean(true)
                    &&lower.subtract(upper).compareTo(new java.math.BigDecimal("0.001"))==0) {
                row.put("weightFromKg",upper).put("weightFromInclusive",false);
                return;
            }
        }
        if(!row.path("weightFromInclusive").asBoolean())pending(row,"原表重量下限为严格大于，最低计重及各档起点需物流商确认");
    }
    private static final Pattern SF_PH_ANCHOR=Pattern.compile("(首重|续重)(?:0\\.1KG|100G|0\\.1公斤|100克|\\(0\\.1KG\\)|\\(100G\\))(?:原价|运费)?");

    private static String sfPhLabel(Source s,int r,int c) {
        return clean(java.text.Normalizer.normalize(s.text(r,c),java.text.Normalizer.Form.NFKC)).toUpperCase(Locale.ROOT);
    }

    private static String sfPhField(String label) {
        return switch(label) {
            case "国家","国家名称","国家/地区","国家(地区)","目的国","国家中文名","中文名称" -> "国家";
            case "CODE","COUNTRYCODE","国家简码","国家代码","分区","分区代码","分区编码","分区编号" -> "分区";
            case "时效","参考时效","参考时效(工作日)","参考时效(天)","运输时效","时效(工作日)" -> "时效";
            case "计费重量限制(KG)","计费重量限制","重量限制(KG)","重量限制","限重(KG)","限重","重量上限(KG)" -> "限重";
            case "偏远附加费/票","偏远附加费(元/票)","偏远附加费","偏远地区附加费/票","偏远费/票" -> "偏远费";
            default -> "";
        };
    }

    // Only two distinct rate headings start a section. Weight-limit sentences in kg
    // rows also contain both keywords and must not switch the parser to first/next.
    private static Columns sfPhSection(Source s,int r) {
        var section=new Columns();
        section.headerRow=r;
        for(int c=0;c<s.width(r);c++) {
            var label=sfPhLabel(s,r,c);
            if(SF_PH_ANCHOR.matcher(label).matches()) {
                if(label.startsWith("首重"))section.firstPrice=c;
                else section.nextPrice=c;
            }
            switch(sfPhField(label)) {
                case "国家" -> section.country=c;
                case "分区" -> section.countryCode=c;
            }
        }
        return section.firstPrice>=0&&section.nextPrice>=0?section:null;
    }

    private static boolean sfPhilippinesRow(Source s,int r,Columns h) {
        // The same sheet also contains regular kg rates and other countries' first/next rates.
        if(h!=null&&h.rate>=0)return false;
        if(h!=null&&h.countryCode>=0&&s.text(r,h.countryCode).startsWith("PH-"))return true;
        if(h!=null&&h.country>=0)return s.text(r,h.country).equals("菲律宾");
        var values=s.resolvedTexts(r);
        return values.contains("菲律宾")&&values.stream().anyMatch(v->v.startsWith("PH-"));
    }

    private static AppException sfPhHeaderError(int header,String reason) {
        return AppException.unprocessable("顺丰菲律宾第"+(header+1)+"行表头"+reason+"。请核对首重、续重各自的原价、折扣和折后运费列，以及限重和偏远费列。");
    }

    private static Map<String,Integer> sfPhilippinesColumns(Source s,int header,int row) {
        var fields=new HashMap<String,Integer>();
        String group="";
        for(int c=0;c<Math.max(s.width(header),s.width(row));c++) {
            String label=sfPhLabel(s,header,c);
            // A blank heading with data could conceal a new settlement rate.
            if(label.isBlank()&&s.text(row,c).isBlank())continue;
            if(label.matches("序号|NO\\.?|COUNTRY|国家英文名|英文名称"))continue;
            if(label.matches("说明|备注|服务说明|时效说明|备注说明")) {
                String note=s.text(row,c);
                if(note.matches("(?s).*(加收|附加费|另收|额外收费|折扣|结算|[0-9]元).*")||note.matches("[0-9.]+%?"))
                    throw AppException.unprocessable("顺丰菲律宾 "+s.address(row,c)+" 的说明可能包含新的费用条件。请先核对计费规则，不要将费用列当作备注。");
                continue;
            }
            String field=sfPhField(label);
            if(SF_PH_ANCHOR.matcher(label).matches()) {
                group=label.substring(0,2);
                field=group+"原价";
            } else if(field.isEmpty()) {
                // Bare discount/net headings belong to the preceding 100g rate.
                // Explicitly qualified headings may move independently of that group.
                boolean qualified=label.startsWith("首重")||label.startsWith("续重");
                String owner=qualified?label.substring(0,2):group;
                String kind=switch(qualified?label.substring(2):label) {
                    case "折扣","折扣率" -> "折扣";
                    case "折扣后运费","折扣后金额","折后运费","折后金额","折后价","结算运费" -> "折后运费";
                    default -> "";
                };
                if(kind.isEmpty()||owner.isEmpty())
                    throw sfPhHeaderError(header,new CellReference(header,c).formatAsString()+"无法确认列的用途或计价归属");
                field=owner+kind;
            }
            if(fields.putIfAbsent(field,c)!=null)throw sfPhHeaderError(header,"中"+field+"重复或归属冲突");
        }
        for(String required:List.of("国家","分区","时效","首重原价","首重折扣","首重折后运费","续重原价","限重","偏远费"))
            if(!fields.containsKey(required))throw sfPhHeaderError(header,"缺少"+required);
        if(fields.containsKey("续重折扣")!=fields.containsKey("续重折后运费"))
            throw sfPhHeaderError(header,"中的续重折扣和折后运费不成对，不能回退到原价");
        return fields;
    }

    private void parseSfPhilippines(Source s,int r,Columns h,Map<String,ObjectNode> channels,String file) {
        var target=selected(s,"顺丰",SfPhilippinesTariff.CHANNEL,"",r,channels,true);
        if(target==null)return;
        if(h==null)throw AppException.unprocessable("顺丰菲律宾第"+(r+1)+"行找不到对应表头。请核对本段首重和续重是否均标明 0.1kg。");
        if(s.resolvedTexts(r).stream().anyMatch(t->t.matches("(?s).*(关停|停收|暂停|停运|停止收寄).*")))
            throw AppException.unprocessable("顺丰菲律宾第"+(r+1)+"行服务条件包含停运说明。请向物流商核对该分区是否仍可收寄。");
        var fields=sfPhilippinesColumns(s,h.headerRow,r);
        String zone=s.text(r,fields.get("分区"));
        if(!s.text(r,fields.get("国家")).equals("菲律宾")||!SfPhilippinesTariff.ZONES.contains(zone))
            throw AppException.unprocessable("顺丰菲律宾第"+(r+1)+"行国家或分区无效。请核对国家名称和 PH-1 至 PH-4 的分区代码。");
        int limit=fields.get("限重"),remote=fields.get("偏远费");
        String weight=clean(s.text(r,limit)).toUpperCase(Locale.ROOT);
        if(!weight.matches("(?:<=|≤)30KG\\(首重0\\.1KG[,，]续重0\\.1KG\\)"))
            throw AppException.unprocessable("顺丰菲律宾"+s.address(r,limit)+"限重或计费步长变化。请核对是否仍限重 30kg、首续重均为 0.1kg。");
        if(!s.text(r,remote).contains("偏远附加费取消"))
            throw AppException.unprocessable("顺丰菲律宾第"+(r+1)+"行服务条件变化。请向物流商确认是否仍可收寄且已取消偏远附加费。");
        var first=sfPhRate(s,r,fields,"首重");
        var next=sfPhRate(s,r,fields,"续重");
        var row=mapper.createObjectNode().put("currency","CNY").put("pricingModel",SfPhilippinesTariff.MODEL)
                .put("countryCode","PH").put("areaName","菲律宾").put("sourceCountry","菲律宾").put("sourceCountryCode","PH")
                .put("zoneName",zone).put("weightFromKg",0).put("weightToKg",30).put("weightFromInclusive",false).put("weightToInclusive",true)
                .put("sourceWeightRange",s.text(r,limit)).put("minChargeWeightKg",0.1).put("billingStepKg",0.1)
                .put("firstWeightKg",0.1).put("firstWeightPrice",first).put("nextWeightKg",0.1).put("nextWeightPrice",next)
                .put("pricePerKg",0).put("registrationFee",0).put("notes",s.text(r,remote));
        var eta=java.util.regex.Pattern.compile("(\\d+)\\s*[-–]\\s*(\\d+)").matcher(s.text(r,fields.get("时效")));
        if(eta.matches())row.put("etaMinDays",Integer.parseInt(eta.group(1))).put("etaMaxDays",Integer.parseInt(eta.group(2))).put("etaSource","source-row");
        add(target,row,s,r,file);s.priceCellsParsed+=2;
    }

    private static BigDecimal sfPhRate(Source s,int r,Map<String,Integer> fields,String group) {
        var original=sfPhilippinesAmount(s,r,fields.get(group+"原价"),group+"原价");
        // Only the older, undiscounted next-weight layout may use its listed price.
        if(!fields.containsKey(group+"折扣"))return original;
        var discount=sfPhilippinesAmount(s,r,fields.get(group+"折扣"),group+"折扣");
        var settlement=sfPhilippinesAmount(s,r,fields.get(group+"折后运费"),group+"折后运费");
        if(discount.compareTo(BigDecimal.ONE)>0||original.multiply(discount).compareTo(settlement)!=0)
            throw AppException.unprocessable("顺丰菲律宾第"+(r+1)+"行"+group+"原价、折扣和折后运费不一致。请核对折扣并重新计算、保存原表后再上传。");
        return settlement;
    }

    private static BigDecimal sfPhilippinesAmount(Source source,int row,int col,String field) {
        var cell=source.cell(row,col);
        // Display formats may round a 0.92 discount to 0.9 or a 7.36 price to 7.4.
        // Read the numeric value (including an existing cache), never evaluate a formula.
        if(cell!=null&&cell.getRowIndex()==row&&cell.getColumnIndex()==col
                &&(cell.getCellType()==CellType.NUMERIC||cell.getCellType()==CellType.FORMULA
                &&cell.getCachedFormulaResultType()==CellType.NUMERIC&&!cell.getCellFormula().contains("["))
                &&!DateUtil.isCellDateFormatted(cell)&&cell.getNumericCellValue()>0)
            return BigDecimal.valueOf(cell.getNumericCellValue());
        throw AppException.unprocessable("顺丰菲律宾 "+new CellReference(row,col).formatAsString()+" 的"+field+"缺失或无效。请核对正数金额和折扣，并重新计算、保存原表后再上传。");
    }

    private void add(ObjectNode target,ObjectNode row,Source source,int r,String file) {
        var identity=target.path("channelName").asText()+" "+target.path("logisticsAttribute").asText();
        if(LogisticsProductIdentity.attributeConflict(identity,sourceAttribute(source,r)))
            issue(target,r+1,"货物属性","渠道名称、登记属性与原表货物属性不一致，需核对价格区块","error");
        source.parsedRows.add(r);
        row.put("sourceFile",file).put("sourceSheet",source.sheet.getSheetName()).put("sourceRow",r+1);
        row.set("rawValues",source.rawRow(r));
        row.put("quoteReady",row.path("pendingReason").asText().isBlank());
        ((ArrayNode)target.path("rows")).add(row);
    }
    private void splitDistinctProducts(Map<String,ObjectNode> channels,String provider) {
        if(!provider.equals("万邦"))return;
        for(var entry:new ArrayList<>(channels.entrySet())) {
            var original=entry.getValue();var tiers=new HashMap<String,Set<String>>();
            for(var row:original.path("rows"))tiers.computeIfAbsent(scope(row)+"|"+row.path("weightFromKg")+"|"+row.path("weightToKg"),ignored->new HashSet<>()).add(row.path("sourceProductCode").asText());
            if(tiers.values().stream().noneMatch(codes->codes.size()>1&&!codes.contains("")))continue;
            channels.remove(entry.getKey());
            for(var row:original.path("rows")) {
                var code=row.path("sourceProductCode").asText();
                var target=channel(provider,original.path("channelName").asText()+"（"+code+"）",original.path("logisticsAttribute").asText(),channels);
                ((ArrayNode)target.path("rows")).add(row);
                if(!target.has("sourceNotes")) {target.set("sourceNotes",original.path("sourceNotes"));((ArrayNode)target.path("issues")).addAll((ArrayNode)original.path("issues"));}
            }
        }
    }
    private void applyFooterEta(Source source,Map<String,ObjectNode> channels) {
        if(channels.values().stream().anyMatch(c->c.path("providerName").asText().equals("燕文")))return;
        var candidates=new LinkedHashMap<String,List<EtaReference>>();
        var countries=new LinkedHashMap<String,String>();
        for(var channel:channels.values())for(var row:channel.path("rows"))countries.put(row.path("areaName").asText(),row.path("countryCode").asText());
        for(int r=0;r<=source.lastContentRow;r++) {
            if(source.parsedRows.contains(r))continue;
            var text=java.text.Normalizer.normalize(String.join(" ",new LinkedHashSet<>(source.resolvedTexts(r))),java.text.Normalizer.Form.NFKC);
            if((!text.contains("时效")&&!text.contains("签收"))||text.matches(".*(亚洲|欧洲|非洲|大洋洲|美洲).*"))continue;
            var etaText=text;
            // Tracking upload latency is not delivery time. Keep all delivery ranges so
            // conflicting delivery promises still require review.
            if(text.contains("签收时效"))etaText=text.replaceAll(ETA_RANGE.pattern()+"\\s*上网","");
            var parsedEta=parseEta(etaText,"第"+(r+1)+"行");if(parsedEta==null)continue;
            var eta=new EtaReference(parsedEta.min,parsedEta.max,text,parsedEta.cell);
            var named=countries.entrySet().stream().filter(e->!e.getKey().isBlank()&&text.contains(e.getKey())).toList();
            // A note for a country absent from this price table must never become a global ETA.
            if(named.isEmpty()&&COUNTRIES.keySet().stream().anyMatch(name->name.length()>1&&text.contains(name)))continue;
            if(named.size()>1)continue;
            var scope=named.size()==1?named.getFirst().getValue():"*";
            candidates.computeIfAbsent(scope,ignored->new ArrayList<>()).add(eta);
        }
        for(var channel:channels.values())for(var item:channel.path("rows")) {
            var row=(ObjectNode)item;if(row.path("etaMinDays").asInt()>0||row.path("etaMaxDays").asInt()>0||row.path("sourceEtaStatus").asText().equals("invalid"))continue;
            var references=candidates.getOrDefault(row.path("countryCode").asText(),candidates.getOrDefault("*",List.of()));
            if(references.isEmpty())continue;
            var first=references.getFirst();if(references.stream().anyMatch(e->e.min!=first.min||e.max!=first.max))continue;
            applyEta(row,first,"footer");
        }
    }
    private boolean zhengzhouEpacket(Source source) {
        if(CompanyChannelScope.normalize(source.sheet.getSheetName()).equals(CompanyChannelScope.normalize("中邮郑州线下E邮宝")))return true;
        for(int r=0;r<=source.lastContentRow;r++) {
            if(isPriceHeader(source,r))break;
            for(var text:source.rowTexts(r))if(CompanyChannelScope.normalize(text).equals(CompanyChannelScope.normalize("中邮郑州线下E邮宝")))return true;
        }
        return false;
    }
    private String zhengzhouProductCode(Source source) {
        var codes=titleProductCodes(source,"燕文");
        return codes.size()==1?codes.iterator().next():"";
    }
    private Set<String> titleProductCodes(Source source,String provider) {
        var codes=new LinkedHashSet<String>();
        for(int r=0;r<=source.lastContentRow;r++) {
            if(detect(source,r,provider)!=null)break;
            for(int c=0;c<source.width(r);c++) {
                var text=source.text(r,c).trim();
                var inline=Pattern.compile("^(?:产品(?:编号|代码|号)|渠道代码)\\s*[:：]\\s*([A-Za-z0-9_-]+)(?:\\s.*)?$",Pattern.DOTALL).matcher(text);
                if(inline.matches())codes.add(inline.group(1));
                else if(clean(text).matches("(?:产品(?:编号|代码|号)|渠道代码)[:：]?")) {
                    var adjacent=source.text(r,c+1).trim();
                    if(adjacent.matches("[A-Za-z0-9_-]+"))codes.add(adjacent);
                }
            }
        }
        return codes;
    }
    private boolean rongdingPriceRowEvidence(Source source,int row,Columns columns) {
        if(columns.channel<0||columns.code<0)return false;
        var name=source.cell(row,columns.channel);var code=source.cell(row,columns.code);
        // Footer notes may span the entire former table. Resolved merged values alone
        // cannot prove that those identity/price columns still contain a price row.
        if(name!=null&&name==code)return false;
        boolean identityCell=name!=null&&name.getColumnIndex()==columns.channel
                ||code!=null&&code.getColumnIndex()==columns.code;
        if(!identityCell)return false;
        for(int column:new int[]{columns.rate,columns.fee}) {
            var price=source.cell(row,column);
            if(price!=null&&price.getColumnIndex()==column&&price!=name&&price!=code
                    &&!source.parsingText(price).isBlank())return true;
        }
        return false;
    }

    private boolean referenceSection(Source source,int row) {
        // Only a section heading in the first populated cell ends a table. A price-row
        // remark containing these words must never hide that row or subsequent prices.
        var texts=source.rowTexts(row).stream().filter(t->!t.isBlank()).toList();
        if(texts.stream().skip(1).anyMatch(t->t.matches("-?[0-9]+(?:\\.[0-9]+)?")||looksRange(t)))return false;
        return texts.stream().findFirst()
                .map(LogisticsSourceParser::clean)
                .map(t->t.matches("(?:价格使用说明|报价使用说明|国家维度具体要求|注意事项说明如下|客户须知|注意事项)[:：]?"))
                .orElse(false);
    }
    private YanwenEtaExtractor yanwenEtaExtractor(Source source) {
        var index=new YanwenEtaExtractor();
        for(int header=0;header<=source.lastContentRow;header++) {
            int code=-1,eta=-1;
            for(int c=0;c<source.width(header);c++) {
                var label=clean(source.text(header,c));
                if(label.equalsIgnoreCase("CountryCode"))code=c;
                if(label.contains("参考时效"))eta=c;
            }
            if(code<0||eta<0)continue;
            for(int r=header+1;r<=source.lastContentRow;r++) {
                if(isPriceHeader(source,r))break;
                var rawCode=clean(source.text(r,code)).toUpperCase(Locale.ROOT);
                var rawEta=source.text(r,eta);
                if(!rawCode.matches("[A-Z]{2}(?:-[0-9]+)?")||rawEta.isBlank())continue;
                var parsed=parseEtaCell(rawEta,source.address(r,eta),source.text(header,eta));
                if(parsed==null)index.invalidCountries.add(rawCode);else index.put(index.countries,index.conflictingCountries,rawCode,parsed);
            }
        }
        if(source.sheet.getSheetName().trim().equals("中邮上海线下E邮宝")||zhengzhouEpacket(source))for(int r=0;r<=source.lastContentRow;r++)for(int c=0;c<source.width(r);c++) {
            var text=source.text(r,c);
            for(var continent:List.of("亚洲","欧洲","南美洲","北美洲","大洋洲","非洲"))if(clean(text).startsWith(continent+"：")||clean(text).startsWith(continent+":")) {
                var parsed=parseEta(text,source.address(r,c));
                if(parsed==null)index.invalidContinents.add(continent);else index.put(index.continents,index.conflictingContinents,continent,parsed);
            }
        }
        return index;
    }
    private boolean isPriceHeader(Source source,int row) {
        var labels=source.rowTexts(row).stream().map(LogisticsSourceParser::clean).filter(v->v.length()<40).toList();
        boolean weight=labels.stream().anyMatch(v->v.contains("重量段")||v.contains("重量区间")||v.contains("计费重量限制"));
        boolean price=labels.stream().anyMatch(v->(v.contains("运费")||v.contains("公斤重"))&&(v.toUpperCase(Locale.ROOT).contains("KG")||v.equals("运费单价")));
        return weight&&price;
    }
    private EtaReference parseEta(String text,String cell) {
        var matcher=ETA_RANGE.matcher(text);EtaReference found=null;
        while(matcher.find()) {
            int min=Integer.parseInt(matcher.group(1)),max=Integer.parseInt(matcher.group(2));
            if(min<=0||max<min)return null;
            var next=new EtaReference(min,max,text,cell);
            if(found!=null&&(found.min!=next.min||found.max!=next.max))return null;
            found=next;
        }
        return found;
    }
    private EtaReference parseEtaCell(String text,String cell,String header) {
        // Match the complete cell, never the first two numbers from a date, hours,
        // alternative promises or tracking/upload time. Double hyphens occur in Wanbang.
        var match=ETA_CELL.matcher(text.trim());
        if(!match.matches())return null;
        if(match.group(3)==null&&!header.matches("(?is).*(?:工作日|自然日|天|[（(/]日[)）]?|\\bday[s]?\\b).*"))return null;
        int min=Integer.parseInt(match.group(1)),max=match.group(2)==null?min:Integer.parseInt(match.group(2));
        return min>0&&max>=min?new EtaReference(min,max,text,cell):null;
    }
    private void readRowEta(ObjectNode row,ObjectNode target,Source source,int r,Columns columns) {
        if(columns.eta<0)return;
        var text=source.rawText(r,columns.eta);if(text.isBlank()||text.trim().equals("/"))return;
        var cell=source.address(r,columns.eta);var eta=parseEtaCell(text,cell,source.text(columns.headerRow,columns.eta));
        if(eta!=null)applyEta(row,eta,"row");
        else {
            row.put("sourceEtaStatus","invalid").put("sourceEtaCell",cell).put("sourceEtaText",text);
            issue(target,r+1,"参考时效","时效单位或范围不明确，保留原文待核对："+text,"warning");
        }
    }
    private static void applyEta(ObjectNode row,EtaReference eta,String scope) {
        row.put("etaMinDays",eta.min).put("etaMaxDays",eta.max).put("etaSource",scope.equals("row")?"source-row":"reference-"+scope)
                .put("sourceEtaScope",scope).put("sourceEtaCell",eta.cell).put("sourceEtaText",eta.text);
    }
    private record EtaReference(int min,int max,String text,String cell){}
    private final class YanwenEtaExtractor {
        final Map<String,EtaReference> countries=new HashMap<>(),continents=new HashMap<>();
        final Set<String> conflictingCountries=new HashSet<>(),conflictingContinents=new HashSet<>(),invalidCountries=new HashSet<>(),invalidContinents=new HashSet<>(),reported=new HashSet<>();
        void put(Map<String,EtaReference> values,Set<String> conflicts,String key,EtaReference value) {
            if(conflicts.contains(key))return;var previous=values.get(key);
            if(previous==null)values.put(key,value);else if(previous.min!=value.min||previous.max!=value.max){values.remove(key);conflicts.add(key);}
        }
        void apply(ObjectNode row,ObjectNode channel,int sourceRow,String sourceContinent) {
            if(row.path("sourceEtaStatus").asText().equals("invalid"))return;
            int existingMin=row.path("etaMinDays").asInt(),existingMax=row.path("etaMaxDays").asInt();
            if(existingMin>0&&existingMax>=existingMin)return;
            if(existingMin>0||existingMax>0){issue(channel,sourceRow,"参考时效","燕文价格行时效不完整，禁止使用参考表覆盖","error");return;}
            var raw=clean(row.path("sourceCountryCode").asText()).toUpperCase(Locale.ROOT);
            var normalized=clean(row.path("countryCode").asText()).toUpperCase(Locale.ROOT);
            var keys=new LinkedHashSet<String>();if(!raw.isBlank()){keys.add(raw);keys.add(raw.replaceFirst("-[0-9]+$",""));}if(!normalized.isBlank())keys.add(normalized);
            for(var key:keys) {
                if(conflictingCountries.contains(key)){report(channel,sourceRow,"country:"+key,"同一国家简码存在相互冲突的参考时效："+key);return;}
                if(invalidCountries.contains(key)){report(channel,sourceRow,"country-invalid:"+key,"国家参考时效不是明确的起止天数："+key);return;}
                var value=countries.get(key);if(value!=null){applyEta(row,value,"country");return;}
            }
            var continent=sourceContinent.trim();if(continent.equals("亚洲（中东）")||continent.equals("亚洲(中东)"))continent="亚洲";
            if(!continent.isBlank()) {
                if(conflictingContinents.contains(continent)){report(channel,sourceRow,"continent:"+continent,"同一大洲存在相互冲突的参考时效："+continent);return;}
                if(invalidContinents.contains(continent)){report(channel,sourceRow,"continent-invalid:"+continent,"大洲参考时效不是明确的起止天数："+continent);return;}
                var value=continents.get(continent);if(value!=null)applyEta(row,value,"continent");
            }
        }
        void report(ObjectNode channel,int row,String key,String message){if(reported.add(key))issue(channel,row,"参考时效",message,"error");}
    }
    private void applyMinimumWeights(Source source,Map<String,ObjectNode> channels) {
        var notes=new StringBuilder();var cells=new LinkedHashSet<String>();
        boolean sf=channels.values().stream().anyMatch(c->c.path("providerName").asText().equals("顺丰"));
        var scopedNotes=new HashMap<String,StringBuilder>();var scopedCells=new HashMap<String,Set<String>>();
        for(var sheetRow:source.sheet) {
            if(source.parsedRows.contains(sheetRow.getRowNum())||source.auxiliaryRows.containsKey(sheetRow.getRowNum())||source.exampleRows.contains(sheetRow.getRowNum()))continue;
            for(var cell:sheetRow) {
                var text=source.parsingText(cell);
                if(text.matches("(?s).*(起重|最[小低](?:计费)?重|起收|单票计费.{0,10}[gG克].?起|最低.{0,10}[gG克].?计费|不足.{0,15}按|首重.{0,10}[gG克]).*")) {
                    // SF's footer is a country/rule table, not a sheet-wide minimum.
                    if(sf&&cell.getColumnIndex()==2) {
                        var countryText=source.text(sheetRow.getRowNum(),1);
                        for(var country:COUNTRIES.entrySet())if(countryText.contains(country.getKey())) {
                            scopedNotes.computeIfAbsent(country.getValue(),k->new StringBuilder()).append(text).append('\n');
                            scopedCells.computeIfAbsent(country.getValue(),k->new LinkedHashSet<>()).add(cell.getAddress().formatAsString());
                        }
                    }
                    notes.append(text).append('\n');cells.add(cell.getAddress().formatAsString());
                }
            }
        }
        for(var channel:channels.values())for(var value:channel.path("rows")) {
            var row=(ObjectNode)value;
            if(row.path("sourceMinimumWeightKind").asText().equals("blank-column")) {
                ObjectNode preceding=null;
                for(var candidate:channel.path("rows"))if(candidate.path("sourceMinimumWeightKind").asText().equals("column")&&scope(candidate).equals(scope(row))
                        &&candidate.path("sourceRow").asInt()<row.path("sourceRow").asInt()&&candidate.path("weightFromKg").asDouble()<row.path("weightFromKg").asDouble()
                        &&candidate.path("minChargeWeightKg").asDouble()<=row.path("weightFromKg").asDouble()
                        &&(preceding==null||candidate.path("sourceRow").asInt()>preceding.path("sourceRow").asInt()))preceding=(ObjectNode)candidate;
                if(preceding!=null) {
                    row.set("minChargeWeightKg",preceding.path("minChargeWeightKg").deepCopy());
                    row.put("sourceMinimumWeightKind","column-inherited").put("sourceMinimumWeightCell",preceding.path("sourceMinimumWeightCell").asText()).put("sourceMinimumWeightText",preceding.path("sourceMinimumWeightText").asText());
                }
            }
            if(sf) {
                var country=row.path("countryCode").asText();
                var countryNotes=scopedNotes.getOrDefault(country,new StringBuilder()).toString();
                var countryCells=String.join(",",scopedCells.getOrDefault(country,Set.of()));
                if(SfWeightBandRules.hasScopedBands(countryNotes)&&SfWeightBandRules.apply(row,countryNotes,countryCells))continue;
                // Generic notes contain a flattened copy of all countries' footer rules.
                LogisticsMinimumWeight.applyNotes(row,row.path("notes").asText().split("\\[表级规则\\]",2)[0],"");
                LogisticsMinimumWeight.applyNotes(row,countryNotes,countryCells);
                continue;
            }
            String rowNotes = row.path("notes").asText();
            if ("花海".equals(channel.path("providerName").asText())
                    && "HH全球专线-敏感货".equals(channel.path("channelName").asText())
                    && "8361".equals(row.path("sourceProductCode").asText())) {
                // Excel may use non-breaking spaces in either the common rule or the restriction.
                rowNotes = rowNotes.replaceAll("\\p{Zs}", " ");
                if (HUAHAI_CONFIRMED_UNMARKED_COUNTRIES.contains(row.path("sourceCountry").asText())
                        && HUAHAI_MARKED_WEIGHT_CLAUSE.matcher(rowNotes).find()
                        && !hasSeparateWeightMark(rowNotes)
                        && row.path("rawValues").valueStream().noneMatch(cell -> hasSeparateWeightMark(cell.asText()))) {
                    // Keep the original note as evidence. Only ignore the conditional clause for unmarked routes.
                    rowNotes = HUAHAI_MARKED_WEIGHT_CLAUSE.matcher(rowNotes).replaceAll("");
                }
            }
            LogisticsMinimumWeight.applyNotes(row,rowNotes,"");
            if(row.path("minChargeWeightKg").asDouble()==0&&(!row.has("sourceMinimumWeightKind")||row.path("sourceMinimumWeightKind").asText().equals("blank-column")))
                LogisticsMinimumWeight.applyNotes(row,notes.toString(),String.join(",",cells));
            if(row.path("sourceMinimumWeightKind").asText().equals("note")&&row.path("sourceMinimumWeightCell").asText().isBlank()) {
                var footer=LogisticsMinimumWeight.fromNotes(notes.toString(),row.path("countryCode").asText());
                if(!footer.conflict()&&footer.kg()!=null&&footer.kg().compareTo(row.path("minChargeWeightKg").decimalValue())==0)row.put("sourceMinimumWeightCell",String.join(",",cells));
            }
        }
    }

    static Map<String,String> minimumWeightCountries(){return COUNTRIES;}

    private static final Map<String,Set<String>> HUAHAI_50G_DESTINATIONS = Map.of(
            "8361", Set.of("BY","CL","DE","DK","ES","FI","FR","IT","NL","SE"),
            "7621", Set.of("CZ","DE","DK","ES","FI","FR","IT","NL","SE"));
    private static final String HUAHAI_LIGHT_PARCEL =
            "(?:(?:不足|低于|小于|少于|未满|<|＜)\\s*\\d+(?:\\.\\d+)?\\s*(?:kg|g|公斤|克)|\\d+(?:\\.\\d+)?\\s*(?:kg|g|公斤|克)\\s*以下)";
    private static final String HUAHAI_REFUSAL = "(?:不收|不接|拒收|不予|不发|不承运|不寄|禁收)";
    private static final Pattern HUAHAI_COLLECTION_LIMIT = Pattern.compile(
            "(?i)无起重|不设起重|不限起重|按实重计费|最低收寄|最低收件|起寄重量|起收重量|"
            + HUAHAI_LIGHT_PARCEL + "[^。；\\n]{0,12}" + HUAHAI_REFUSAL + "|"
            + HUAHAI_REFUSAL + "[^。；\\n]{0,12}" + HUAHAI_LIGHT_PARCEL);

    // A confirmed billing floor for these products only. A source minimum (including zero)
    // or a restriction takes precedence over this fallback, even when a sheet is reordered.
    private static void huahaiConfirmedMinimum(ObjectNode channel, ObjectNode row) {
        if (!"花海".equals(channel.path("providerName").asText())) return;
        String product=row.path("sourceProductCode").asText();
        String country=row.path("countryCode").asText();
        if (!HUAHAI_50G_DESTINATIONS.getOrDefault(product,Set.of()).contains(country)) return;
        String name="8361".equals(product) ? "HH全球专线-敏感货" : "HH全球专线-特货";
        String zone=row.path("zoneName").asText();
        if (!name.equals(channel.path("channelName").asText()) || !"per-kg".equals(row.path("pricingModel").asText())
                || !row.path("originRegion").asText().isBlank()
                || !(zone.isBlank() || ("CZ".equals(country) && "共和国".equals(zone)))
                || row.path("weightFromKg").asDouble()!=0.05 || !row.path("weightFromInclusive").asBoolean()
                || row.path("weightToKg").asDouble()<=0.05 || row.path("startWeightKg").asDouble()!=0
                || row.path("minChargeWeightKg").asDouble()!=0 || row.has("sourceMinimumWeightKind")
                || row.path("blockingReason").asText().contains("最低计费重量")
                || row.path("pendingReason").asText().contains("最低计费重量")) return;
        String notes=row.path("notes").asText().replaceAll("\\p{Zs}"," ");
        if (HUAHAI_COLLECTION_LIMIT.matcher(notes).find() || HUAHAI_WEIGHT_MARK.matcher(notes).find()) return;
        row.put("minChargeWeightKg",new BigDecimal("0.05"))
                .put("sourceMinimumWeightKind","confirmed-lower-bound")
                .put("sourceMinimumWeightText","用户确认：花海"+product+"首档50g起重，不足50g按50g计费");
    }

    // Match the confirmed pair after selection of the effective price columns and sorting by route.
    private static boolean austriaSensitiveGap(ObjectNode channel, JsonNode prev, JsonNode row) {
        if (!"顺丰".equals(channel.path("providerName").asText())
                || !"敏货电商专递".equals(channel.path("channelName").asText())
                || !"AT".equals(row.path("countryCode").asText())
                || !row.path("zoneName").asText().isBlank()
                || !row.path("originRegion").asText().isBlank()
                || prev.path("weightFromKg").asDouble()!=0.501 || prev.path("weightToKg").asDouble()!=2
                || row.path("weightFromKg").asDouble()!=5.001 || row.path("weightToKg").asDouble()!=30
                || prev.path("sourceRow").asInt()+1!=row.path("sourceRow").asInt()) return false;
        for (var band:List.of(prev,row)) {
            if (!"敏货电商专递".equals(band.path("sourceSheet").asText().trim())
                    || !"per-kg".equals(band.path("pricingModel").asText())
                    || !band.path("weightFromInclusive").asBoolean() || !band.path("weightToInclusive").asBoolean()
                    || band.path("pricePerKg").asDouble()<=0 || !band.has("registrationFee")) return false;
        }
        for (var field:List.of("pricePerKg","registrationFee","minChargeWeightKg","billingStepKg","startWeightKg"))
            if (prev.path(field).asDouble()!=row.path(field).asDouble()) return false;
        return prev.path("billingStepBands").equals(row.path("billingStepBands"));
    }

    // Only the first band in each country/zone/origin may include the rounded-up minimum.
    private static void standardJitongMinimum(ObjectNode channel, ObjectNode row, double from) {
        if (!"极通环球".equals(channel.path("providerName").asText())
                || !"per-kg".equals(row.path("pricingModel").asText()) || from<=0
                || !Set.of("极通环球专线-标准定制敏感","极通环球专线-标准定制特货")
                    .contains(channel.path("channelName").asText())) return;
        var raw=row.path("sourceWeightRange").asText();
        var first=Pattern.compile("(?i)[(（]\\s*首重\\s*(\\d+(?:\\.\\d+)?)\\s*(KG|G|公斤|克)\\s*[)）]\\s*$").matcher(raw);
        if (first.find()) {
            double kg=new BigDecimal(first.group(1)).movePointLeft(
                    first.group(2).matches("(?i)G|克") ? 3 : 0).doubleValue();
            if (kg!=from) return;
            row.put("minChargeWeightKg",kg).put("sourceMinimumWeightKind","note")
                    .put("sourceMinimumWeightText",first.group().trim());
        } else if (from==0.1 && "IL".equals(row.path("countryCode").asText())
                && row.path("zoneName").asText().isBlank() && row.path("minChargeWeightKg").asDouble()==0.05
                && "note".equals(row.path("sourceMinimumWeightKind").asText()) && !raw.contains("首重")) {
            row.put("minChargeWeightKg",from).put("sourceMinimumWeightKind","confirmed-lower-bound")
                    .put("sourceMinimumWeightText","用户确认：以色列标准定制敏感、特货按100g起重，不足补到100g");
        }
        if (from==row.path("minChargeWeightKg").asDouble() && !row.path("weightFromInclusive").asBoolean()
                && Set.of("note","column","column-inherited","confirmed-lower-bound")
                    .contains(row.path("sourceMinimumWeightKind").asText())) {
            row.put("weightFromInclusive",true).put("normalizationNote","极通标准定制首档包含最低计费重，不足按起重计费，保留原重量表达式");
        }
    }

    private void finish(ObjectNode channel,String provider) {
        if(channel.path("providerName").asText().isBlank())issue(channel,0,"物流商","价格结构已识别，但物流商名称未识别，请确认来源后再导入","error");
        if(!channel.has("templateStatus"))channel.put("templateStatus","known");
        var rows=(ArrayNode)channel.path("rows"); var previous=new HashMap<String,ObjectNode>(); var seen=new HashSet<String>();
        var sorted=new ArrayList<JsonNode>();rows.forEach(sorted::add);
        sorted.sort(Comparator.comparing(LogisticsSourceParser::scope).thenComparingDouble(r->r.path("weightFromKg").asDouble()).thenComparingDouble(r->r.path("weightToKg").asDouble()));
        rows.removeAll();sorted.forEach(rows::add);
        for(var item:rows) {
            var row=(ObjectNode)item;
            for(var field:List.of("notes","originRegion","pendingReason","blockingReason","reviewWarning","sourceProductCode","sourceFeeLabel","sourceOriginRegion","etaSource"))if(!row.has(field))row.put(field,"");
            // Standard cells are trimmed on import; normalize outer whitespace before hashing too.
            row.put("notes",row.path("notes").asText().trim());
            for(var field:List.of("billingStepKg","linehaulPerKg"))if(!row.has(field))row.put(field,0);
            for(int column=0;column<LogisticsWorkbookService.KEYS.length;column++) {
                var field=LogisticsWorkbookService.KEYS[column];
                if(row.has(field))continue;
                if(Set.of(0,1,4,5,28,32,33,34,35,36).contains(column))row.put(field,"");
                else if(Set.of(29,30,31,37).contains(column))row.put(field,column==29);
                else row.put(field,0);
            }
            var group=scope(row);
            var prev=previous.get(group); double from=row.path("weightFromKg").asDouble(),to=row.path("weightToKg").asDouble();
            if(prev!=null) {
                var end=prev.path("weightToKg").asDouble();
                if (austriaSensitiveGap(channel,prev,row)) {
                    from=2.001;
                    row.put("weightFromKg",new BigDecimal("2.001"))
                            .put("sourceWeightCorrectionRule","sf-sensitive-austria-matching-bands")
                            .put("normalizationNote","用户确认：奥地利敏货相邻同价档 0.501-2 和 5.001-30 kg，后档从 2.001 kg 起，原表内容保留");
                }
                if(provider.equals("云速递")&&row.path("countryCode").asText().equals("US")&&row.path("zoneName").asText().isBlank()) {
                    String channelName=channel.path("channelName").asText();
                    boolean confirmed=(channelName.equals("全球专线带电")&&from==2&&to==30&&end==5)
                            ||(channelName.equals("全球专线敏感")&&from==0.2&&to==0.45&&end==0.3);
                    if(confirmed){row.put("weightFromKg",end).put("weightFromInclusive",false).put("normalizationNote","用户确认：修正美国重叠档位下限，保持左开右闭");from=end;}
                }
                if(Math.abs(from-end)<1e-8 && row.path("weightFromInclusive").asBoolean())row.put("weightFromInclusive",false);
                if((provider.equals("花海")||(provider.equals("顺丰")&&channel.path("channelName").asText().equals("国际电商专递-CD"))) && Math.abs(from-end-0.01)<1e-8) {
                    row.put("weightFromKg",BigDecimal.valueOf(end).add(new BigDecimal("0.001"))).put("weightFromInclusive",true)
                            .put("normalizationNote","按用户确认：上一档上限+1g，原始范围保留");from=end+0.001;
                }
                if(from<end-1e-8)issue(channel,row.path("sourceRow").asInt(),"重量段","同一国家/分区/发货区域存在重叠档位","error");
                if(from>end+0.00100001)issue(channel,row.path("sourceRow").asInt(),"重量段","原表重量区间不连续，缺口内不报价","warning");
            }
            if (prev==null) {
                standardJitongMinimum(channel,row,from);
                huahaiConfirmedMinimum(channel,row);
            }
            previous.put(group,row);
            if(JitongPureBatteryRules.channel(channel)&&prev==null&&row.path("countryCode").asText().equals("IL")) {
                row.put("minChargeWeightKg",from).put("weightFromInclusive",true)
                    .put("sourceMinimumWeightKind","confirmed-lower-bound")
                    .put("sourceMinimumWeightText","用户确认：以色列以原表首档下限为起重，不足补重；本表100g")
                    .put("normalizationNote","用户确认以色列100g起重，不足补到100g，首档包含起重");
            }
            if((JitongPureBatteryRules.channel(channel)||JitongCustomRules.channel(channel))&&prev==null&&row.path("minChargeWeightKg").asDouble()>0
                    &&Double.compare(from,row.path("minChargeWeightKg").asDouble())==0&&!row.path("weightFromInclusive").asBoolean()) {
                row.put("weightFromInclusive",true).put("normalizationNote","按原表最低计费重量补重后，首档包含该起重；原重量表达式保留");
            }
            boolean minimumRequired=JitongPureBatteryRules.channel(channel)||JitongCustomRules.channel(channel)||(provider.equals("通邮")&&channel.path("channelName").asText().equals("标准挂号类-敏感"))
                ||(provider.equals("燕文")&&YanwenWanbangAdditionalRules.named(provider,channel.path("channelName").asText())!=null);
            if(minimumRequired&&row.path("minChargeWeightKg").asDouble()==0
                    &&!Set.of("note","column","column-inherited","confirmed-lower-bound").contains(row.path("sourceMinimumWeightKind").asText()))
                issue(channel,row.path("sourceRow").asInt(),"最低计费重量","原表缺少明确的起重依据，禁止默认零起重","error");
            if(provider.equals(SunyouSourceRules.PROVIDER)&&!row.has("sourceMinimumWeightKind"))
                row.put("minChargeWeightKg",0).put("sourceMinimumWeightKind","user-confirmed")
                    .put("sourceMinimumWeightText","2026-09-22 用户确认：顺友这三个渠道起重是0；新原表如有明确起重，以新原表为准");
            if(!supportedCountryCode(row.path("countryCode").asText())||row.path("areaName").asText().isBlank())issue(channel,row.path("sourceRow").asInt(),"国家","国家不能准确识别","error");
            if(to<=from)issue(channel,row.path("sourceRow").asInt(),"重量段","重量上下限不合法","error");
            if(!(row.path("pricePerKg").asDouble()>0||row.path("firstWeightPrice").asDouble()>0||row.path("intervalPrice").asDouble()>0))issue(channel,row.path("sourceRow").asInt(),"价格","缺少有效计费价格","error");
            var model=row.path("pricingModel").asText();
            if(!Set.of("per-kg","first-next",SfPhilippinesTariff.MODEL,LogisticsPiecePricing.MODEL,LogisticsGramPricing.MODEL,LogisticsGramPricing.CEIL_CNY_MODEL).contains(model))pending(row,model.equals("interval")?"区间价计费方式暂不支持":"计费方式未适配");
            int primaryPrices=(row.path("pricePerKg").asDouble()>0?1:0)+(row.path("firstWeightPrice").asDouble()>0?1:0)+(row.path("intervalPrice").asDouble()>0?1:0);
            if(primaryPrices>1)issue(channel,row.path("sourceRow").asInt(),"计费方式","多个基础计费价格同时非零，需要明确叠加或互斥规则","error");
            if(model.equals("first-next")&&(row.path("firstWeightKg").asDouble()<=0||row.path("firstWeightPrice").asDouble()<=0||(to>row.path("firstWeightKg").asDouble()&&row.path("nextWeightKg").asDouble()<=0)))
                issue(channel,row.path("sourceRow").asInt(),"首续重","首重及续重参数不完整","error");
            if((model.equals("per-kg")||LogisticsGramPricing.applies(row))&&row.path("pricePerKg").asDouble()<=0)
                issue(channel,row.path("sourceRow").asInt(),"计费方式","计费方式与基础价格字段不一致","error");
            if(!row.path("currency").asText("CNY").equals("CNY"))pending(row,"非人民币计价需要币种适配");
            if(row.path("surcharge").asDouble()>0)pending(row,"附加费需要明确计费适用规则");
            if(row.path("fuelSurchargeRate").asDouble()>0)pending(row,"燃油附加费率尚未接入自动计费");
            if(!row.path("pricingModel").asText().equals("first-next") && !LogisticsStepPricing.supported(row))issue(channel,row.path("sourceRow").asInt(),"计费进位","计费进位参数无效","error");
            if(row.path("notes").asText().matches("(?s).*(免泡|半泡|倍|附加费|燃油|干线费|起重|最低|起收).*"))pending(row,"行级价格条件需适配核对");
            else if(!row.path("notes").asText().isBlank())warn(row,"原表普通尺寸、邮编或说明需要人工复核");
            if(row.path("linehaulPerKg").asDouble()>0)pending(row,"干线费需要明确计费叠加规则");
            for(var unsupported:List.of("minLengthCm","maxLengthCm","minWidthCm","maxWidthCm","minSideAreaCm2","maxSideAreaCm2"))if(row.path(unsupported).asDouble()>0)warn(row,"尺寸准入信息需要人工复核");
            var rounded=LogisticsRoundingNotes.apply(row);
            if(rounded.has("billingStepBands"))row.set("billingStepBands",rounded.path("billingStepBands"));
            var key=LogisticsDatasetService.hash(group+"|"+row.path("weightFromKg").asDouble()+"|"+to+"|"+row.path("weightFromInclusive").asBoolean()+"|"+row.path("weightToInclusive").asBoolean());row.put("rowKey",key);
            if(!seen.add(key))issue(channel,row.path("sourceRow").asInt(),"重量段","重复计费档位","error");
        }
        channel.put("parserVersion",VERSION);
        int errors=0;for(var issue:channel.path("issues"))if(issue.path("level").asText().equals("error"))errors++;
        if(rows.isEmpty()&&errors==0)issue(channel,0,"价格","未提取到价格行","error");
        channel.put("validRows",rows.size());
        LogisticsReadiness.apply(channel,mapper);
    }
    ObjectNode channel(String provider,String name,Map<String,ObjectNode> channels) {
        return channel(provider,name,attribute(name),channels);
    }
    ObjectNode channel(String provider,String name,String attribute,Map<String,ObjectNode> channels) {
        var key=LogisticsDatasetService.normalize(provider)+"|"+LogisticsDatasetService.normalize(name)+"|"+attribute;
        return channels.computeIfAbsent(key,k->{var c=mapper.createObjectNode().put("providerName",provider).put("channelName",name).put("logisticsAttribute",attribute);c.putArray("rows");c.putArray("issues");return c;});
    }
    static String identity(JsonNode channel){return LogisticsDatasetService.normalize(channel.path("providerName").asText())+"|"+LogisticsDatasetService.normalize(channel.path("channelName").asText())+"|"+channel.path("logisticsAttribute").asText();}
    public String businessHash(ArrayNode rows) {
        var normalized=new ArrayList<String>();
        for(var row:rows) {
            var fields=new TreeMap<String,JsonNode>();
            row.properties().forEach(e->{if(!e.getKey().startsWith("source")&&!Set.of("rawValues","notes","normalizationNote","rowKey","routeKey","quoteReady","pendingReason","blockingReason","reviewWarning","etaSource","etaStatus").contains(e.getKey()))fields.put(e.getKey(),e.getValue().isNumber()?mapper.getNodeFactory().numberNode(e.getValue().decimalValue().stripTrailingZeros()):e.getValue());});
            normalized.add(mapper.writeValueAsString(fields));
        }
        Collections.sort(normalized);
        return LogisticsDatasetService.hash(mapper.writeValueAsString(normalized));
    }
    private int sfSensitiveWeightColumn(Source source,int r,String provider,Columns c) {
        // Only the confirmed G/H/I + J/K/L/M layout of this channel is affected.
        if(!provider.equals("顺丰")||!source.sheet.getSheetName().trim().equals("敏货电商专递")
                ||c.rate!=6||c.weight!=8||c.discount!=9||c.settlement!=10
                ||!c.fees.equals(List.of(7,11))
                ||!aliases.matches(provider,"weightRange",clean(source.text(c.headerRow,12))))return c.weight;
        var country=countryCode(source.text(r,c.country));
        if(Set.of("PL","AT").contains(country)&&sfPriceCellBlank(source.cell(r,9))
                &&sfPriceCellBlank(source.cell(r,10)))return c.weight;
        // Do not interpret footer notes as missing latest-price rows.
        if(!supportedCountryCode(country)||!looksRange(source.text(r,8))&&!looksRange(source.text(r,12))
                &&!clean(source.text(r,6)).matches("[0-9]+(?:\\.[0-9]+)?")
                &&!clean(source.text(r,10)).matches("[0-9]+(?:\\.[0-9]+)?"))return c.weight;
        return 12;
    }
    private static BigDecimal sfDiscount(Source source,int r,int col) {
        Cell cell=source.cell(r,col);
        if(cell==null || cell.getCellType()==CellType.FORMULA &&
                (cell.getCellFormula().contains("[") || cell.getCachedFormulaResultType()!=CellType.NUMERIC))
            throw new NumberFormatException();
        String raw=clean(source.text(r,col));
        BigDecimal discount;
        if(cell.getCellType()==CellType.NUMERIC||cell.getCellType()==CellType.FORMULA)
            discount=BigDecimal.valueOf(cell.getNumericCellValue());
        else if(raw.endsWith("%")||raw.endsWith("％"))discount=new BigDecimal(raw.substring(0,raw.length()-1)).movePointLeft(2);
        else if(raw.endsWith("折"))discount=new BigDecimal(raw.substring(0,raw.length()-1)).movePointLeft(1);
        else discount=new BigDecimal(raw);
        if(discount.signum()<=0||discount.compareTo(BigDecimal.ONE)>0)throw new NumberFormatException();
        return discount;
    }

    // A supplied settlement remains authoritative. Audit its arithmetic without replacing it.
    private void checkSfSettlement(ObjectNode row,Source source,int r,Columns columns) {
        if(!row.has("pricePerKg") || row.path("sourceOriginalRate").asText().isBlank())return;
        try {
            var original=new BigDecimal(row.path("sourceOriginalRate").asText().trim());
            var factor=sfDiscount(source,r,columns.discount);
            var expected=original.multiply(factor).stripTrailingZeros();
            var net=row.path("pricePerKg").decimalValue();
            if(original.signum()<=0||net.signum()<=0 || Math.abs((long)expected.scale())>100)throw new NumberFormatException();
            row.put("sourceExpectedRate",expected.toPlainString());
            // Ignore floating-point noise and a legitimate settlement rounded to cents.
            if(expected.subtract(net).abs().compareTo(new BigDecimal("0.00000001"))>0 &&
                    expected.setScale(2,java.math.RoundingMode.HALF_UP).compareTo(net)!=0) {
                row.put("sourceRateWarning","公布价 "+original.toPlainString()+" × "+factor.stripTrailingZeros().toPlainString()+
                        " = "+expected.toPlainString()+"，表内折后价为 "+net.stripTrailingZeros().toPlainString()+" 元/kg");
            }
        } catch(NumberFormatException | ArithmeticException invalid) {
            row.put("sourceRateWarning","公布价或折扣无法核算，请核对原表的折后价");
        }
    }

    private void sfPrice(ObjectNode out,Source source,int r,Columns columns,ObjectNode channel) {
        for(int col:columns.unknownSfSettlement)if(!sfPriceCellBlank(source.cell(r,col))) {
            String label=source.text(columns.headerRow,col);
            issue(channel,r+1,"pricePerKg","顺丰折后/结算价格列未识别："+label+"；禁止回退到原价或原价乘折扣","error");
            out.put("sourceUnrecognizedSettlementCell",source.address(r,col)).put("sourceUnrecognizedSettlementHeader",label);
            pending(out,"顺丰折后/结算价格列未识别");return;
        }
        for(var entry:Map.of("OriginalRate",columns.rate,"Discount",columns.discount,"SettlementRate",columns.settlement).entrySet()) {
            if(entry.getValue()>=0)out.put("source"+entry.getKey(),source.rateEvidence(r,entry.getValue()))
                    .put("source"+entry.getKey()+"Cell",source.address(r,entry.getValue()));
        }
        if(columns.ambiguousSfPrice) {
            issue(channel,r+1,"pricePerKg","顺丰折扣/折后运费列重复，需明确使用哪一列","error");
            pending(out,"顺丰计价列存在歧义");return;
        }
        // A present column is not necessarily populated for every country. Blank discount
        // AND settlement cells explicitly mean no discount; formula/error cells do not.
        boolean settlementPresent=!sfPriceCellBlank(source.cell(r,columns.settlement));
        boolean discountPresent=!sfPriceCellBlank(source.cell(r,columns.discount));
        out.put("sourceDiscountEmpty",!discountPresent).put("sourceSettlementEmpty",!settlementPresent);
        int priceColumn=settlementPresent?columns.settlement:columns.rate;
        numeric(out,"pricePerKg",source,r,priceColumn,channel,false);
        out.put("sourcePricingBasis",settlementPresent?"settlement":discountPresent?"original-times-discount":"original");
        if(settlementPresent && discountPresent)checkSfSettlement(out,source,r,columns);
        if(!settlementPresent && discountPresent) {
            try {
                var discount=sfDiscount(source,r,columns.discount);
                if(out.has("pricePerKg"))out.put("pricePerKg",out.path("pricePerKg").decimalValue().multiply(discount).stripTrailingZeros());
                out.put("sourceDiscountFactor",discount);
            } catch(Exception e) {
                out.remove("pricePerKg");
                issue(channel,r+1,"pricePerKg","顺丰折扣不是明确的有效折扣（须为0到1之间的系数、百分比或几折）","error");
            }
        }
        if(!out.has("pricePerKg")||out.path("pricePerKg").decimalValue().signum()<=0) {
            out.remove("pricePerKg");pending(out,"顺丰有效运费缺失或无效，禁止回退原价或按零计价");
            issue(channel,r+1,"pricePerKg","顺丰有效运费必须大于0","error");
        }
    }
    private void sfRegistrationFee(ObjectNode out,Source source,int r,Columns columns,ObjectNode channel) {
        var evidence=out.putArray("sourceFeeCandidates");
        var labels=new HashSet<String>();
        for(int col:columns.fees) {
            String label=source.text(columns.feeHeaderRow,col),address=source.address(r,col);
            boolean blank=sfPriceCellBlank(source.cell(r,col));
            evidence.addObject().put("cell",address).put("label",label).put("raw",source.text(r,col)).put("blank",blank);
            labels.add(clean(label));
        }
        int original=columns.fees.getFirst(),operation=columns.fees.getLast();
        // Confirmed SF layout: G/H/I are original freight/fee/weight, J/K/L
        // are discount/net freight/operation fee. A populated L remains authoritative.
        boolean pairedLayout=columns.fees.size()==2&&labels.size()==1&&columns.rate>=0
                &&columns.rate<original&&original<columns.weight&&columns.weight<columns.discount
                &&columns.discount<columns.settlement&&columns.settlement<operation;
        if(pairedLayout) {
            boolean blank=sfPriceCellBlank(source.cell(r,operation));
            if(blank&&!out.path("sourcePricingBasis").asText().equals("original")) {
                String reason="顺丰折扣计价行的操作费缺失，禁止回退原价操作费";
                issue(channel,r+1,"registrationFee",reason+"："+source.address(r,operation),"error");pending(out,reason);return;
            }
            int selected=blank?original:operation;
            numeric(out,"registrationFee",source,r,selected,channel,false);
            if(!out.has("registrationFee")) {
                String reason="顺丰操作费缺失或无效，禁止按零计价或回退其他列";
                var issues=(ArrayNode)channel.path("issues");var error=(ObjectNode)issues.get(issues.size()-1);
                error.put("message",reason+"："+source.address(r,selected)+"="+source.text(r,selected));pending(out,reason);return;
            }
            out.put("sourceFeeCell",source.address(r,selected)).put("sourceFeeLabel",source.text(columns.feeHeaderRow,selected))
                    .put("sourceFeeValue",source.text(r,selected)).put("sourceFeeSelection",blank?"original-fee-no-discount":"operation-fee-column");
            return;
        }
        // Unknown duplicate layouts still require agreeing, valid populated values.
        BigDecimal agreed=null;int selected=-1;boolean invalid=false,conflict=false;
        for(int col:columns.fees) {
            String address=source.address(r,col);boolean blank=sfPriceCellBlank(source.cell(r,col));
            if(blank)continue;
            var candidate=mapper.createObjectNode();
            numeric(candidate,"registrationFee",source,r,col,channel,false);
            if(!candidate.has("registrationFee")) {
                invalid=true;
                var issues=(ArrayNode)channel.path("issues");var error=(ObjectNode)issues.get(issues.size()-1);
                error.put("message","顺丰操作费单元格 "+address+"："+error.path("message").asText());
                continue;
            }
            var value=candidate.path("registrationFee").decimalValue();
            if(agreed==null){agreed=value;selected=col;}
            else if(agreed.compareTo(value)!=0)conflict=true;
        }
        String locations=columns.fees.stream().map(col->source.address(r,col)+"="+source.text(r,col)).collect(java.util.stream.Collectors.joining("，"));
        String reason=labels.size()>1?"顺丰每票费列含义不一致，需核对":conflict?"顺丰重复操作费列金额冲突，需核对":invalid?"顺丰操作费含无效数值，禁止回退其他列":agreed==null?"顺丰操作费缺失，禁止按零计价":"";
        if(!reason.isBlank()) {
            if(!invalid||conflict||labels.size()>1)issue(channel,r+1,"registrationFee",reason+"："+locations,"error");
            pending(out,reason);return;
        }
        out.put("registrationFee",agreed).put("sourceFeeCell",source.address(r,selected))
                .put("sourceFeeLabel",source.text(columns.feeHeaderRow,selected))
                .put("sourceFeeValue",source.text(r,selected)).put("sourceFeeSelection","consistent-nonblank-duplicates");
    }
    private static boolean sfPriceCellBlank(Cell cell) {
        return cell==null || cell.getCellType()==CellType.BLANK
                || (cell.getCellType()==CellType.STRING && clean(cell.getStringCellValue()).isBlank());
    }
    private void numeric(ObjectNode out,String key,Source source,int r,int c,ObjectNode channel,boolean blankZero) {
        source.priceCellsParsed++;
        String raw=c<0?"":source.text(r,c);
        if(raw.isBlank()&&blankZero){out.put(key,0);return;}
        try {
            Cell cell=source.cell(r,c);
            if(cell!=null && cell.getCellType()==CellType.FORMULA && (cell.getCellFormula().contains("[")||cell.getCachedFormulaResultType()!=CellType.NUMERIC))throw new NumberFormatException();
            if(cell!=null&&(cell.getCellType()==CellType.NUMERIC||cell.getCellType()==CellType.FORMULA))raw=Double.toString(cell.getNumericCellValue());
            var value=new BigDecimal(raw.replaceAll("(?i)人民币|RMB|CNY|KG|公斤|千克|[¥￥,\\s\\u00a0]", ""));
            if(value.signum()<0)throw new NumberFormatException();
            out.put(key,value.stripTrailingZeros());
        } catch(Exception e){issue(channel,r+1,key,"关键价格/重量不是可靠数字："+raw,"error");}
    }
    private void issue(ObjectNode channel,int row,String field,String message,String level){((ArrayNode)channel.path("issues")).addObject().put("row",row).put("field",field).put("message",message).put("level",level);}
    private static void pending(ObjectNode row,String reason){LogisticsReadiness.block(row,reason);}
    private static void warn(ObjectNode row,String reason){LogisticsReadiness.warn(row,reason);}
    private static boolean fourPx(String provider){return provider.equals("递四方")||provider.toLowerCase(Locale.ROOT).contains("4px");}
    private static boolean excludeSouthChinaPrice(String provider,String origin){return fourPx(provider)&&origin.contains("华南")&&!origin.contains("华东");}
    private static void applyOriginPolicy(ObjectNode row,String provider,String origin){
        if(fourPx(provider)&&origin.contains("华东")){
            row.put("sourceOriginRegion",origin).put("originRegion","");
            row.put("normalizationNote","按用户确认：递四方统一采用华东起运仓报价");
        } else row.put("sourceOriginRegion",origin).put("originRegion",origin);
    }
    private static String value(Source s,int r,Map<String,Integer> h,String key){return h.containsKey(key)?s.text(r,h.get(key)):"";}
    static String provider(String name){if(name.toLowerCase(Locale.ROOT).contains("4px"))return "递四方";for(var p:PROVIDERS)if(name.contains(p))return p;for(var p:List.of("捷易通达","百洲","巧捷","顺友"))if(name.contains(p))return p;return "";}
    static String attribute(String name){if(name.matches(".*(化妆|彩妆).*"))return "非液体化妆品";if(name.contains("服装"))return "普货";if(name.matches(".*(电|特货).*"))return "带电";if(name.matches(".*(敏|特敏).*"))return "敏感货";return "普货";}
    static String clean(String value){return value.replace("（","(").replace("）",")").replaceAll("[\\s\\u00a0]+","");}
    static boolean flag(String text){return text.matches("(?i)是|true|1|yes");}
    static String defaultText(String value,String fallback){return value.isBlank()?fallback:value;}
    static List<Double> numbers(String text){var m=NUM.matcher(text);var values=new ArrayList<Double>();while(m.find())values.add(Double.parseDouble(m.group()));return values;}
    static double firstNumber(String text,double fallback){var nums=numbers(text);return nums.isEmpty()?fallback:nums.getFirst();}
    static boolean dateMetadata(String value) {
        var text=java.text.Normalizer.normalize(value==null?"":value,java.text.Normalizer.Form.NFKC).trim();
        return DATE_METADATA.matcher(text).matches()||DATE_LABEL.matcher(text).matches();
    }
    static boolean looksRange(String value){return !dateMetadata(value)&&clean(normalizeWeightText(value)).matches("(?i)^(?:[1-9一二三四五六七八九]区\\(.*|[0-9.,]+(?:KG|K|G|克)?[-—–~～<>≤≥＜＞=]+(?:W|重量)?[<≤=]*[0-9.]+.*|(?:W|重量)?(?:<=|<|≤|＜)[0-9.]+(?:KG|K|G|克|公斤|千克)?(?:\\(.*)?)$");}
    public record WeightRange(double from,double to,boolean includeFrom,boolean includeTo){}
    private static String normalizeWeightText(String value) {
        var text=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC);
        var limit=Pattern.compile("(?i)^[0-9.]+KG以内\\(不含[0-9.]+KG[,，]([0-9.]+)KG止\\)$").matcher(clean(text));
        return limit.matches()?"W<="+limit.group(1):text;
    }
    public static WeightRange parseRange(String raw) {
        if(dateMetadata(raw))throw new IllegalArgumentException("日期说明不是重量区间");
        raw=normalizeWeightText(raw);
        var units=clean(raw).toUpperCase(Locale.ROOT).replace("千克","KG").replace("公斤","KG").replace("克","G");
        var endpoints=Pattern.compile("^([0-9.]+)(KG|G)?[-—–~～]([0-9.]+)(KG|G)?$").matcher(units);
        if(endpoints.matches()) {
            String left=endpoints.group(2),right=endpoints.group(4);if(left==null)left=right;if(right==null)right=left;
            double from=Double.parseDouble(endpoints.group(1))/("G".equals(left)?1000:1),to=Double.parseDouble(endpoints.group(3))/("G".equals(right)?1000:1);
            return new WeightRange(from,to,from>0,true);
        }
        var grams=Pattern.compile("^(?:W|重量)?(<=|<|≤|＜)([0-9.]+)G$").matcher(units);
        if(grams.matches())return new WeightRange(0,Double.parseDouble(grams.group(2))/1000,false,Set.of("<=","≤").contains(grams.group(1)));
        var value=units.replace("KG","").replace("＜","<").replace("＞",">").replace("≤","<=").replace("≥",">=").replace("—","-").replace("–","-").replace("～","-").replace("~","-");
        value=value.replaceAll("K$","");
        var upper=Pattern.compile("^(?:W|重量)?(<=|<)([0-9.]+)$").matcher(value);
        if(upper.matches())return new WeightRange(0,Double.parseDouble(upper.group(2)),false,upper.group(1).equals("<="));
        var match=RANGE.matcher(value);
        if(match.matches())return new WeightRange(Double.parseDouble(match.group(1)),Double.parseDouble(match.group(4)),match.group(2).equals("<="),match.group(3).equals("<="));
        if(value.matches("[0-9.]+-[0-9.]+")){var parts=value.split("-");double from=Double.parseDouble(parts[0]);return new WeightRange(from,Double.parseDouble(parts[1]),from>0,true);}
        throw new IllegalArgumentException("无法准确识别重量边界："+raw);
    }
    // Preserve explicit carrier routing codes, including Sunyou's separate Tristan destination.
    private static boolean supportedCountryCode(String code){return Arrays.asList(Locale.getISOCountries()).contains(code)||Set.of("AC","XK","HI","TA").contains(code);}
    static String countryCode(String text){return COUNTRIES.entrySet().stream().filter(e->text.startsWith(e.getKey())).max(Comparator.comparingInt(e->e.getKey().length())).map(Map.Entry::getValue).orElse("");}
    static String countryName(String text){return COUNTRIES.keySet().stream().filter(text::startsWith).max(Comparator.comparingInt(String::length)).orElse(text);}
    static String inferredCountry(String text){var normalized=text.replace("澳洲","澳大利亚");return COUNTRIES.keySet().stream().filter(normalized::contains).max(Comparator.comparingInt(String::length)).orElse("");}
    static String zone(String text){var name=countryName(text);return text.equals(name)?"":text.substring(name.length()).trim();}
    private static String normalizeZone(String value){var v=clean(value).replaceAll("^[/（(]+|[）)]+$","");for(int i=0;i<9;i++)v=v.replace("一二三四五六七八九".substring(i,i+1)+"区",(i+1)+"区");return v.replaceAll("[.、，]","/");}
    private static String scope(JsonNode row){return row.path("countryCode").asText()+"|"+row.path("areaName").asText()+"|"+row.path("zoneName").asText()+"|"+row.path("originRegion").asText();}
    private static Map<String,String> countries(){var m=new HashMap<String,String>();for(var code:Locale.getISOCountries())m.put(new Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.SIMPLIFIED_CHINESE),code);m.put("英国","GB");m.put("韩国","KR");m.put("捷克","CZ");m.put("中国台湾","TW");m.put("台湾","TW");m.put("中国香港","HK");m.put("香港","HK");m.put("俄罗斯","RU");m.put("阿联酋","AE");m.put("土库曼","TM");m.putAll(Map.ofEntries(Map.entry("马其顿","MK"),Map.entry("刚果","CG"),Map.entry("圣基茨","KN"),Map.entry("圣尤斯特歇斯岛","BQ"),Map.entry("圣巴特勒米岛","BL"),Map.entry("塞拉里昂","SL"),Map.entry("安提瓜及巴布达","AG"),Map.entry("布维岛","BV"),Map.entry("瓦利斯群岛和富图纳群岛","WF"),Map.entry("科科斯群岛","CC"),Map.entry("科索沃","XK"),Map.entry("蒙特塞拉岛","MS"),Map.entry("西萨摩亚","WS"),Map.entry("阿森松","AC"),Map.entry("夏威夷","HI")));return m;}
    private static class Columns {
        int headerRow=-1,feeHeaderRow=-1,country=-1,countryCode=-1,continent=-1,channel=-1,code=-1,weight=-1,from=-1,to=-1,rate=-1,fee=-1,settlement=-1,minimum=-1,step=-1,origin=-1,zone=-1,eta=-1,linehaul=-1,firstPrice=-1,nextPrice=-1;
        int discount=-1;boolean ambiguousSfPrice=false;List<Integer> fees=new ArrayList<>(),unknownSfSettlement=new ArrayList<>();
        double firstKg=0.5,nextKg=0.5;boolean boundsInGrams=false;String fixedWeight="";List<Integer> notes=new ArrayList<>();Set<String> blockingFeeHeaders=new LinkedHashSet<>();
    }
    private static boolean hasFirstNextValue(String value) {return !value.isBlank()&&!value.matches("0+(\\.0+)?|[-—/]");}
    private static final class PriceRowLimit extends RuntimeException {
        PriceRowLimit(){super(null,null,false,false);}
    }
    private class Source {
        final Set<Cell> formulaCells;
        final CompanyChannelScope scope;int priceCellsParsed;
        final ArrayNode matches=mapper.createArrayNode();final Set<String> matchKeys=new HashSet<>();boolean ambiguous;
        final Map<String,TitleIdentity> titleIdentities=new HashMap<>();
        final Sheet sheet;final int nonempty;final int lastContentRow;final DataFormatter formatter=new DataFormatter(Locale.ROOT);
        final Set<Integer> parsedRows=new HashSet<>() {
            @Override public boolean add(Integer value) {
                boolean added=super.add(value);
                if(size()>MAX_PRICE_ROWS_PER_SHEET)throw new PriceRowLimit();
                return added;
            }
        };
        final Map<Cell,String> formatted=new IdentityHashMap<>();
        final Map<Cell,String> parsing=new IdentityHashMap<>();
        String pendingExplanation(){
            if(sheet.getSheetName().matches(".*(附加费|增值服务|保价服务|签名服务|云仓).*"))return "服务或附加费用表，需单独核算，不能直接作为公斤运费渠道";
            boolean weight=false,total=false;
            for(int r=0;r<=Math.min(12,lastContentRow);r++)for(var value:rowTexts(r)) {
                var text=clean(value);
                if(text.length()<40&&text.contains("重量"))weight=true;
                if(text.matches(".*运费[(]元[)]"))total=true;
            }
            return weight&&total?"原表按重量点给出整票运费，不能当作每公斤单价；需要明确重量区间和整票计费规则":"未识别出可用的公斤价格结构，请核对该工作表的表头、重量区间及计费方式";
        }
        boolean referenceTable(){
            var name=sheet.getSheetName();
            if(!name.matches("(?i).*(邮编|分区|偏远|国家明细|产品品牌表|包装要求|申报价值注意事项|知识产权网|不合规照片|药事法涉及类目|HPRA要求|规范标准|相关要求|开户申请表).*"))return false;
            for(var row:sheet)for(var cell:row){var text=parsingText(cell);if(text.length()<60&&text.matches("(?is).*(公斤价|运费|首重|续重|RMB/KG|CNY/KG).*"))return false;}
            return true;
        }
        String wholeSheetWeight;
        double wholeSheetMinimum;
        String explicitWholeSheetWeight(){
            if(wholeSheetWeight!=null)return wholeSheetWeight;
            var limits=new HashSet<String>();
            for(var row:sheet)for(var cell:row){var match=Pattern.compile("(?i)^单票不超过([0-9.]+)KG[。.]?$").matcher(parsingText(cell));if(match.matches())limits.add("0-"+match.group(1)+"KG");
                var bounds=Pattern.compile("(?i)^最小计费重量([0-9.]+)kg[，,]最大重量不超过([0-9.]+)kg[；;。.]?$").matcher(parsingText(cell));
                if(bounds.matches()){limits.add("0-"+bounds.group(2)+"KG");wholeSheetMinimum=Double.parseDouble(bounds.group(1));}
            }
            wholeSheetWeight=limits.size()==1?limits.iterator().next():"";return wholeSheetWeight;
        }
        Map<Integer,Integer> attributeColumns;
        final Set<Integer> filteredFirstNextRows=new HashSet<>();
        final Map<Integer,String> filteredOtherRows=new TreeMap<>();
        final Set<Integer> referenceRows=new HashSet<>();
        final Set<Integer> exampleRows=new HashSet<>();
        final Map<Integer,Integer> auxiliaryRows=new HashMap<>();
        final Map<Integer,List<org.apache.poi.ss.util.CellRangeAddress>> merges=new HashMap<>();
        Source(Sheet sheet,CompanyChannelScope scope,Set<Cell> formulaCells){this.sheet=sheet;this.scope=scope;this.formulaCells=formulaCells;formatter.setUseCachedValuesForFormulaCells(true);int count=0,last=0;for(var r:sheet){boolean populated=false;for(var c:r)if(!formatter.formatCellValue(c).isBlank()){count++;populated=true;}if(populated)last=Math.max(last,r.getRowNum());}nonempty=count;lastContentRow=last;
            for(var range:sheet.getMergedRegions())for(int row=range.getFirstRow();row<=Math.min(range.getLastRow(),lastContentRow);row++)merges.computeIfAbsent(row,k->new ArrayList<>()).add(range);
        }
        Cell cell(int r,int c){if(c<0)return null;for(var range:merges.getOrDefault(r,List.of()))if(range.isInRange(r,c)){r=range.getFirstRow();c=range.getFirstColumn();break;}var row=sheet.getRow(r);return row==null?null:row.getCell(c);}
        // Keep formatting for header recognition, but retain numeric values in SF evidence.
        final Map<Cell,String> rateValues=new IdentityHashMap<>();
        String rateEvidence(int r,int c) {
            Cell value=cell(r,c);
            if(value!=null && (value.getCellType()==CellType.NUMERIC ||
                    value.getCellType()==CellType.FORMULA && value.getCachedFormulaResultType()==CellType.NUMERIC
                            && !value.getCellFormula().contains("[")) && !DateUtil.isCellDateFormatted(value)) {
                String exact=BigDecimal.valueOf(value.getNumericCellValue()).stripTrailingZeros().toPlainString();
                rateValues.put(value,exact);
                return exact;
            }
            return text(r,c);
        }
        String numberText(int r,int c){var cell=cell(r,c);if(parsingText(cell).isBlank())return "";return cell!=null&&cell.getCellType()==CellType.NUMERIC?Double.toString(cell.getNumericCellValue()):text(r,c);}
        String parsingText(Cell cell){if(cell==null)return "";return parsing.computeIfAbsent(cell,c->{var value=formatted.computeIfAbsent(c,formatter::formatCellValue).trim();boolean numeric=c.getCellType()==CellType.NUMERIC||(c.getCellType()==CellType.FORMULA&&c.getCachedFormulaResultType()==CellType.NUMERIC);return dateMetadata(value)||(numeric&&DateUtil.isCellDateFormatted(c))?"":value;});}
        String text(int r,int c){return parsingText(cell(r,c));}
        String rawText(int r,int c){var cell=cell(r,c);return cell==null?"":formatted.computeIfAbsent(cell,formatter::formatCellValue).trim();}
        int width(int r){int width=sheet.getRow(r)==null?0:sheet.getRow(r).getLastCellNum();for(var range:merges.getOrDefault(r,List.of()))width=Math.max(width,range.getLastColumn()+1);return width;}
        String address(int r,int c){var cell=cell(r,c);return cell==null?new CellReference(r,c).formatAsString():cell.getAddress().formatAsString();}
        int mergeEndRow(int r,int c){for(var range:merges.getOrDefault(r,List.of()))if(range.isInRange(r,c))return range.getLastRow();return r;}
        List<String> resolvedTexts(int r){var values=new ArrayList<String>();for(int c=0;c<width(r);c++){var value=text(r,c);if(!value.isBlank())values.add(value);}return values;}
        boolean rowEmpty(int r){return rowTexts(r).stream().allMatch(String::isBlank);}
        List<String> rowTexts(int r){var row=sheet.getRow(r);if(row==null)return List.of();var values=new ArrayList<String>();for(var c:row)values.add(parsingText(c));return values;}
        ObjectNode rawRow(int r){var result=mapper.createObjectNode();var row=sheet.getRow(r);if(row!=null)for(var c:row){var v=rateValues.get(c);if(v==null)v=formatted.computeIfAbsent(c,formatter::formatCellValue);if(!v.isBlank())result.put(c.getAddress().formatAsString(),v);}return result;}
        boolean auxiliaryHeading(int r){
            // Fee words in a price row's remarks do not start a new table. Require a
            // standalone title or separate weight/fee column labels, not joined prose.
            var values=rowTexts(r).stream().map(LogisticsSourceParser::clean).filter(t->!t.isBlank()).toList();
            if(values.size()==1&&values.get(0).matches("[^:：;；。0-9]{0,30}重派(?:费用表|收费(?:表|标准)?)[：:]?"))return true;
            boolean weight=values.stream().anyMatch(t->t.matches("(?i)(?:计费)?重量(?:段|区间|范围)?(?:\\((?:kg|g|公斤|克)\\))?"));
            boolean fee=values.stream().anyMatch(t->t.matches("(?:重派费(?:用)?|附加费|操作费)(?:\\([^)]{1,24}\\)|[/／].{1,16})?"));
            return weight&&fee;
        }
        int auxiliaryHeader(int r){
            for(int h=r-1;h>=Math.max(0,r-15);h--){
                if(parsedRows.contains(h))continue;
                var text=String.join("|",rowTexts(h));
                if(auxiliaryHeading(h)) {
                    if(text.matches("(?s).*(运费|首重|结算).*"))return -1;
                    return h;
                }
            }
            return -1;
        }
        ArrayNode raw(){var result=mapper.createArrayNode();for(var r:sheet){var row=rawRow(r.getRowNum());if(!row.isEmpty())result.add(row);}return result;}
    }
}
