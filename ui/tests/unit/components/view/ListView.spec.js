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

import { flushPromises, mount } from '@vue/test-utils'

import mockAxios from '../../../mock/mockAxios'
import common from '../../../common'
import ListView from '@/components/view/ListView.vue'
import { configUtilPlugin, notifierPlugin, pollJobPlugin, showIconPlugin, toLocaleDatePlugin } from '@/utils/plugins'

jest.mock('axios', () => mockAxios)
jest.mock('@/vue-app', () => ({
  vueProps: {
    $localStorage: {
      set: jest.fn(),
      get: jest.fn(() => null)
    }
  }
}))

const i18n = common.createMockI18n('en', {
  'label.error': 'Error',
  'error.execute.api.failed': 'Failed to execute API.',
  'error.fetching.async.job.result': 'Error encountered while fetching async job result.',
  'message.error.update.order': 'Failed to update order. Some changes may not have been saved.'
})

function createNetworks () {
  return [
    { id: 'net-a', name: 'Net A', sortkey: 2 },
    { id: 'net-b', name: 'Net B', sortkey: 5 },
    { id: 'net-c', name: 'Net C', sortkey: 8 },
    { id: 'net-d', name: 'Net D', sortkey: 12 }
  ]
}

async function mountListView ({
  routeName = 'guestnetwork',
  roletype = 'Admin',
  apis = { updateNetwork: {}, listNetworks: {} },
  items = createNetworks(),
  parentFetchData = jest.fn(),
  parentToggleLoading = jest.fn()
} = {}) {
  const router = common.createMockRouter([{
    path: `/${routeName}`,
    name: routeName,
    component: { template: '<div />' }
  }])
  await router.push(`/${routeName}`)
  await router.isReady()

  const store = common.createMockStore({
    user: {
      apis,
      info: { roletype },
      countNotify: 0
    }
  }, {}, {
    SET_COUNT_NOTIFY: (state, count) => {
      state.user.countNotify = count
    }
  })

  const wrapper = mount(ListView, {
    global: {
      plugins: [router, store, i18n, pollJobPlugin, notifierPlugin, showIconPlugin, configUtilPlugin, toLocaleDatePlugin],
      provide: {
        parentFetchData,
        parentToggleLoading
      }
    },
    props: {
      columns: [
        { key: 'name', dataIndex: 'name', title: 'Name' },
        { key: 'order', dataIndex: 'order', title: 'Order' }
      ],
      items,
      currentPage: 1,
      pageSize: 20
    }
  })

  await flushPromises()
  return { wrapper, parentFetchData, parentToggleLoading }
}

