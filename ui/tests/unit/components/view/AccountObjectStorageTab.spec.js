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

import mockAxios from '../../../mock/mockAxios'
import common from '../../../common'
import AccountObjectStorageTab from '@/components/view/AccountObjectStorageTab.vue'

jest.mock('axios', () => mockAxios)
jest.mock('@/vue-app', () => ({
  vueProps: {
    $localStorage: {
      get: jest.fn(() => null)
    }
  }
}))

const i18n = common.createMockI18n('en', { en: require('@public/locales/en.json') })

const cephA = { id: 'a', name: 'Ceph A', perbucketcredentialssupported: true, accountcredentialscope: 'bucket', legacybuckets: 0, accountkeyrotationpending: true }
const cephB = { ...cephA, id: 'b', name: 'Ceph B', accountcredentialscope: 'account', legacybuckets: 2, accountkeyrotationpending: false }

const mountTab = async (stores) => {
  mockAxios.mockResolvedValue({ listobjectstoragepoolsresponse: { objectstore: stores } })
  const router = common.createMockRouter([
    { path: '/buckets', name: 'bucket', component: { template: '<div />' } },
    { path: '/objectstore/:id', name: 'objectstore', component: { template: '<div />' } }
  ])
  const store = common.createMockStore({
    user: { apis: { migrateObjectStoreAccount: {}, rotateObjectStoreAccountKey: {} }, info: { roletype: 'Admin' } }
  })
  const wrapper = common.createFactory(AccountObjectStorageTab, {
    router, store, i18n, props: { resource: { id: 'account-1', name: 'tenant', domainid: 'domain-1' } }
  })
  await flushPromises()
  return wrapper
}

describe('Components > View > AccountObjectStorageTab.vue', () => {
  beforeEach(() => {
    jest.spyOn(console, 'warn').mockImplementation(() => {})
  })

  afterEach(() => {
    jest.restoreAllMocks()
  })

  it('holds back the key rotation while buckets on another store use the same key', async () => {
    const wrapper = await mountTab([{ ...cephA, otherstoresusingaccountkey: ['b'] }, cephB])
    expect(wrapper.text()).toContain('2 bucket(s) still use this account key')
    expect(wrapper.text()).toContain('These buckets are on Ceph B, which uses the same account key as Ceph A.')
    expect(wrapper.text()).not.toContain('Account key rotation pending')
    expect(wrapper.html()).toContain('objectstorageid=b')
    expect(wrapper.html()).not.toContain('objectstorageid=a')
    wrapper.unmount()
  })

  it('offers the key rotation when the other store has its own key', async () => {
    const wrapper = await mountTab([{ ...cephA, otherstoresusingaccountkey: [] }, cephB])
    expect(wrapper.text()).not.toContain('still use this account key')
    expect(wrapper.text()).toContain('Account key rotation pending')
    wrapper.unmount()
  })
})
