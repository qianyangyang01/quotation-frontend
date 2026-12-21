// @vitest-environment happy-dom
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, nextTick, type App } from 'vue'
import PurchasePasteDialog from './PurchasePasteDialog.vue'
import { emptyPurchasePasteRow, UNIFIED_PURCHASE_PASTE_COLUMNS } from '@/data/purchasePaste'
import { SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS, SPECIAL_PURCHASE_PASTE_COLUMNS } from '@/data/purchasePaste'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/services/http', () => ({ request }))
let app: App | undefined
const tick = async () => { await nextTick(); await nextTick(); await nextTick() }
function mount(unified = false) {
  const saved = vi.fn()
  const host = document.createElement('div'); document.body.append(host)
  app = createApp(PurchasePasteDialog, { onSaved: saved, unified }); app.mount(host)
  return saved
}
function button(name: string) { return Array.from(document.querySelectorAll('button')).find(b => b.textContent === name)! }
function cell(row: number, column: number) { return document.querySelector(`[data-cell="${row}:${column}"]`) as HTMLInputElement }
async function paste(rows: string[][], html = '') {
  const event = new Event('paste', { bubbles: true, cancelable: true })
  Object.defineProperty(event, 'clipboardData', { value: { getData: (type: string) => type === 'text/html' ? html : rows.map(r => r.join('\t')).join('\r\n') } })
  cell(0, 0).dispatchEvent(event); await tick()
}
function row(sku = 'P-1', price = '15') { return Object.assign(emptyPurchasePasteRow(), { 3: sku, 12: price }) }
function preview(sku = 'P-1', action = 'update', notices: string[] = []) {
  return { rows: [{ sku, sourceRow: 1, action, expected: { sku, productId: 'product-1', version: 4, updatedAt: '2026-09-24T00:00:00Z' },
    changes: action === 'unchanged' ? [] : [{ field: 'purchasePriceCny', label: '基准采购单价', before: 12, after: 15 }],
    effective: { sku, purchasePriceCny: 15 }, notices }], skipped: [] }
}
afterEach(() => { app?.unmount(); document.body.innerHTML = ''; vi.resetAllMocks(); vi.unstubAllGlobals() })

it.each([false, true])('previews only the three populated fields from a Shimo product hyperlink, unified=%s', async unified => {
  mount(unified)
  const url = 'https://detail.1688.com/offer/777215391731.html'
  const cells = Object.assign(Array<string>(42).fill(''), {
    2: '<a href="https://uploader.shimo.im/f/image.png?accessToken=example">image</a>',
    6: 'ZF2600070', 34: '服装',
    38: '<a href="' + url + '?lang=en&amp;accessToken=example"><span>Women’s Mid-Length Trench Coat - Alibaba</span></a>',
  })
  await paste([], '<table><tr>' + cells.map(value => '<td>' + value + '</td>').join('') + '</tr></table>')
  expect(cell(0, 3).value).toBe('ZF2600070')
  expect(cell(0, unified ? 31 : 27).value).toBe('服装')
  expect(cell(0, unified ? 35 : 31).value).toBe(url)
  expect(document.querySelector('.paste-message')?.textContent).toContain('类别和货源链接1')
  expect(request).not.toHaveBeenCalled()
  request.mockResolvedValueOnce(preview('ZF2600070'))
  button('预览并保存 1 条').click()
  await tick()
  expect(request).toHaveBeenCalledTimes(1)
  expect(JSON.parse(request.mock.calls[0]![1].body)).toEqual([
    { sourceRow: 1, sku: 'ZF2600070', category: '服装', sourceLink1: url },
  ])
})

