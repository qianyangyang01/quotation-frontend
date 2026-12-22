// @vitest-environment happy-dom
import { createApp, h } from 'vue'
import { expect, it } from 'vitest'
import QuoteChannelName from './QuoteChannelName.vue'

it.each([
  ['云速递', '全球专线敏感', '可发刀具'],
  ['通邮', '纯电池线路', '可发刀具'],
  ['快驴', '美国商派-特敏感', '可发种子'],
  ['快驴', '美国专线-特敏感', '可发种子'],
  ['快驴', '欧洲小包-特货', '可发种子'],
  ['云速递', '全球专线带电', null],
  ['通邮', '标准挂号类-敏感', null],
  ['闪电猴', '全球专线敏感', null],
  ['极通环球', '纯电池线路', null],
  ['通邮', '纯电池线路-澳州', null],
])('matches cargo badges by carrier and channel for %s｜%s', (carrier, transport, badge) => {
  const host = document.createElement('div')
  const row = { country: '美国', carrier, transport, rule: '规则', quoteRegion: '全国统一' }
  const app = createApp(QuoteChannelName, { row })
  app.mount(host)
  try {
    expect(host.querySelector('.channel-title')?.textContent).toBe(`${carrier}｜${transport}`)
    expect([...host.querySelectorAll('.channel-title-line .cargo-capability')].map(el => el.textContent))
      .toEqual(badge ? [badge] : [])
  } finally { app.unmount() }
})

it('shows delivery badges beside coverage without inferring them from the channel name', () => {
  for (const deliveryModes of [undefined, ['自提'], ['到门'], ['自提', '到门']] as const) {
    const host = document.createElement('div')
    const app = createApp({ render: () => h(QuoteChannelName, { row: { country: '以色列', carrier: '物流商', transport: '渠道', rule: '规则', quoteRegion: '全国统一', deliveryModes: deliveryModes ? [...deliveryModes] : undefined } }) })
    app.mount(host)
    try {
      expect([...host.querySelectorAll('.channel-title-line .delivery-badge')].map(node => node.textContent)).toEqual(deliveryModes || [])
      expect(host.querySelector('.channel-title')?.textContent).toBe('物流商｜渠道')
    } finally { app.unmount() }
  }
})