describe('Components > View > ListView.vue', () => {
  beforeEach(() => {
    jest.clearAllMocks()
    jest.spyOn(console, 'warn').mockImplementation(() => {})
    jest.spyOn(console, 'log').mockImplementation(() => {})
  })

  afterEach(() => {
    jest.restoreAllMocks()
  })

  it('allows order updates on guestnetwork only for Root Admin', async () => {
    const { wrapper: adminWrapper } = await mountListView({ roletype: 'Admin' })
    expect(adminWrapper.vm.isOrderUpdatable()).toBe(true)
    adminWrapper.unmount()

    const { wrapper: userWrapper } = await mountListView({ roletype: 'User' })
    expect(userWrapper.vm.isOrderUpdatable()).toBe(false)
    userWrapper.unmount()
  })

  it('swaps only the two affected DB sort keys on Move Up and skips unchanged networks', async () => {
    mockAxios.mockImplementation((config) => {
      if (config.method === 'POST') {
        const id = config.data.get('id')
        return Promise.resolve({ updatenetworkresponse: { jobid: `job-${id}` } })
      }
      return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
    })

    const { wrapper, parentFetchData, parentToggleLoading } = await mountListView()
    const items = wrapper.props('items')

    await wrapper.vm.moveItemUp(items[2])
    await flushPromises()

    const postCalls = mockAxios.mock.calls.filter(([cfg]) => cfg.method === 'POST')
    expect(postCalls).toHaveLength(2)
    expect(postCalls.map(([cfg]) => ({
      id: cfg.data.get('id'),
      sortKey: Number(cfg.data.get('sortKey'))
    }))).toEqual([
      { id: 'net-c', sortKey: 5 },
      { id: 'net-b', sortKey: 8 }
    ])
    expect(parentToggleLoading).toHaveBeenCalledTimes(2)
    expect(parentFetchData).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('swaps only the two affected DB sort keys on Move Down and skips unchanged networks', async () => {
    mockAxios.mockImplementation((config) => {
      if (config.method === 'POST') {
        const id = config.data.get('id')
        return Promise.resolve({ updatenetworkresponse: { jobid: `job-${id}` } })
      }
      return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
    })

    const { wrapper, parentFetchData } = await mountListView()
    const items = wrapper.props('items')

    await wrapper.vm.moveItemDown(items[0])
    await flushPromises()

    const postCalls = mockAxios.mock.calls.filter(([cfg]) => cfg.method === 'POST')
    expect(postCalls).toHaveLength(2)
    expect(postCalls.map(([cfg]) => ({
      id: cfg.data.get('id'),
      sortKey: Number(cfg.data.get('sortKey'))
    }))).toEqual([
      { id: 'net-b', sortKey: 2 },
      { id: 'net-a', sortKey: 5 }
    ])
    expect(parentFetchData).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('rotates affected DB sort keys on Move to Top and Move to Bottom while skipping unchanged rows', async () => {
    mockAxios.mockImplementation((config) => {
      if (config.method === 'POST') {
        const id = config.data.get('id')
        return Promise.resolve({ updatenetworkresponse: { jobid: `job-${id}` } })
      }
      return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
    })

    const { wrapper } = await mountListView()
    const items = wrapper.props('items')

    await wrapper.vm.moveItemTop(items[2])
    await flushPromises()

    const topPostCalls = mockAxios.mock.calls.filter(([cfg]) => cfg.method === 'POST')
    expect(topPostCalls).toHaveLength(3)
    expect(topPostCalls.map(([cfg]) => ({
      id: cfg.data.get('id'),
      sortKey: Number(cfg.data.get('sortKey'))
    }))).toEqual([
      { id: 'net-c', sortKey: 2 },
      { id: 'net-a', sortKey: 5 },
      { id: 'net-b', sortKey: 8 }
    ])

    mockAxios.mockClear()

    // Simulate the refreshed order after Move to Top before running Move to Bottom
    await wrapper.setProps({
      items: [
        { id: 'net-c', name: 'Net C', sortkey: 2 },
        { id: 'net-a', name: 'Net A', sortkey: 5 },
        { id: 'net-b', name: 'Net B', sortkey: 8 },
        { id: 'net-d', name: 'Net D', sortkey: 12 }
      ]
    })

    await wrapper.vm.moveItemBottom(wrapper.props('items')[1])
    await flushPromises()

    const bottomPostCalls = mockAxios.mock.calls.filter(([cfg]) => cfg.method === 'POST')
    expect(bottomPostCalls).toHaveLength(3)
    expect(bottomPostCalls.map(([cfg]) => ({
      id: cfg.data.get('id'),
      sortKey: Number(cfg.data.get('sortKey'))
    }))).toEqual([
      { id: 'net-b', sortKey: 5 },
      { id: 'net-d', sortKey: 8 },
      { id: 'net-a', sortKey: 12 }
    ])
    wrapper.unmount()
  })

  it('bounds duplicate-key tie-breaking to the moved range', async () => {
    const { wrapper } = await mountListView({
      items: [
        { id: 'net-1', name: 'Net 1', sortkey: 1 },
        { id: 'net-2', name: 'Net 2', sortkey: 1 },
        { id: 'net-3', name: 'Net 3', sortkey: 3 },
        { id: 'net-4', name: 'Net 4', sortkey: 3 }
      ]
    })
    const previousItems = [...wrapper.props('items')]
    const reordered = [previousItems[1], previousItems[0], previousItems[2], previousItems[3]]

    const updates = wrapper.vm.computeOrderUpdates(reordered, previousItems)
    expect(updates.map(({ item, sortKey }) => ({ id: item.id, sortKey }))).toEqual([
      { id: 'net-1', sortKey: 2 }
    ])
    wrapper.unmount()
  })

  it('cascades duplicate-key tie-breaking past lastChanged until keys are strictly ordered', async () => {
    const { wrapper } = await mountListView({
      items: [
        { id: 'net-1', name: 'Net 1', sortkey: 10 },
        { id: 'net-2', name: 'Net 2', sortkey: 10 },
        { id: 'net-3', name: 'Net 3', sortkey: 10 },
        { id: 'net-4', name: 'Net 4', sortkey: 20 }
      ]
    })
    const previousItems = [...wrapper.props('items')]
    const reordered = [previousItems[1], previousItems[0], previousItems[2], previousItems[3]]

    const updates = wrapper.vm.computeOrderUpdates(reordered, previousItems)
    expect(updates.map(({ item, sortKey }) => ({ id: item.id, sortKey }))).toEqual([
      { id: 'net-1', sortKey: 11 },
      { id: 'net-3', sortKey: 12 }
    ])
    wrapper.unmount()
  })

  it('retries transient queryAsyncJobResult errors before failing', async () => {
    jest.useFakeTimers()
    let pollCountJobC = 0
    mockAxios.mockImplementation((config) => {
      if (config.method === 'POST') {
        const id = config.data.get('id')
        return Promise.resolve({ updatenetworkresponse: { jobid: `job-${id}` } })
      }
      if (config.params.jobId === 'job-net-c') {
        pollCountJobC++
        if (pollCountJobC === 1) {
          return Promise.reject(new Error('Network Error'))
        }
        return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
      }
      return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
    })

    const { wrapper, parentFetchData } = await mountListView()
    const notificationSpy = jest.spyOn(wrapper.vm.$notification, 'error').mockImplementation(() => {})
    const items = wrapper.props('items')

    const movePromise = wrapper.vm.moveItemUp(items[2])
    await flushPromises()

    expect(parentFetchData).not.toHaveBeenCalled()
    expect(notificationSpy).not.toHaveBeenCalled()

    jest.advanceTimersByTime(500)
    await flushPromises()
    await movePromise

    expect(pollCountJobC).toBe(2)
    expect(notificationSpy).not.toHaveBeenCalled()
    expect(parentFetchData).toHaveBeenCalledTimes(1)

    jest.useRealTimers()
    wrapper.unmount()
  })

  it('waits for all async updateNetwork jobs to finish before refreshing the list', async () => {
    jest.useFakeTimers()
    let pollCountJobC = 0
    mockAxios.mockImplementation((config) => {
      if (config.method === 'POST') {
        const id = config.data.get('id')
        return Promise.resolve({ updatenetworkresponse: { jobid: `job-${id}` } })
      }
      if (config.params.jobId === 'job-net-c') {
        pollCountJobC++
        return Promise.resolve({
          queryasyncjobresultresponse: { jobstatus: pollCountJobC >= 2 ? 1 : 0 }
        })
      }
      return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
    })

    const { wrapper, parentFetchData } = await mountListView()
    const items = wrapper.props('items')

    const movePromise = wrapper.vm.moveItemUp(items[2])
    await flushPromises()

    expect(parentFetchData).not.toHaveBeenCalled()

    jest.advanceTimersByTime(500)
    await flushPromises()
    await movePromise

    expect(pollCountJobC).toBe(2)
    expect(parentFetchData).toHaveBeenCalledTimes(1)

    jest.useRealTimers()
    wrapper.unmount()
  })

  it('notifies the user on partial async job failure and still refreshes after all jobs settle', async () => {
    mockAxios.mockImplementation((config) => {
      if (config.method === 'POST') {
        const id = config.data.get('id')
        return Promise.resolve({ updatenetworkresponse: { jobid: `job-${id}` } })
      }
      if (config.params.jobId === 'job-net-b') {
        return Promise.resolve({
          queryasyncjobresultresponse: {
            jobstatus: 2,
            jobresult: { errortext: 'DB update failed' }
          }
        })
      }
      return Promise.resolve({ queryasyncjobresultresponse: { jobstatus: 1 } })
    })

    const { wrapper, parentFetchData, parentToggleLoading } = await mountListView()
    const notificationSpy = jest.spyOn(wrapper.vm.$notification, 'error').mockImplementation(() => {})
    const items = wrapper.props('items')

    await wrapper.vm.moveItemUp(items[2])
    await flushPromises()

    expect(notificationSpy).toHaveBeenCalledTimes(1)
    expect(notificationSpy.mock.calls[0][0].description).toContain('Net B: DB update failed')
    expect(parentToggleLoading).toHaveBeenCalledTimes(2)
    expect(parentFetchData).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })
})