it('opens ready to paste and previews the reported Shimo row without a layout selector', async () => {
  mount(true)
  expect(document.activeElement).toBe(cell(0,0))
  expect(document.querySelector('select')).toBeNull()
  const source=['','','[图片]','2026.11.14','杨','暂无库存，预计11.16号上架','YT2602031','130','60G（仅供外贸出口销售，禁止国内销售，购买等同默认免责申明','','','','','','1','8','','','','','','','','','6','6','15','否','8','0%','专票13','','','','日用品','有','深圳西之月选品跨境供应链有限公司','','https://detail.1688.com/offer/1098929882459.html','','','','','','']
  await paste([source])
  expect(cell(0,3).value).toBe('YT2602031')
  expect(cell(0,31).value).toBe('日用品')
  expect(cell(0,33).value).toBe('深圳西之月选品跨境供应链有限公司')
  request.mockResolvedValueOnce(preview('YT2602031'))
  button('预览并保存 1 条').click();await tick()
  expect(JSON.parse(request.mock.calls[0]![1].body)).toEqual([{sourceRow:1,quotationDate:'2026-11-14',quotationOwner:'杨',notes:source[5],sku:'YT2602031',weightG:130,size:source[8],minOrderQty:1,purchasePriceCny:8,singleFreightCny:6,freight10Cny:6,freight100Cny:15,freeShipping:'否',taxIncludedPriceCny:8,taxPoint:0,invoiceType:'专票13',category:'日用品',stockStatus:'有货',factoryInfo:source[36],sourceLink1:source[38]}])
  expect(request).toHaveBeenCalledTimes(1)
})

it.each([false,true])('shows and saves the freight-derived flag in the paste grid, unified=%s', async unified => {
  mount(unified)
  const columns=unified ? SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS : SPECIAL_PURCHASE_PASTE_COLUMNS
  const index=(field:string)=>columns.findIndex(c=>c[1]===field)
  for (const [freight,flag,expected] of [[['6','11','56'],'是','否'],[['3','0','0'],'是','否'],[['0','0','0'],'否','是']] as const) {
    const values:Record<string,string>={sku:'AZ2603605',singleFreightCny:freight[0],freight10Cny:freight[1],freight100Cny:freight[2],freeShipping:flag}
    await paste([columns.map(c=>values[c[1]] || '')])
    expect(cell(0,index('freeShipping')).value).toBe(expected)
    request.mockResolvedValueOnce(preview('AZ2603605'))
    button('预览并保存 1 条').click(); await tick()
    const payload=JSON.parse(request.mock.calls.at(-1)![1].body)
    expect(payload[0]).toMatchObject({freeShipping:expected,singleFreightCny:Number(freight[0]),freight10Cny:Number(freight[1]),freight100Cny:Number(freight[2])})
    request.mockResolvedValueOnce({added:[],updated:payload,unchanged:[],skipped:[]})
    button('确认全部保存').click(); await tick()
    expect(JSON.parse(request.mock.calls.at(-1)![1].body).rows).toEqual(payload)
  }
  const values:Record<string,string>={sku:'AZ2603605',singleFreightCny:'3',freight10Cny:'0',freight100Cny:'0'}
  await paste([columns.map(c=>values[c[1]] || '')])
  const freightInput=cell(0,index('singleFreightCny'))
  freightInput.value='0';freightInput.dispatchEvent(new Event('input',{bubbles:true}));await tick()
  expect(cell(0,index('freeShipping')).value).toBe('是')
})

