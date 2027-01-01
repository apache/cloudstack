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
import { shallowRef } from 'vue'
import * as Minio from 'minio'

import mockAxios from '../../../mock/mockAxios'
import common from '../../../common'
import BucketKeysTab from '@/components/view/BucketKeysTab.vue'
import ObjectStoreBrowser from '@/components/view/ObjectStoreBrowser.vue'
import ResourceView from '@/components/view/ResourceView.vue'

jest.mock('axios', () => mockAxios)
jest.mock('@/vue-app', () => ({
  vueProps: {
    $localStorage: {
      get: jest.fn(() => null)
    }
  }
}))
jest.mock('minio', () => ({
  Client: jest.fn(() => ({ extensions: { listObjectsV2WithMetadata: () => ({ on: jest.fn() }) } }))
}))

const i18n = common.createMockI18n('en', { en: require('@public/locales/en.json') })

const bucketWith = (name) => ({
  id: 'bucket-1',
  name: 'data',
  state: 'Created',
  url: 'http://192.0.2.10:8000/data',
  accesskey: name + '-access',
  usersecretkey: name + '-secret',
  keys: [{ keyslot: 1, state: 'Active', accesskey: name + '-access', secretkey: name + '-secret' }]
})

// loads the bucket again the way the bucket page does
const BucketPage = {
  components: { ResourceView },
  provide () {
    return { parentFetchData: this.fetchData }
  },
  data () {
    return {
      loading: false,
      resource: bucketWith('old'),
      tabs: [
        { name: 'keys', resourceType: 'Bucket', component: shallowRef(BucketKeysTab) },
        { name: 'browser', resourceType: 'Bucket', component: shallowRef(ObjectStoreBrowser) }
      ]
    }
  },
  methods: {
    async fetchData () {
      this.loading = true
      await this.$nextTick()
      this.resource = bucketWith('new')
      this.loading = false
    }
  },
  template: '<resource-view :resource="resource" :loading="loading" :tabs="tabs" />'
}

const mountPage = async () => {
  const router = common.createMockRouter([{ path: '/buckets/:id', name: 'buckets', component: { template: '<div />' } }])
  const store = common.createMockStore({
    user: { apis: { rotateBucketKey: {}, revokeBucketKey: {} }, info: { roletype: 'User' } }
  })
  const wrapper = common.createFactory(BucketPage, { router, store, i18n, mocks: { $message: { success: jest.fn() } } })
  await flushPromises()
  return wrapper
}

const openTab = async (wrapper, name) => {
  wrapper.findComponent(ResourceView).vm.onTabChange(name)
  await flushPromises()
}

describe('Components > View > BucketKeysTab.vue', () => {
  beforeEach(() => {
    jest.spyOn(console, 'warn').mockImplementation(() => {})
    Minio.Client.mockClear()
    mockAxios.mockResolvedValue({ listbucketsresponse: { bucket: [bucketWith('new')] } })
  })

  afterEach(() => {
    jest.restoreAllMocks()
  })

  it('shows and hides the secret key', async () => {
    const wrapper = await mountPage()
    const secret = wrapper.findAll('button').find(button => button.text().includes('••••'))
    expect(wrapper.text()).not.toContain('old-secret')
    await secret.trigger('click')
    expect(wrapper.text()).toContain('old-secret')
    await secret.trigger('click')
    expect(wrapper.text()).not.toContain('old-secret')
    wrapper.unmount()
  })

  it.each(['rotate', 'revoke'])('gives the object browser the current key after a %s', async (action) => {
    const wrapper = await mountPage()
    await openTab(wrapper, 'browser')
    expect(Minio.Client.mock.calls.pop()[0]).toMatchObject({ accessKey: 'old-access', secretKey: 'old-secret' })
    await openTab(wrapper, 'keys')
    wrapper.findComponent(BucketKeysTab).vm[action](1)
    await flushPromises()
    expect(wrapper.text()).toContain('new-access')
    await openTab(wrapper, 'browser')
    expect(Minio.Client.mock.calls.pop()?.[0]).toMatchObject({ accessKey: 'new-access', secretKey: 'new-secret' })
    wrapper.unmount()
  })
})
