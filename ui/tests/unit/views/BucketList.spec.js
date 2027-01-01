// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

import { flushPromises } from '@vue/test-utils'

import mockAxios from '../../mock/mockAxios'
import common from '../../common'
import store from '@/store'
import AutogenView from '@/views/AutogenView'
import { asyncRouterMap } from '@/config/router'

jest.mock('axios', () => mockAxios)
jest.mock('@/vue-app', () => ({
  vueProps: {
    $applyDocHelpMappings: docHelp => docHelp,
    $config: { plugins: [] },
    $localStorage: {
      get: jest.fn((key, value) => value || null),
      set: jest.fn()
    }
  }
}))

const i18n = common.createMockI18n('en', { en: require('@public/locales/en.json') })
const apis = { listBuckets: { params: [], response: [] } }
const info = { id: 'user-1', roletype: 'User' }

const findRoute = (routes, name) => {
  for (const route of routes) {
    const found = route.name === name ? route : findRoute(route.children || [], name)
    if (found) return found
  }
}

const openBucketList = async (customColumns, bucketsWithOwnKey) => {
  mockAxios.mockImplementation(({ params }) => Promise.resolve({
    listbucketsresponse: params.credentialscope === 'bucket' ? { count: bucketsWithOwnKey } : { count: 1, bucket: [{ id: 'bucket-1', name: 'data', account: 'tenant' }] }
  }))
  const { meta } = findRoute(asyncRouterMap(), 'buckets')
  const router = common.createMockRouter([{ path: '/buckets', name: 'buckets', meta, component: {} }])
  await router.push('/buckets')
  const wrapper = common.createFactory(AutogenView, {
    router,
    i18n,
    store: common.createMockStore({ user: { apis, info, customColumns, defaultListViewPageSize: 20 } }, { SetCustomColumns: jest.fn() }),
    mocks: { $config: { showSearchFilters: true }, $notifyError: jest.fn() }
  })
  await flushPromises()
  return wrapper
}

const shownColumns = wrapper => wrapper.vm.columns.map(column => column.dataIndex)

describe('Views > AutogenView.vue > buckets', () => {
  beforeAll(() => {
    store.commit('SET_APIS', apis)
    store.commit('SET_INFO', info)
    store.commit('SET_ZONES', [])
  })

  beforeEach(() => {
    jest.spyOn(console, 'warn').mockImplementation(() => {})
    jest.spyOn(console, 'log').mockImplementation(() => {})
  })

  afterEach(() => {
    jest.restoreAllMocks()
  })

  it('leaves out the credential scope until a bucket has its own key', async () => {
    const customColumns = {}
    let wrapper = await openBucketList(customColumns, 0)
    expect(shownColumns(wrapper)).toEqual(expect.arrayContaining(['name', 'state', 'objectstore', 'size', 'account']))
    expect(shownColumns(wrapper)).not.toContain('credentialscope')
    wrapper.unmount()

    wrapper = await openBucketList(customColumns, 1)
    expect(shownColumns(wrapper)).toContain('credentialscope')
    wrapper.unmount()
  })

  it('keeps the credential scope hidden once the viewer has turned it off', async () => {
    const customColumns = {}
    let wrapper = await openBucketList(customColumns, 1)
    expect(shownColumns(wrapper)).toContain('credentialscope')
    wrapper.vm.updateSelectedColumns('credentialscope')
    expect(shownColumns(wrapper)).not.toContain('credentialscope')
    wrapper.unmount()

    wrapper = await openBucketList(customColumns, 1)
    expect(shownColumns(wrapper)).not.toContain('credentialscope')
    wrapper.unmount()
  })
})