it.each([false, true])('preserves tier 2 and all subsequent columns in the default headerless layout, unified=%s', async unified => {
  mount(unified)
  expect(document.querySelector('select')).toBeNull()
  const columns = unified ? SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS : SPECIAL_PURCHASE_PASTE_COLUMNS
  const values: Record<string, string> = {sku:'TIER-COLUMNS',quotationDate:'2026.11.16',quotationOwner:'周',weightG:'90',minOrderQty:'1',purchasePriceCny:'10',tier2MinQty:'20',tier2PriceCny:'9.5',tier3MinQty:'100',tier3PriceCny:'9',singleFreightCny:'6',freight10Cny:'11',freight100Cny:'56',freeShipping:'否',taxIncludedPriceCny:'10.3',taxPoint:'3%',invoiceType:'普票',specialTaxIncludedPriceCny:'11.3',specialTaxPoint:'13%',specialInvoiceType:'专票',category:'化妆品',stockStatus:'有',factoryInfo:'工厂',sourceLink1:'https://example.com/1',similarSource:'https://example.com/4'}
  if (unified) Object.assign(values,{tier4MinQty:'500',tier4PriceCny:'8',tier5MinQty:'1000',tier5PriceCny:'7'})
  await paste([['','','',...columns.map(c=>values[c[1]] || '')]])
  expect(cell(0,13).value).toBe('20')
  request.mockResolvedValueOnce(preview('TIER-COLUMNS'))
  button('预览并保存 1 条').click(); await tick()
  const payload=JSON.parse(request.mock.calls[0]![1].body)
  expect(payload[0]).toMatchObject({sku:'TIER-COLUMNS',tier2MinQty:20,tier2PriceCny:9.5,tier3MinQty:100,tier3PriceCny:9,singleFreightCny:6,freight10Cny:11,freight100Cny:56,freeShipping:'否',taxIncludedPriceCny:10.3,taxPoint:.03,invoiceType:'普票',specialTaxIncludedPriceCny:11.3,specialTaxPoint:.13,specialInvoiceType:'专票',category:'化妆品',stockStatus:'有货',factoryInfo:'工厂',sourceLink1:'https://example.com/1',similarSource:'https://example.com/4'})
  if (unified) expect(payload[0]).toMatchObject({tier4MinQty:500,tier4PriceCny:8,tier5MinQty:1000,tier5PriceCny:7})
  request.mockResolvedValueOnce({added:[],updated:payload,unchanged:[],skipped:[]})
  button('确认全部保存').click(); await tick()
  expect(JSON.parse(request.mock.calls[1]![1].body).rows).toEqual(payload)
})

it('keeps the reported AZ2603605 row freight, non-free shipping and optional blanks in their original columns', async () => {
  mount(true)
  const input=['','','','2026.11.16','周','暂时现货','AZ2603605','90','','PDRN Pink Vitamin','液体','','','','1','10','','','','','','','','','6','11','56','否','10.3','3%','普票','10','','','化妆品','有','广州市栩来旺信息产业有限公司','','https://detail.1688.com/offer/1060977145108.html','https://detail.1688.com/offer/1061832490737.html','','']
  expect(input).toHaveLength(42)
  await paste([input])
  request.mockResolvedValueOnce(preview('AZ2603605'))
  button('预览并保存 1 条').click(); await tick()
  const payload=JSON.parse(request.mock.calls[0]![1].body)
  expect(payload[0]).toEqual({sourceRow:1,quotationDate:'2026-11-16',quotationOwner:'周',notes:'暂时现货',sku:'AZ2603605',weightG:90,color:'PDRN Pink Vitamin',material:'液体',minOrderQty:1,purchasePriceCny:10,singleFreightCny:6,freight10Cny:11,freight100Cny:56,freeShipping:'否',taxIncludedPriceCny:10.3,taxPoint:.03,invoiceType:'普票',specialTaxIncludedPriceCny:10,category:'化妆品',stockStatus:'有货',factoryInfo:'广州市栩来旺信息产业有限公司',sourceLink1:'https://detail.1688.com/offer/1060977145108.html',sourceLink2:'https://detail.1688.com/offer/1061832490737.html'})
  request.mockResolvedValueOnce({added:[],updated:payload,unchanged:[],skipped:[]})
  button('确认全部保存').click(); await tick()
  expect(JSON.parse(request.mock.calls[1]![1].body).rows).toEqual(payload)
})

it('pastes new invoice columns, previews percentages, confirms exact prices and preserves category', async () => {
  const saved=mount(true)
  const values:Record<string,string>={sku:'INV-NEW',purchasePriceCny:'100',taxIncludedPriceCny:'103',taxPoint:'3%',invoiceType:'普票',specialTaxIncludedPriceCny:'113',specialTaxPoint:'13%',specialInvoiceType:'专票13',category:'服装',sourceLink1:'https://example.com/source'}
  const columns=SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS
  await paste([columns.map(c=>c[0]),columns.map(c=>values[c[1]] || '')])
  expect(cell(0,28).value).toBe('113');expect(cell(0,29).value).toBe('13%');expect(cell(0,31).value).toBe('服装')
  const changes=[{field:'specialTaxPoint',label:'专票点',before:null,after:.13}]
  const response=preview('INV-NEW','create');response.rows[0]!.changes=changes as never
  request.mockResolvedValueOnce(response);button('预览并保存 1 条').click();await tick()
  const payload=JSON.parse(request.mock.calls[0]![1].body)
  expect(payload[0]).toMatchObject({taxIncludedPriceCny:103,taxPoint:.03,specialTaxIncludedPriceCny:113,specialTaxPoint:.13,specialInvoiceType:'专票13',category:'服装'})
  expect(document.querySelector('.paste-preview')?.textContent).toContain('13%')
  request.mockResolvedValueOnce({added:payload,updated:[],unchanged:[],skipped:[]})
  button('确认全部保存').click();await tick()
  expect(JSON.parse(request.mock.calls[1]![1].body).rows).toEqual(payload)
  expect(saved).toHaveBeenCalledWith({added:1,updated:0,unchanged:0,skipped:0})
})

it('previews and confirms the reported five-tier row without its empty trailing links, keeping every monetary field', async () => {
  mount(true)
  const source = ['', '', '', '2026.9.10', '方', '暂时现货，相似款，下单需要跟工厂确定是否现货',
    'HC2601658-1', '1500', '100厘米', '恐龙 ，兔子,小猪', '四面弹力面料+羽绒棉填充',
    '', '', '', '1', '45.6', '', '', '', '', '', '', '', '', '4', '22', '202', '否', '', '0%',
    '普票1', '家居用品', '有', '保定九赞商贸有限公司', '', 'https://detail.1688.com/offer/1048790478494.html']
  await paste([source])
  expect(cell(0, 3).value).toBe('HC2601658-1')
  expect(cell(0, 12).value).toBe('45.6')
  expect(Array.from({ length: 8 }, (_, i) => cell(0, 13 + i).value)).toEqual(Array(8).fill(''))
  expect([21, 22, 23].map(i => cell(0, i).value)).toEqual(['4', '22', '202'])
  const expectedRow = {
    sourceRow: 1, sku: 'HC2601658-1', quotationDate: '2026-09-10', quotationOwner: '方',
    notes: source[5], weightG: 1500, size: '100厘米', color: '恐龙 ，兔子,小猪',
    material: '四面弹力面料+羽绒棉填充', minOrderQty: 1, purchasePriceCny: 45.6,
    singleFreightCny: 4, freight10Cny: 22, freight100Cny: 202, freeShipping: '否', taxPoint: 0,
    invoiceType: '普票1', category: '家居用品', stockStatus: '有货', factoryInfo: '保定九赞商贸有限公司',
    sourceLink1: 'https://detail.1688.com/offer/1048790478494.html',
  }
  const serverPreview = preview('HC2601658-1')
  request.mockResolvedValueOnce(serverPreview)
  button('预览并保存 1 条').click(); await tick()
  expect(request.mock.calls[0]![0]).toBe('/purchase-products/paste/shared/preview')
  expect(JSON.parse(request.mock.calls[0]![1].body)).toEqual([expectedRow])
  request.mockResolvedValueOnce({ added: [], updated: [expectedRow], unchanged: [], skipped: [] })
  button('确认全部保存').click(); await tick()
  expect(request.mock.calls[1]![0]).toBe('/purchase-products/paste/shared/confirm')
  expect(JSON.parse(request.mock.calls[1]![1].body)).toEqual({ rows: [expectedRow], expected: [serverPreview.rows[0]!.expected] })
})

it('previews sparse patches and requires explicit confirmation with the preview version', async () => {
  const saved = mount(); await paste([row()]); request.mockResolvedValueOnce(preview())
  button('预览并保存 1 条').click(); await tick()
  expect(request).toHaveBeenCalledTimes(1)
  expect(request.mock.calls[0]![0]).toBe('/purchase-products/paste/preview')
  expect(JSON.parse(request.mock.calls[0]![1].body)).toEqual([{ sourceRow: 1, sku: 'P-1', purchasePriceCny: 15 }])
  const panel = document.querySelector('[aria-label="采购粘贴变更预览"]')!
  expect(panel.textContent).toContain('12'); expect(panel.textContent).toContain('15')
  expect(panel.textContent).toContain('更新计入修改记录')
  request.mockResolvedValueOnce({ added: [], updated: [{ sku: 'P-1', category: '图书' }], unchanged: [], skipped: [] })
  button('确认全部保存').click(); await tick()
  expect(request.mock.calls[1]![0]).toBe('/purchase-products/paste/confirm')
  expect(JSON.parse(request.mock.calls[1]![1].body).expected).toEqual([preview().rows[0]!.expected])
  expect(saved).toHaveBeenCalledWith({ added: 0, updated: 1, unchanged: 0, skipped: 0 })
  expect(document.querySelector('[role="status"]')!.textContent).toContain('更新1条')
  expect(cell(0, 3).value).toBe('')
})

it('cancel preserves the grid and edits require a fresh preview', async () => {
  mount(); await paste([row()]); request.mockResolvedValueOnce(preview())
  button('预览并保存 1 条').click(); await tick(); button('返回编辑').click(); await tick()
  expect(request).toHaveBeenCalledTimes(1); expect(cell(0, 12).value).toBe('15')
  cell(0, 12).value = '20'; cell(0, 12).dispatchEvent(new Event('input', { bubbles: true })); await tick()
  request.mockResolvedValueOnce(preview()); button('预览并保存 1 条').click(); await tick()
  expect(JSON.parse(request.mock.calls[1]![1].body)[0].purchasePriceCny).toBe(20)
})

it('retains cells on conflict or timeout and never automatically retries confirmation', async () => {
  mount(); await paste([row()])
  for (const error of [new Error('商品已变化'), new DOMException('timeout', 'TimeoutError')]) {
    request.mockResolvedValueOnce(preview()); button('预览并保存 1 条').click(); await tick()
    request.mockRejectedValueOnce(error); button('确认全部保存').click(); await tick()
    expect(cell(0, 12).value).toBe('15')
    expect(document.querySelector('[aria-label="采购粘贴变更预览"]')).toBeNull()
    expect(document.querySelector('[role="status"]')!.textContent).toContain('重新预览')
  }
  expect(request).toHaveBeenCalledTimes(4)
})

it('shows server validation for new rows and sends explicit zero without synthesizing blanks', async () => {
  mount(); const input = row(); await paste([input])
  request.mockRejectedValueOnce(new Error('第1行：请填写票点'))
  button('预览并保存 1 条').click(); await tick()
  expect(document.querySelector('[role="status"]')!.textContent).toContain('请填写票点')
  input[22] = '0%'; input[12] = '0'; await paste([input]); request.mockResolvedValueOnce(preview())
  button('预览并保存 1 条').click(); await tick()
  expect(JSON.parse(request.mock.calls[1]![1].body)[0]).toEqual({ sourceRow: 1, sku: 'P-1', purchasePriceCny: 0, taxPoint: 0 })
})

it('shows legacy final-price notices and unchanged rows without fabricating updates', async () => {
  const saved = mount(); await paste([row()]); request.mockResolvedValueOnce(preview('P-1', 'unchanged', ['最终生效采购单价 12']))
  button('预览并保存 1 条').click(); await tick()
  expect(document.querySelector('.price-notice')!.textContent).toContain('最终生效采购单价 12')
  expect(document.querySelector('.paste-preview')!.textContent).toContain('不重复生成修改记录')
  request.mockResolvedValueOnce({ added: [], updated: [], unchanged: ['P-1'], skipped: [] })
  button('确认全部保存').click(); await tick()
  expect(saved).toHaveBeenCalledWith({ added: 0, updated: 0, unchanged: 1, skipped: 0 })
  expect(button('一键复制SKU和品类').disabled).toBe(true)
})

it('keeps first duplicates, identifies skipped rows and copies confirmed additions and updates only', async () => {
  const writeText = vi.fn().mockResolvedValue(undefined); vi.stubGlobal('navigator', { clipboard: { writeText } })
  mount(); await paste([row('P-NEW'), row('P-OLD'), row('p-new', '99')])
  expect(document.querySelector('.paste-dialog')!.textContent).toContain('第3行 P-NEW')
  request.mockResolvedValueOnce({ rows: [...preview('P-NEW', 'create').rows, ...preview('P-OLD').rows], skipped: [] })
  button('预览并保存 2 条').click(); await tick()
  expect(JSON.parse(request.mock.calls[0]![1].body)).toHaveLength(2)
  request.mockResolvedValueOnce({ added: [{ sku: 'P-NEW', category: '图书' }], updated: [{ sku: 'P-OLD', category: '服装' }], unchanged: [], skipped: [] })
  button('确认全部保存').click(); await tick()
  expect(document.querySelector('[role="status"]')!.textContent).toContain('同批重复跳过1条')
  button('一键复制SKU和品类').click(); await tick()
  expect(writeText).toHaveBeenCalledWith('P-NEW\t图书\nP-OLD\t服装')
  writeText.mockRejectedValueOnce(new Error('denied')); button('一键复制SKU和品类').click(); await tick()
  expect((document.querySelector('textarea') as HTMLTextAreaElement).value).toBe('P-NEW\t图书\nP-OLD\t服装')
})

it('keeps multiline HTML aligned, filters images and rejects jagged clipboard input atomically', async () => {
  mount()
  const rows = [row('QA-1', '41.1'), row('QA-2', '27.5')]
  rows.forEach(r => { r[5] = '页数118\n尺寸253*250'; r[6] = '小熊\n小兔' })
  const html = `<table>${rows.map(r => `<tr><td><img src="x"></td><td></td><td></td>${r.map(c => `<td>${c.replace(/\n/g, '<br>')}</td>`).join('')}</tr>`).join('')}</table>`
  await paste(rows, html)
  expect(cell(1, 12).value).toBe('27.5')
  expect(document.querySelector('[role="status"]')!.textContent).toContain('已过滤前3列')
  await paste([['不可确定', '内容'], ['第二段']])
  expect(document.querySelector('[role="status"]')!.textContent).toContain('本次未写入')
  expect(cell(1, 12).value).toBe('27.5')
  request.mockResolvedValueOnce({ rows: preview('QA-1').rows.concat(preview('QA-2').rows), skipped: [] })
  button('预览并保存 2 条').click(); await tick()
  expect(JSON.parse(request.mock.calls[0]![1].body)[0]).toMatchObject({ sku: 'QA-1', size: '页数118\n尺寸253*250', color: '小熊\n小兔', purchasePriceCny: 41.1 })
})

it('uses the five-tier endpoint and keeps exact values through preview and confirmation', async () => {
  mount(true)
  const input = emptyPurchasePasteRow(UNIFIED_PURCHASE_PASTE_COLUMNS)
  Object.assign(input, {3: 'P-1', 17: '500', 18: '4.25', 19: '1000', 20: '0', 21: '9', 22: '40', 23: '150'})
  await paste([input]); request.mockResolvedValueOnce(preview())
  button('预览并保存 1 条').click(); await tick()
  expect(request.mock.calls[0]![0]).toBe('/purchase-products/paste/shared/preview')
  const payload = JSON.parse(request.mock.calls[0]![1].body)
  expect(payload[0]).toMatchObject({tier4MinQty:500,tier4PriceCny:4.25,tier5MinQty:1000,tier5PriceCny:0,singleFreightCny:9,freight10Cny:40,freight100Cny:150})
  request.mockResolvedValueOnce({added: [], updated: [{sku:'P-1'}], unchanged:[], skipped:[]})
  button('确认全部保存').click(); await tick()
  expect(request.mock.calls[1]![0]).toBe('/purchase-products/paste/shared/confirm')
  expect(JSON.parse(request.mock.calls[1]![1].body).rows).toEqual(payload)
})

it('previews and confirms legacy updates in the unified entry with the original price rules and version', async () => {
  const saved = mount(true)
  const sku = 'FL2600389ZT'
  const input = emptyPurchasePasteRow(UNIFIED_PURCHASE_PASTE_COLUMNS)
  Object.assign(input, { 3: sku, 12: '120' })
  await paste([input])
  const expected = { sku, productId: 'legacy-product-1', version: 7, updatedAt: '2026-10-24T01:02:03Z' }
  const effective = { sku, dataSource: 'legacy_2026', legacyPriceMode: 'auto_tax',
    sourceQuotedPriceCny: 120, purchasePriceCny: 132, taxIncludedPriceCny: 132, taxPoint: .1 }
  const notices = ['2026旧数据沿用原资料类型和价格规则；本次仅更新已填写字段，不自动切换FOB来源',
    '未税采购单价 120 ×（1＋票点 0.1）＝含票价 132']
  request.mockResolvedValueOnce({ rows: [{ sku, sourceRow: 1, action: 'update', expected, effective, notices,
    changes: [{ field: 'sourceQuotedPriceCny', label: '未税采购单价(CNY/件)', before: 110, after: 120 },
      { field: 'purchasePriceCny', label: '基准采购单价(CNY/件)', before: 121, after: 132 }] }], skipped: [] })

  button('预览并保存 1 条').click(); await tick()
  expect(request).toHaveBeenCalledTimes(1)
  expect(request.mock.calls[0]![0]).toBe('/purchase-products/paste/shared/preview')
  const rows = [{ sourceRow: 1, sku, purchasePriceCny: 120 }]
  expect(JSON.parse(request.mock.calls[0]![1].body)).toEqual(rows)
  const panel = document.querySelector('[aria-label="采购粘贴变更预览"]')!
  expect(Array.from(panel.querySelectorAll('.price-notice'), notice => notice.textContent)).toEqual(notices)
  expect(Array.from(panel.querySelectorAll('tbody tr'), row => Array.from(row.querySelectorAll('th,td'), cell => cell.textContent)))
    .toEqual([['未税采购单价(CNY/件)', '110', '120'], ['基准采购单价(CNY/件)', '121', '132']])
  expect(panel.textContent).toContain('历史报价保持不变')
  expect(saved).not.toHaveBeenCalled()

  request.mockResolvedValueOnce({ added: [], updated: [effective], unchanged: [], skipped: [] })
  button('确认全部保存').click(); await tick()
  expect(request.mock.calls[1]![0]).toBe('/purchase-products/paste/shared/confirm')
  expect(JSON.parse(request.mock.calls[1]![1].body)).toEqual({ rows, expected: [expected] })
  expect(saved).toHaveBeenCalledWith({ added: 0, updated: 1, unchanged: 0, skipped: 0 })
  expect(document.querySelector('[role="status"]')!.textContent).toContain('更新已计入修改记录')
})

it.each([false, true])('cancels preview, protects edits from a late response and never submits, unified=%s', async unified => {
  const saved = mount(unified)
  await paste([row('P-SECRET')])
  let late!: (data: unknown) => void
  request.mockImplementationOnce(() => new Promise(resolve => { late = resolve }))
  button('预览并保存 1 条').click(); await tick()
  button('取消校验').click(); await tick()
  expect(request.mock.calls[0]![1].signal.aborted).toBe(true)
  expect(cell(0, 3).value).toBe('P-SECRET')
  expect(document.querySelector('.paste-diagnostics')?.textContent).not.toContain('P-SECRET')
  await paste([row('P-EDIT')])
  request.mockResolvedValueOnce(preview('P-EDIT'))
  button('预览并保存 1 条').click(); await tick()
  late(preview('P-SECRET')); await tick()
  expect(document.querySelector('.paste-preview')?.textContent).toContain('P-EDIT')
  expect(document.querySelector('.paste-preview')?.textContent).not.toContain('P-SECRET')
  expect(request).toHaveBeenCalledTimes(2)
  expect(saved).not.toHaveBeenCalled()
})

it('shows the waiting step and releases a stalled preview even if fetch ignores abort', async () => {
  vi.useFakeTimers()
  try {
    mount(true); await paste([row('P-WAIT')])
    request.mockImplementationOnce((_path, _init, trace) => {
      trace.mark('csrf')
      return new Promise(() => {})
    })
    button('预览并保存 1 条').click(); await tick()
    await vi.advanceTimersByTimeAsync(5100)
    expect(document.querySelector('.paste-message')?.textContent).toContain('登录校验信息')
    await vi.advanceTimersByTimeAsync(9900)
    expect(document.querySelector('.paste-message')?.textContent).toContain('超时')
    expect(cell(0, 3).value).toBe('P-WAIT')
    expect(button('预览并保存 1 条').disabled).toBe(false)
    expect(request).toHaveBeenCalledTimes(1)
  } finally { vi.useRealTimers() }
})
